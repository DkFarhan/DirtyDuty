import base64
import datetime as dt
import importlib.util
import json
import os
import shutil
import stat
import subprocess
from unittest import mock
import tempfile
import unittest
from pathlib import Path


SCRIPTS = Path(__file__).resolve().parent
REPOSITORY = SCRIPTS.parent


def load_script(name: str, module_name: str):
    specification = importlib.util.spec_from_file_location(
        module_name, SCRIPTS / name
    )
    if specification is None or specification.loader is None:
        raise RuntimeError(f"Could not load {name}")
    module = importlib.util.module_from_spec(specification)
    specification.loader.exec_module(module)
    return module


resolver = load_script("resolve-production-release.py", "release_resolver")
deploy = load_script("production-deploy.py", "production_deploy")


class ReleaseManifestTests(unittest.TestCase):
    def temporary_directory(self) -> Path:
        temporary_directory = tempfile.TemporaryDirectory()
        self.addCleanup(temporary_directory.cleanup)
        return Path(temporary_directory.name)

    def test_accepts_only_expected_digest_manifest(self):
        release_sha = "a" * 40
        manifest = self.temporary_directory()
        manifest_file = manifest / "deployment-images.txt"
        backend = f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'b' * 64}"
        frontend = f"ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'c' * 64}"
        manifest_file.write_text(
            f"source_commit={release_sha}\n"
            f"backend_image={backend}\n"
            f"frontend_image={frontend}\n",
            encoding="utf-8",
        )

        self.assertEqual(
            resolver.parse_manifest(manifest_file, release_sha),
            (backend, frontend),
        )

    def test_rejects_manifest_for_another_commit(self):
        release_sha = "a" * 40
        manifest_file = self.temporary_directory() / "manifest"
        manifest_file.write_text(
            f"source_commit={'d' * 40}\n"
            f"backend_image=ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'b' * 64}\n"
            f"frontend_image=ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'c' * 64}\n",
            encoding="utf-8",
        )

        with self.assertRaises(resolver.ReleaseResolutionError):
            resolver.parse_manifest(manifest_file, release_sha)

    def test_rejects_mutable_or_untrusted_images(self):
        release_sha = "a" * 40
        manifest_file = self.temporary_directory() / "manifest"
        manifest_file.write_text(
            f"source_commit={release_sha}\n"
            "backend_image=ghcr.io/dkfarhan/dirtyduty-backend:latest\n"
            f"frontend_image=ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'c' * 64}\n",
            encoding="utf-8",
        )

        with self.assertRaises(resolver.ReleaseResolutionError):
            resolver.parse_manifest(manifest_file, release_sha)


BACKEND = f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'b' * 64}"
FRONTEND = f"ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'c' * 64}"
COMPOSE_TEXT = b"services:\n  backend: {}\n"
CADDYFILE_TEXT = b"dirtyduty.app {\n  respond 200\n}\n"


def encoded(data: bytes) -> str:
    return base64.b64encode(data).decode("ascii")


def deployment_request(**overrides):
    request = {
        "release_sha": "a" * 40,
        "backend_image": BACKEND,
        "frontend_image": FRONTEND,
        "registry_username": "deploy-user",
        "registry_token": "x" * 40,
        "compose_file": encoded(COMPOSE_TEXT),
        "caddyfile": encoded(CADDYFILE_TEXT),
    }
    request.update(overrides)
    return request


class DeploymentInputTests(unittest.TestCase):
    def test_accepts_only_the_two_first_party_digest_repositories(self):
        request = deployment_request()

        validated = deploy.validate_request(request)

        for key in ("release_sha", "backend_image", "frontend_image", "registry_token"):
            self.assertEqual(validated[key], request[key])
        self.assertEqual(validated["compose_file"], COMPOSE_TEXT)
        self.assertEqual(validated["caddyfile"], CADDYFILE_TEXT)

    def test_rejects_a_request_without_the_config_files(self):
        request = deployment_request()
        del request["caddyfile"]
        with self.assertRaises(deploy.DeploymentError):
            deploy.validate_request(request)

    def test_rejects_other_registry_repositories_and_malformed_token(self):
        request = deployment_request(
            backend_image=f"ghcr.io/attacker/dirtyduty-backend@sha256:{'b' * 64}"
        )
        with self.assertRaises(deploy.DeploymentError):
            deploy.validate_request(request)

        request["backend_image"] = (
            f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'b' * 64}"
        )
        request["registry_token"] = "contains whitespace " + ("x" * 24)
        with self.assertRaises(deploy.DeploymentError):
            deploy.validate_request(request)

    def test_updates_only_the_image_entries_and_preserves_secrets(self):
        lines = [
            "POSTGRES_PASSWORD=not-a-real-password\n",
            f"BACKEND_IMAGE=ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'a' * 64}\n",
            f"FRONTEND_IMAGE=ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'b' * 64}\n",
        ]
        images = {
            "BACKEND_IMAGE": f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'c' * 64}",
            "FRONTEND_IMAGE": f"ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'d' * 64}",
        }

        updated = deploy.image_environment(lines, images)

        self.assertIn("POSTGRES_PASSWORD=not-a-real-password\n", updated)
        self.assertIn(f"BACKEND_IMAGE={images['BACKEND_IMAGE']}\n", updated)
        self.assertIn(f"FRONTEND_IMAGE={images['FRONTEND_IMAGE']}\n", updated)
        self.assertEqual(updated.count("BACKEND_IMAGE="), 1)
        self.assertEqual(updated.count("FRONTEND_IMAGE="), 1)


class ReleaseComposeValidationTests(unittest.TestCase):
    def test_validates_images_using_lowercase_request_keys(self):
        backend = f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'b' * 64}"
        frontend = f"ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'c' * 64}"
        request = {"backend_image": backend, "frontend_image": frontend}
        config = {
            "services": {
                "backend": {"image": backend, "platform": "linux/arm64"},
                "frontend": {"image": frontend, "platform": "linux/arm64"},
            }
        }
        # A valid deployment request must not raise KeyError.
        deploy.validate_release_compose(config, request)

        config["services"]["frontend"]["image"] = backend
        with self.assertRaises(deploy.DeploymentError):
            deploy.validate_release_compose(config, request)


class EnvironmentPermissionTests(unittest.TestCase):
    def test_atomic_image_update_keeps_secret_file_private(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            env_file = root / ".env.production"
            compose_file = root / "docker-compose.production.yml"
            original_lines = [
                "POSTGRES_PASSWORD=example-placeholder\n",
                f"BACKEND_IMAGE=ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'a' * 64}\n",
                f"FRONTEND_IMAGE=ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'b' * 64}\n",
            ]
            env_file.write_text("".join(original_lines))
            env_file.chmod(0o600)
            compose_file.write_text("services: {}\n")
            compose_file.chmod(0o644)
            replacements = {
                "BACKEND_IMAGE": f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'c' * 64}",
                "FRONTEND_IMAGE": f"ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'d' * 64}",
            }
            # Even if a caller mistakenly passes a public file's metadata,
            # credentials must never become readable outside the owner.
            with mock.patch.object(deploy, "ENV_FILE", env_file):
                deploy.atomic_update_environment(
                    original_lines, replacements, compose_file.stat()
                )
            self.assertEqual(stat.S_IMODE(env_file.stat().st_mode), 0o600)
            self.assertIn("POSTGRES_PASSWORD=example-placeholder", env_file.read_text())


class NamedVolumeTests(unittest.TestCase):
    def test_service_mount_resolves_to_actual_engine_volume_name(self):
        config = {
            "volumes": {
                "dirtyduty_postgres_data": {
                    "name": "dirtyduty_dirtyduty_postgres_data"
                }
            }
        }
        service = {
            "volumes": [
                {
                    "type": "volume",
                    "source": "dirtyduty_postgres_data",
                    "target": "/var/lib/postgresql/data",
                }
            ]
        }
        self.assertEqual(
            deploy.resolved_named_volume(
                config, service, "/var/lib/postgresql/data"
            ),
            "dirtyduty_dirtyduty_postgres_data",
        )

    def test_missing_resolved_volume_fails_closed(self):
        config = {"volumes": {}}
        service = {"volumes": [{"source": "db", "target": "/data"}]}
        with self.assertRaises(deploy.DeploymentError):
            deploy.resolved_named_volume(config, service, "/data")


class ConfigFileValidationTests(unittest.TestCase):
    def test_rejects_oversized_bad_utf8_nul_empty_and_non_base64_files(self):
        for value in (
            encoded(b"x" * (deploy.MAX_CONFIG_BYTES + 1)),
            encoded(b"\xff\xfe not utf-8"),
            encoded(b"services:\x00"),
            "",
            "not base64!",
            42,
        ):
            with self.subTest(value=str(value)[:20]):
                with self.assertRaises(deploy.DeploymentError):
                    deploy.decode_config_file(value, "Compose file")

    def test_accepts_utf8_text(self):
        self.assertEqual(
            deploy.decode_config_file(encoded("name: café\n".encode()), "Compose file"),
            "name: café\n".encode(),
        )

    def test_rejects_a_compose_file_missing_the_app_services(self):
        config = release_config()
        del config["services"]["frontend"]
        with self.assertRaises(deploy.DeploymentError):
            deploy.validate_release_compose(config, {"backend_image": BACKEND, "frontend_image": FRONTEND})

    def test_rejects_a_compose_file_that_reaches_the_host(self):
        for change in (
            lambda c: c["services"]["backend"].update(privileged=True),
            lambda c: c["services"]["frontend"].update(network_mode="host"),
            lambda c: c["services"]["backend"].update(
                volumes=[{"type": "bind", "source": "/", "target": "/host"}]
            ),
            lambda c: c["services"]["caddy"].update(volumes=[]),
            # A "named volume" that is really a bind of the host's root.
            lambda c: c.update(
                volumes={"db": {"driver": "local", "driver_opts": {"type": "none", "o": "bind", "device": "/"}}}
            ),
            lambda c: c.update(volumes={"db": {"driver": "some-plugin"}}),
            lambda c: c["services"]["backend"].update(security_opt=["seccomp:unconfined"]),
            lambda c: c["services"]["backend"].update(
                security_opt=["no-new-privileges:true", "apparmor:unconfined"]
            ),
            lambda c: c["services"]["backend"].update(
                cap_drop=["ALL"], cap_add=["NET_BIND_SERVICE"]
            ),
            lambda c: c["services"]["caddy"].update(cap_drop=["ALL"], cap_add=["SYS_ADMIN"]),
            lambda c: c["services"]["caddy"].update(cap_add=["NET_BIND_SERVICE"]),
            lambda c: c.update(networks={"edge": {"external": True}}),
            lambda c: c.update(networks={"edge": {"name": "another_project_default"}}),
            lambda c: c.update(networks={"edge": {"driver": "macvlan"}}),
            lambda c: c.update(networks={"edge": {"driver_opts": {"parent": "eth0"}}}),
        ):
            config = release_config()
            change(config)
            with self.assertRaises(deploy.DeploymentError):
                deploy.validate_compose_hardening(config)
        deploy.validate_compose_hardening(release_config())
        plain = release_config()
        plain["volumes"] = {"db": {"name": "dirtyduty_db"}, "caddy_data": {"driver": "local"}}
        deploy.validate_compose_hardening(plain)

    def test_accepts_rights_taken_away_and_the_projects_own_networks(self):
        config = release_config()
        for service in ("backend", "frontend", "caddy"):
            config["services"][service].update(
                security_opt=["no-new-privileges:true"], cap_drop=["ALL"]
            )
        config["services"]["caddy"]["cap_add"] = ["NET_BIND_SERVICE"]
        config["networks"] = {
            "edge": {"name": "dirtyduty_edge"},
            "data": {"name": "dirtyduty_data", "internal": True},
        }
        deploy.validate_compose_hardening(config)

    @unittest.skipUnless(shutil.which("docker"), "needs docker compose")
    def test_the_production_compose_file_passes_and_only_the_backend_reaches_postgres(self):
        config = json.loads(
            subprocess.run(
                [
                    "docker",
                    "compose",
                    "-p",
                    "dirtyduty",
                    "--project-directory",
                    str(deploy.ROOT),
                    "--env-file",
                    os.devnull,
                    "-f",
                    str(REPOSITORY / "docker-compose.production.yml"),
                    "config",
                    "--format",
                    "json",
                ],
                env={
                    **{
                        name: value
                        for name, value in os.environ.items()
                        if not name.startswith(("DB_", "POSTGRES_"))
                    },
                    "BACKEND_IMAGE": BACKEND,
                    "FRONTEND_IMAGE": FRONTEND,
                    "POSTGRES_PASSWORD": "example-placeholder",
                },
                check=True,
                capture_output=True,
                timeout=60,
            ).stdout
        )
        deploy.validate_release_compose(
            config, {"backend_image": BACKEND, "frontend_image": FRONTEND}
        )
        deploy.validate_compose_hardening(config)
        services = config["services"]

        def networks(name):
            return set(services[name].get("networks") or {"default": None})

        self.assertTrue(networks("postgres") & networks("backend"))
        self.assertFalse(networks("postgres") & (networks("frontend") | networks("caddy")))
        # With the role variables unset, the app and Flyway keep the current database user.
        environment = services["backend"]["environment"]
        for role in ("APP", "MIGRATOR"):
            self.assertEqual(environment[f"DB_{role}_USER"], "dirtyduty_user")
            self.assertEqual(environment[f"DB_{role}_PASSWORD"], "example-placeholder")

    def test_rejects_a_postgres_image_change(self):
        candidate = release_config()
        candidate["services"]["postgres"]["image"] = "postgres:18-alpine"
        with self.assertRaises(deploy.DeploymentError):
            deploy.validate_postgres_unchanged(candidate, release_config())


def release_config():
    return {
        "name": "dirtyduty",
        "services": {
            "backend": {"image": BACKEND, "platform": "linux/arm64"},
            "frontend": {"image": FRONTEND, "platform": "linux/arm64"},
            "postgres": {
                "image": "postgres:17-alpine",
                "volumes": [
                    {"type": "volume", "source": "db", "target": "/var/lib/postgresql/data"}
                ],
            },
            "caddy": {
                "image": "caddy:2.9-alpine",
                "volumes": [
                    {"type": "volume", "source": "caddy_data", "target": "/data"},
                    {
                        "type": "bind",
                        "source": str(deploy.CADDYFILE),
                        "target": "/etc/caddy/Caddyfile",
                        "read_only": True,
                    },
                ],
            },
        },
    }


class ServerFiles(unittest.TestCase):
    """Points the script's fixed server paths at a temporary directory."""

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        (self.root / "caddy").mkdir()
        self.compose = self.root / "docker-compose.production.yml"
        self.caddyfile = self.root / "caddy" / "Caddyfile.production"
        self.env = self.root / ".env.production"
        self.compose.write_bytes(b"services: old\n")
        self.caddyfile.write_bytes(b"old caddy\n")
        self.env_lines = [
            "POSTGRES_PASSWORD=example-placeholder\n",
            f"BACKEND_IMAGE=ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'a' * 64}\n",
            f"FRONTEND_IMAGE=ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'d' * 64}\n",
        ]
        self.env.write_text("".join(self.env_lines))
        self.env.chmod(0o600)
        for name, value in (
            ("ROOT", self.root),
            ("COMPOSE_FILE", self.compose),
            ("CADDYFILE", self.caddyfile),
            ("ENV_FILE", self.env),
        ):
            patcher = mock.patch.object(deploy, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        patcher = mock.patch.object(
            deploy, "require_root_owned_private_file", return_value=None
        )
        patcher.start()
        self.addCleanup(patcher.stop)

    def leftovers(self):
        return sorted(
            path.name
            for path in (*self.root.iterdir(), *(self.root / "caddy").iterdir())
            if path.name.startswith(".")
            and path.name != ".env.production"
        )

    def plan(self, **overrides):
        values = dict(
            candidate_compose=deploy.write_public_config_temporary(self.compose, b"services: new\n"),
            compose_config=release_config(),
            installed_compose=b"services: old\n",
            installed_caddyfile=b"old caddy\n",
            release_compose=b"services: new\n",
            release_caddyfile=b"new caddy\n",
            compose_changed=True,
            caddyfile_changed=True,
            caddy_recreate=True,
        )
        values.update(overrides)
        return deploy.ConfigPlan(**values)


class AtomicConfigWriteTests(ServerFiles):
    def test_installs_atomically_and_keeps_the_previous_version(self):
        deploy.install_config(self.caddyfile, b"new caddy\n", b"old caddy\n")

        self.assertEqual(self.caddyfile.read_bytes(), b"new caddy\n")
        backup = deploy.backup_path(self.caddyfile)
        self.assertEqual(backup.read_bytes(), b"old caddy\n")
        self.assertEqual(stat.S_IMODE(self.caddyfile.stat().st_mode), 0o644)
        self.assertEqual(stat.S_IMODE(backup.stat().st_mode), 0o644)
        self.assertEqual(self.leftovers(), [])


class PrepareConfigTests(ServerFiles):
    def request(self, caddyfile=b"old caddy\n"):
        return {
            "backend_image": BACKEND,
            "frontend_image": FRONTEND,
            "compose_file": b"services: new\n",
            "caddyfile": caddyfile,
        }

    def test_a_failing_compose_config_aborts_with_nothing_changed(self):
        with mock.patch.object(
            deploy,
            "compose_config_json",
            side_effect=[release_config(), deploy.DeploymentError("Command failed: docker (exit 1).")],
        ), mock.patch.object(deploy, "run") as run:
            with self.assertRaises(deploy.DeploymentError):
                deploy.prepare_config(self.request(), self.root / "candidate.env", {})

        run.assert_not_called()
        self.assertEqual(self.compose.read_bytes(), b"services: old\n")
        self.assertEqual(self.caddyfile.read_bytes(), b"old caddy\n")
        self.assertEqual(self.leftovers(), [])

    def test_validates_and_recreates_caddy_only_when_its_config_changed(self):
        baseline = {"caddy": "caddy-id", "postgres": "pg-id"}
        for caddyfile, expect_recreate in ((b"old caddy\n", False), (b"new caddy\n", True)):
            with self.subTest(changed=expect_recreate), mock.patch.object(
                deploy, "compose_config_json", side_effect=[release_config(), release_config()]
            ), mock.patch.object(
                deploy, "validate_live_project", return_value=baseline
            ), mock.patch.object(deploy, "validate_caddyfile") as validate_caddyfile:
                plan, _ = deploy.prepare_config(self.request(caddyfile), self.root / "c.env", {})
                plan.candidate_compose.unlink()

            self.assertEqual(plan.caddy_recreate, expect_recreate)
            self.assertEqual(plan.caddyfile_changed, expect_recreate)
            self.assertEqual(validate_caddyfile.called, expect_recreate)


class InstallAndRollbackTests(ServerFiles):
    new_images = {
        "BACKEND_IMAGE": f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'e' * 64}",
        "FRONTEND_IMAGE": f"ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'f' * 64}",
    }

    def old_images(self):
        return {
            "BACKEND_IMAGE": f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'a' * 64}",
            "FRONTEND_IMAGE": f"ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'d' * 64}",
        }

    def test_rollback_restores_the_config_files_with_the_previous_images(self):
        plan = self.plan()
        metadata = self.env.stat()
        with mock.patch.object(deploy, "run") as run, mock.patch.object(
            deploy, "wait_for_container_health", return_value="id"
        ):
            deploy.install_release(plan, self.env_lines, self.new_images, metadata, {})
            self.assertEqual(self.compose.read_bytes(), b"services: new\n")
            self.assertEqual(self.caddyfile.read_bytes(), b"new caddy\n")
            self.assertIn(self.new_images["BACKEND_IMAGE"], self.env.read_text())

            outcome = deploy.restore_previous_release(
                plan, self.env_lines, self.old_images(), metadata, {}
            )

        self.assertEqual(outcome, "restored")
        self.assertEqual(self.compose.read_bytes(), b"services: old\n")
        self.assertEqual(self.caddyfile.read_bytes(), b"old caddy\n")
        self.assertEqual(self.env.read_text(), "".join(self.env_lines))
        self.assertEqual(stat.S_IMODE(self.env.stat().st_mode), 0o600)
        self.assertEqual(deploy.backup_path(self.compose).read_bytes(), b"services: old\n")
        # Up for the apps, Caddy recreated, then the same again for the rollback.
        caddy_runs = [c for c in run.call_args_list if "caddy" in c.args[0]]
        self.assertEqual(len(caddy_runs), 2)
        self.assertEqual(self.leftovers(), [])

    def test_caddy_is_left_alone_when_its_config_did_not_change(self):
        plan = self.plan(caddyfile_changed=False, caddy_recreate=False, release_caddyfile=b"old caddy\n")
        with mock.patch.object(deploy, "run") as run:
            deploy.install_release(plan, self.env_lines, self.new_images, self.env.stat(), {})

        self.assertEqual(self.caddyfile.read_bytes(), b"old caddy\n")
        self.assertFalse(deploy.backup_path(self.caddyfile).exists())
        self.assertFalse(any("caddy" in c.args[0] for c in run.call_args_list))

    def test_caddy_is_recovered_even_when_the_apps_fail_to_restart(self):
        plan = self.plan()

        def run(arguments, **_):
            if "backend" in arguments:
                raise deploy.DeploymentError("Command failed: docker (exit 1).")
            return ""

        with mock.patch.object(deploy, "run", side_effect=run) as runner:
            outcome = deploy.restore_previous_release(
                plan, self.env_lines, self.old_images(), self.env.stat(), {}
            )
        plan.candidate_compose.unlink()

        self.assertTrue(outcome.startswith("failed: apps:"))
        self.assertTrue(any("caddy" in c.args[0] for c in runner.call_args_list))
        self.assertEqual(self.caddyfile.read_bytes(), b"old caddy\n")

    def test_a_failed_rollback_is_reported_not_raised(self):
        plan = self.plan()
        with mock.patch.object(
            deploy, "run", side_effect=deploy.DeploymentError("Command failed: docker (exit 1).")
        ):
            outcome = deploy.restore_previous_release(
                plan, self.env_lines, self.old_images(), self.env.stat(), {}
            )
        plan.candidate_compose.unlink()
        self.assertTrue(outcome.startswith("failed:"))


class RollbackGuardTests(unittest.TestCase):
    def test_rolls_back_only_when_the_schema_history_is_unchanged(self):
        self.assertTrue(deploy.rollback_allowed("54", "54"))
        self.assertFalse(deploy.rollback_allowed("54", "55"))
        self.assertFalse(deploy.rollback_allowed(None, None))
        self.assertFalse(deploy.rollback_allowed("54", None))

    def test_an_unreadable_schema_history_is_unknown(self):
        with mock.patch.object(
            deploy, "run", side_effect=deploy.DeploymentError("Command failed: docker (exit 2).")
        ):
            self.assertIsNone(deploy.schema_version("pg", {}))
        with mock.patch.object(deploy, "run", return_value="55"):
            self.assertEqual(deploy.schema_version("pg", {}), "55")


class PruneTests(unittest.TestCase):
    def listing(self, arguments, **_):
        if "dangling=true" in arguments:
            # A dangling old image, and the kept previous backend (digest-pulled, so untagged).
            return f"sha256:{'7' * 64}\nsha256:{'1' * 64}"
        if arguments[:3] == ["docker", "image", "ls"]:
            repository = arguments[-1]
            letter = "b" if repository.endswith("backend") else "c"
            return "\n".join(
                f"sha256:{name * 64}\tsha256:{digest * 64}"
                for name, digest in ((letter, letter), ("1", "1"), ("2", "2"), ("9", "9"))
            )
        return ""

    def keep(self):
        return {
            BACKEND,
            FRONTEND,
            f"ghcr.io/dkfarhan/dirtyduty-backend@sha256:{'1' * 64}",
            f"ghcr.io/dkfarhan/dirtyduty-frontend@sha256:{'2' * 64}",
        }

    def test_keeps_the_current_and_previous_release_and_never_touches_volumes(self):
        with mock.patch.object(deploy, "run", side_effect=self.listing) as run:
            log = deploy.prune_images(self.keep(), {})

        commands = [c.args[0] for c in run.call_args_list]
        removed = [command[-1] for command in commands if command[:3] == ["docker", "image", "rm"]]
        # Backend keeps b (current) and 1 (previous); frontend keeps c and 2; of the dangling
        # ones only 7 goes, never the kept previous release.
        self.assertEqual(
            removed,
            [
                f"sha256:{'2' * 64}",
                f"sha256:{'9' * 64}",
                f"sha256:{'1' * 64}",
                f"sha256:{'9' * 64}",
                f"sha256:{'7' * 64}",
            ],
        )
        self.assertNotIn(["docker", "image", "prune", "--force"], commands)
        self.assertIn(["docker", "builder", "prune", "--force"], commands)
        for command in commands:
            joined = " ".join(command)
            self.assertNotIn("volume", joined)
            self.assertNotIn("system", joined)
            self.assertNotIn("--all", joined)
        self.assertIn("disk free", log[-1])

    def test_a_prune_failure_only_warns(self):
        def failing(arguments, **kwargs):
            if arguments[:3] == ["docker", "builder", "prune"]:
                raise deploy.DeploymentError("Command failed: docker (exit 1).")
            return self.listing(arguments, **kwargs)

        with mock.patch.object(deploy, "run", side_effect=failing):
            log = deploy.prune_images(self.keep(), {})

        self.assertTrue(any(line.startswith("Image cleanup warning") for line in log))


class BackupEvidenceTests(unittest.TestCase):
    def test_accepts_recent_backup_with_recent_offsite_restore_verification(self):
        now = dt.datetime(2026, 10, 22, 12, tzinfo=dt.timezone.utc)
        payload = {
            "backup_id": "backup-2026-10-22",
            "offsite_copy_id": "object-version-42",
            "restore_test_id": "isolated-restore-42",
            "backup_created_at": "2026-10-22T11:00:00Z",
            "offsite_restore_verified_at": "2026-10-22T11:30:00Z",
        }

        evidence = deploy.validate_backup_evidence(payload, now)

        self.assertEqual(evidence["backup_id"], "backup-2026-10-22")

    def test_rejects_stale_or_pre_backup_offsite_verification(self):
        now = dt.datetime(2026, 10, 22, 12, tzinfo=dt.timezone.utc)
        stale = {
            "backup_id": "backup-old",
            "offsite_copy_id": "object-version-old",
            "restore_test_id": "isolated-restore-old",
            "backup_created_at": "2026-10-20T11:00:00Z",
            "offsite_restore_verified_at": "2026-10-20T12:00:00Z",
        }
        pre_backup_verification = {
            "backup_id": "backup-new",
            "offsite_copy_id": "object-version-new",
            "restore_test_id": "isolated-restore-new",
            "backup_created_at": "2026-10-22T11:00:00Z",
            "offsite_restore_verified_at": "2026-10-22T10:00:00Z",
        }

        with self.assertRaises(deploy.DeploymentError):
            deploy.validate_backup_evidence(stale, now)
        with self.assertRaises(deploy.DeploymentError):
            deploy.validate_backup_evidence(pre_backup_verification, now)


if __name__ == "__main__":
    unittest.main()
