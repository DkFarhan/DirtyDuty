#!/usr/bin/env python3
"""Root-owned, fixed-scope production deployment entry point for Oracle Linux."""

from __future__ import annotations

import base64
import datetime as dt
import fcntl
import hashlib
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Any, NamedTuple


PROJECT = "dirtyduty"
ROOT = Path("/opt/dirtyduty")
COMPOSE_FILE = ROOT / "docker-compose.production.yml"
# Bind-mounted by the caddy service as ./caddy/Caddyfile.production.
CADDYFILE = ROOT / "caddy" / "Caddyfile.production"
CADDYFILE_TARGET = "/etc/caddy/Caddyfile"
ENV_FILE = ROOT / ".env.production"
BACKUP_VERIFIER = Path("/usr/local/sbin/dirtyduty-backup-verify")
HISTORY_DIRECTORY = Path("/var/lib/dirtyduty-deploy")
HISTORY_FILE = HISTORY_DIRECTORY / "releases.jsonl"
LOCK_FILE = Path("/run/dirtyduty-deploy.lock")
BACKUP_MAX_AGE_HOURS = 24
BACKEND_REPOSITORY = "ghcr.io/dkfarhan/dirtyduty-backend"
FRONTEND_REPOSITORY = "ghcr.io/dkfarhan/dirtyduty-frontend"
SHA_PATTERN = re.compile(r"^[0-9a-f]{40}$")
DIGEST_PATTERN = re.compile(r"^sha256:[0-9a-f]{64}$")
IMAGE_PATTERN = re.compile(
    r"^(ghcr\.io/dkfarhan/dirtyduty-(?:backend|frontend))@(sha256:[0-9a-f]{64})$"
)
USERNAME_PATTERN = re.compile(r"^[A-Za-z0-9-]{1,39}$")
ENV_KEY_PATTERN = re.compile(r"^\s*(BACKEND_IMAGE|FRONTEND_IMAGE)\s*=")
# Release config files sent with the request (the Compose file is about 4 KiB).
MAX_CONFIG_BYTES = 64 * 1024
MAX_REQUEST_BYTES = 256 * 1024
REQUEST_KEYS = {
    "release_sha",
    "backend_image",
    "frontend_image",
    "registry_username",
    "registry_token",
    "compose_file",
    "caddyfile",
}
# Service settings a release's Compose file may never use: each would give a
# container control of the host.
FORBIDDEN_SERVICE_SETTINGS = (
    "privileged",
    "devices",
    "build",
    "device_cgroup_rules",
)
# The only values of these two settings a release may use: no-new-privileges takes rights away,
# and Caddy needs one capability back (ports 80 and 443) after dropping all of them.
ALLOWED_SECURITY_OPTIONS = {"no-new-privileges:true"}
ALLOWED_ADDED_CAPABILITIES = {"caddy": {"NET_BIND_SERVICE"}}
HOST_NAMESPACE_SETTINGS = ("network_mode", "pid", "ipc", "userns_mode", "uts", "cgroup")


class DeploymentError(Exception):
    """A production deployment precondition or operation failed."""


def run(
    arguments: list[str],
    *,
    environment: dict[str, str] | None = None,
    input_data: bytes | None = None,
    timeout: int = 60,
) -> str:
    result = subprocess.run(
        arguments,
        check=False,
        input=input_data,
        capture_output=True,
        timeout=timeout,
        env=environment,
    )
    if result.returncode != 0:
        raise DeploymentError(
            f"Command failed: {Path(arguments[0]).name} (exit {result.returncode})."
        )
    try:
        return result.stdout.decode("utf-8", errors="strict").strip()
    except UnicodeDecodeError as error:
        raise DeploymentError(
            f"Command returned invalid text: {Path(arguments[0]).name}."
        ) from error


def decode_config_file(value: Any, label: str) -> bytes:
    """A release config file from the request: base64 of non-empty UTF-8 text, size-capped."""
    if not isinstance(value, str) or len(value) > (MAX_CONFIG_BYTES * 4) // 3 + 4:
        raise DeploymentError(f"Deployment request contains an invalid {label}.")
    try:
        data = base64.b64decode(value.encode("ascii"), validate=True)
    except (ValueError, UnicodeEncodeError) as error:
        raise DeploymentError(f"Deployment request contains an invalid {label}.") from error
    if not data or len(data) > MAX_CONFIG_BYTES:
        raise DeploymentError(f"Deployment request {label} is empty or too large.")
    try:
        text = data.decode("utf-8", errors="strict")
    except UnicodeDecodeError as error:
        raise DeploymentError(f"Deployment request {label} is not UTF-8 text.") from error
    if "\x00" in text:
        raise DeploymentError(f"Deployment request {label} is not UTF-8 text.")
    return data


def validate_request(request: Any) -> dict[str, Any]:
    if not isinstance(request, dict) or set(request) != REQUEST_KEYS:
        raise DeploymentError("Deployment request must be a JSON object.")
    release_sha = request.get("release_sha")
    backend_image = request.get("backend_image")
    frontend_image = request.get("frontend_image")
    registry_username = request.get("registry_username")
    registry_token = request.get("registry_token")

    if not isinstance(release_sha, str) or SHA_PATTERN.fullmatch(release_sha) is None:
        raise DeploymentError("Deployment request contains an invalid commit SHA.")
    if (
        not isinstance(backend_image, str)
        or IMAGE_PATTERN.fullmatch(backend_image) is None
        or not backend_image.startswith(f"{BACKEND_REPOSITORY}@")
    ):
        raise DeploymentError("Deployment request contains an invalid backend image.")
    if (
        not isinstance(frontend_image, str)
        or IMAGE_PATTERN.fullmatch(frontend_image) is None
        or not frontend_image.startswith(f"{FRONTEND_REPOSITORY}@")
    ):
        raise DeploymentError("Deployment request contains an invalid frontend image.")
    if (
        not isinstance(registry_username, str)
        or USERNAME_PATTERN.fullmatch(registry_username) is None
    ):
        raise DeploymentError("Deployment request contains an invalid registry username.")
    if (
        not isinstance(registry_token, str)
        or not 20 <= len(registry_token) <= 512
        or any(ord(character) < 33 or ord(character) > 126 for character in registry_token)
    ):
        raise DeploymentError("Deployment request contains an invalid registry token.")

    return {
        "release_sha": release_sha,
        "backend_image": backend_image,
        "frontend_image": frontend_image,
        "registry_username": registry_username,
        "registry_token": registry_token,
        "compose_file": decode_config_file(request.get("compose_file"), "Compose file"),
        "caddyfile": decode_config_file(request.get("caddyfile"), "Caddyfile"),
    }


def require_root_owned_private_file(
    path: Path, *, secret: bool = False
) -> os.stat_result:
    try:
        metadata = path.lstat()
    except OSError as error:
        raise DeploymentError(f"Required server file is unavailable: {path.name}.") from error
    if not stat.S_ISREG(metadata.st_mode) or metadata.st_uid != 0:
        raise DeploymentError(
            f"Required server file must be a regular root-owned file: {path.name}."
        )
    if metadata.st_mode & 0o022:
        raise DeploymentError(
            f"Required server file is writable by group or others: {path.name}."
        )
    if secret and metadata.st_mode & 0o077:
        raise DeploymentError(f"Required server file is readable by group or others: {path.name}.")
    return metadata


def read_application_environment(path: Path) -> tuple[list[str], dict[str, str]]:
    require_root_owned_private_file(path, secret=True)
    try:
        lines = path.read_text(encoding="utf-8").splitlines(keepends=True)
    except (OSError, UnicodeError) as error:
        raise DeploymentError("Production environment file could not be read.") from error

    found: dict[str, str] = {}
    for line in lines:
        if ENV_KEY_PATTERN.match(line):
            key, separator, value = line.partition("=")
            key = key.strip()
            if not separator or key in found:
                raise DeploymentError("Production image settings are duplicated or malformed.")
            found[key] = value.strip()
    if set(found) != {"BACKEND_IMAGE", "FRONTEND_IMAGE"}:
        raise DeploymentError(
            "Production environment must define both application images exactly once."
        )
    for key, repository in (
        ("BACKEND_IMAGE", BACKEND_REPOSITORY),
        ("FRONTEND_IMAGE", FRONTEND_REPOSITORY),
    ):
        value = found[key]
        if not value.startswith(f"{repository}@") or DIGEST_PATTERN.fullmatch(
            value.removeprefix(f"{repository}@")
        ) is None:
            raise DeploymentError(f"{key} must contain a digest-pinned first-party GHCR image.")
    return lines, found


def image_environment(lines: list[str], images: dict[str, str]) -> str:
    replaced: set[str] = set()
    output: list[str] = []
    for line in lines:
        match = ENV_KEY_PATTERN.match(line)
        if match:
            key = match.group(1)
            output.append(f"{key}={images[key]}\n")
            replaced.add(key)
        else:
            output.append(line)
    if replaced != {"BACKEND_IMAGE", "FRONTEND_IMAGE"}:
        raise DeploymentError("Could not update both application image references.")
    return "".join(output)


def atomic_update_environment(
    old_lines: list[str], images: dict[str, str], original_stat: os.stat_result
) -> None:
    content = image_environment(old_lines, images)
    temporary_path: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="utf-8",
            dir=ENV_FILE.parent,
            prefix=".env.production.",
            delete=False,
        ) as temporary_file:
            temporary_path = Path(temporary_file.name)
            # Production credentials must never be made group/world-readable.
            os.fchmod(temporary_file.fileno(), 0o600)
            os.fchown(temporary_file.fileno(), original_stat.st_uid, original_stat.st_gid)
            temporary_file.write(content)
            temporary_file.flush()
            os.fsync(temporary_file.fileno())
        os.replace(temporary_path, ENV_FILE)
        directory_descriptor = os.open(ENV_FILE.parent, os.O_DIRECTORY)
        try:
            os.fsync(directory_descriptor)
        finally:
            os.close(directory_descriptor)
    finally:
        if temporary_path is not None and temporary_path.exists():
            temporary_path.unlink()


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def fsync_directory(directory: Path) -> None:
    descriptor = os.open(directory, os.O_DIRECTORY)
    try:
        os.fsync(descriptor)
    finally:
        os.close(descriptor)


def write_public_config_temporary(path: Path, data: bytes) -> Path:
    """Writes data to a root-owned 0644 temporary file next to path, fsynced; returns it."""
    temporary_path: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="wb", dir=path.parent, prefix=f".{path.name}.", delete=False
        ) as temporary_file:
            temporary_path = Path(temporary_file.name)
            os.fchmod(temporary_file.fileno(), 0o644)
            if os.geteuid() == 0:
                os.fchown(temporary_file.fileno(), 0, 0)
            temporary_file.write(data)
            temporary_file.flush()
            os.fsync(temporary_file.fileno())
        return temporary_path
    except BaseException:
        if temporary_path is not None and temporary_path.exists():
            temporary_path.unlink()
        raise


def atomic_write_config(path: Path, data: bytes) -> None:
    """Replaces path with data atomically (same-directory temp file, fsync, os.replace)."""
    temporary_path = write_public_config_temporary(path, data)
    try:
        os.replace(temporary_path, path)
        fsync_directory(path.parent)
    finally:
        if temporary_path.exists():
            temporary_path.unlink()


def backup_path(path: Path) -> Path:
    return path.with_name(f"{path.name}.previous")


def install_config(path: Path, data: bytes, previous: bytes) -> None:
    """Keeps the previous version as <name>.previous, then installs data in place."""
    atomic_write_config(backup_path(path), previous)
    atomic_write_config(path, data)


def read_installed_config(path: Path) -> bytes:
    require_root_owned_private_file(path)
    try:
        return path.read_bytes()
    except OSError as error:
        raise DeploymentError(f"Installed server file could not be read: {path.name}.") from error


def validate_compose_hardening(compose_config: dict[str, Any]) -> None:
    """A release Compose file runs as root on the host: allow named volumes and the one
    read-only Caddyfile bind, and nothing that reaches outside the containers."""
    services = compose_config.get("services")
    if not isinstance(services, dict):
        raise DeploymentError("Production Compose services are invalid.")
    for name, service in services.items():
        if not isinstance(service, dict):
            raise DeploymentError("Production Compose services are invalid.")
        for setting in FORBIDDEN_SERVICE_SETTINGS:
            if service.get(setting):
                raise DeploymentError(
                    f"Production Compose {name} uses a host-level setting ({setting})."
                )
        for setting, allowed in (
            ("security_opt", ALLOWED_SECURITY_OPTIONS),
            ("cap_add", ALLOWED_ADDED_CAPABILITIES.get(name, set())),
        ):
            values = service.get(setting) or []
            if not isinstance(values, list) or any(value not in allowed for value in values):
                raise DeploymentError(
                    f"Production Compose {name} uses a host-level setting ({setting})."
                )
        if service.get("cap_add") and service.get("cap_drop") != ["ALL"]:
            raise DeploymentError(
                f"Production Compose {name} adds a capability without dropping the others."
            )
        for setting in HOST_NAMESPACE_SETTINGS:
            value = service.get(setting)
            if isinstance(value, str) and (value == "host" or value.startswith("container:")):
                raise DeploymentError(
                    f"Production Compose {name} shares a host namespace ({setting})."
                )
        mounts = service.get("volumes") or []
        if not isinstance(mounts, list):
            raise DeploymentError("Production Compose volume configuration is invalid.")
        for mount in mounts:
            if not isinstance(mount, dict):
                raise DeploymentError("Production Compose volume configuration is invalid.")
            if mount.get("type") == "volume":
                continue
            if (
                name == "caddy"
                and mount.get("type") == "bind"
                and mount.get("source") == str(CADDYFILE)
                and mount.get("target") == CADDYFILE_TARGET
                and mount.get("read_only") is True
            ):
                continue
            raise DeploymentError(
                f"Production Compose {name} mounts something other than a named volume."
            )
    # A named volume can still be a host bind (local driver with type=none, o=bind,
    # device=/...): only plain local volumes are allowed.
    volumes = compose_config.get("volumes") or {}
    if not isinstance(volumes, dict):
        raise DeploymentError("Production Compose volumes are invalid.")
    for volume_name, volume in volumes.items():
        if volume is None:
            continue
        if not isinstance(volume, dict):
            raise DeploymentError("Production Compose volumes are invalid.")
        if volume.get("driver") not in (None, "local") or volume.get("driver_opts"):
            raise DeploymentError(
                f"Production Compose volume {volume_name} sets a driver or driver options."
            )
    # Networks: only the project's own bridges, never another project's or the host's.
    networks = compose_config.get("networks") or {}
    if not isinstance(networks, dict):
        raise DeploymentError("Production Compose networks are invalid.")
    for network_name, network in networks.items():
        if network is None:
            continue
        if not isinstance(network, dict):
            raise DeploymentError("Production Compose networks are invalid.")
        if (
            network.get("external")
            or network.get("driver") not in (None, "bridge")
            or network.get("driver_opts")
            or network.get("name") not in (None, f"{PROJECT}_{network_name}")
        ):
            raise DeploymentError(
                f"Production Compose network {network_name} is not a plain project network."
            )
    caddy_mounts = services.get("caddy", {}).get("volumes") or []
    if not any(
        isinstance(mount, dict)
        and mount.get("type") == "bind"
        and mount.get("source") == str(CADDYFILE)
        and mount.get("target") == CADDYFILE_TARGET
        for mount in caddy_mounts
    ):
        raise DeploymentError("Production Compose caddy must mount the production Caddyfile.")


def validate_postgres_unchanged(
    candidate: dict[str, Any], installed: dict[str, Any]
) -> None:
    """A release may not change PostgreSQL's image or storage: that needs an operator."""
    new = candidate.get("services", {}).get("postgres", {})
    old = installed.get("services", {}).get("postgres", {})
    if not isinstance(new, dict) or not isinstance(old, dict):
        raise DeploymentError("Production Compose PostgreSQL service is invalid.")
    for setting in ("image", "volumes"):
        if new.get(setting) != old.get(setting):
            raise DeploymentError(
                f"The release changes PostgreSQL's {setting}; apply that by hand, not by deploy."
            )


def utc_now() -> dt.datetime:
    return dt.datetime.now(dt.timezone.utc)


def parse_timestamp(value: Any, field: str) -> dt.datetime:
    if not isinstance(value, str):
        raise DeploymentError(f"Backup verifier did not provide {field}.")
    try:
        timestamp = dt.datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError as error:
        raise DeploymentError(f"Backup verifier returned an invalid {field}.") from error
    if timestamp.tzinfo is None:
        raise DeploymentError(f"Backup verifier returned a timezone-free {field}.")
    return timestamp.astimezone(dt.timezone.utc)


def validate_backup_evidence(payload: Any, now: dt.datetime) -> dict[str, str]:
    if not isinstance(payload, dict):
        raise DeploymentError("Backup verifier returned invalid evidence.")
    for field in ("backup_id", "offsite_copy_id", "restore_test_id"):
        value = payload.get(field)
        if not isinstance(value, str) or not value or len(value) > 256:
            raise DeploymentError(f"Backup verifier did not provide {field}.")
    backup_time = parse_timestamp(payload.get("backup_created_at"), "backup_created_at")
    verification_time = parse_timestamp(
        payload.get("offsite_restore_verified_at"), "offsite_restore_verified_at"
    )
    oldest_allowed = now - dt.timedelta(hours=BACKUP_MAX_AGE_HOURS)
    if (
        backup_time < oldest_allowed
        or verification_time < oldest_allowed
        or backup_time > now + dt.timedelta(minutes=5)
        or verification_time > now + dt.timedelta(minutes=5)
    ):
        raise DeploymentError(
            "The verified database backup or off-host recovery copy is not recent."
        )
    if verification_time < backup_time:
        raise DeploymentError("The off-host recovery verification predates the selected backup.")
    return {
        "backup_id": payload["backup_id"],
        "offsite_copy_id": payload["offsite_copy_id"],
        "restore_test_id": payload["restore_test_id"],
        "backup_created_at": backup_time.isoformat(),
        "offsite_restore_verified_at": verification_time.isoformat(),
    }


def verify_backup() -> dict[str, str]:
    require_root_owned_private_file(BACKUP_VERIFIER)
    if not os.access(BACKUP_VERIFIER, os.X_OK):
        raise DeploymentError("Required off-host backup verifier is not executable.")
    try:
        result = subprocess.run(
            [
                str(BACKUP_VERIFIER),
                "--json",
                "--max-age-hours",
                str(BACKUP_MAX_AGE_HOURS),
                "--require-offsite-restore-verification",
            ],
            check=False,
            capture_output=True,
            text=True,
            timeout=240,
        )
    except subprocess.TimeoutExpired as error:
        raise DeploymentError("Off-host backup verification timed out.") from error
    if result.returncode != 0:
        raise DeploymentError("Off-host PostgreSQL backup verification failed; deployment stopped.")
    try:
        evidence = json.loads(result.stdout)
    except json.JSONDecodeError as error:
        raise DeploymentError("Off-host backup verifier returned invalid evidence.") from error
    return validate_backup_evidence(evidence, utc_now())


def inspect_containers(service: str, environment: dict[str, str]) -> list[dict[str, Any]]:
    ids = run(
        [
            "docker",
            "ps",
            "--quiet",
            "--filter",
            f"label=com.docker.compose.project={PROJECT}",
            "--filter",
            f"label=com.docker.compose.service={service}",
        ],
        environment=environment,
    ).splitlines()
    if not ids:
        return []
    result = run(["docker", "inspect", *ids], environment=environment)
    try:
        containers = json.loads(result)
    except json.JSONDecodeError as error:
        raise DeploymentError("Docker returned invalid container metadata.") from error
    if not isinstance(containers, list) or len(containers) != len(ids):
        raise DeploymentError("Docker container inventory was incomplete.")
    return containers


def service_container_id(
    containers: list[dict[str, Any]], service: str
) -> str:
    if len(containers) != 1:
        raise DeploymentError(
            f"Expected exactly one running {service} container in project {PROJECT}."
        )
    container_id = containers[0].get("Id")
    if not isinstance(container_id, str) or not container_id:
        raise DeploymentError(f"Could not identify the running {service} container.")
    return container_id


def compose_volume_source(service: dict[str, Any], target: str) -> str:
    mounts = service.get("volumes")
    if not isinstance(mounts, list):
        raise DeploymentError("Production Compose volume configuration is missing.")
    for mount in mounts:
        if isinstance(mount, dict) and mount.get("target") == target:
            source = mount.get("source")
            if isinstance(source, str) and source:
                return source
    raise DeploymentError(f"Production Compose does not define the required mount {target}.")


def resolved_named_volume(
    compose_config: dict[str, Any], service: dict[str, Any], target: str
) -> str:
    # A service mount's source is the logical Compose volume key, while Docker
    # container Mounts[].Name is the actual (project-prefixed) engine name.
    source = compose_volume_source(service, target)
    volumes = compose_config.get("volumes")
    volume = volumes.get(source) if isinstance(volumes, dict) else None
    name = volume.get("name") if isinstance(volume, dict) else None
    if not isinstance(name, str) or not name:
        raise DeploymentError(f"Production Compose volume {source} has no resolved name.")
    return name


def container_mount(container: dict[str, Any], destination: str) -> dict[str, Any]:
    mounts = container.get("Mounts")
    if isinstance(mounts, list):
        for mount in mounts:
            if isinstance(mount, dict) and mount.get("Destination") == destination:
                return mount
    raise DeploymentError(f"Running production container is missing mount {destination}.")


def validate_live_project(
    compose_config: dict[str, Any], environment: dict[str, str]
) -> dict[str, str]:
    if compose_config.get("name") != PROJECT:
        raise DeploymentError("Production Compose resolved to an unexpected project name.")
    services = compose_config.get("services")
    if not isinstance(services, dict) or set(services) != {
        "backend",
        "frontend",
        "postgres",
        "caddy",
    }:
        raise DeploymentError(
            "Production Compose services differ from the reviewed four-service project."
        )

    expected_volumes = {
        "postgres": (
            "/var/lib/postgresql/data",
            resolved_named_volume(
                compose_config, services["postgres"], "/var/lib/postgresql/data"
            ),
        ),
        "caddy": (
            "/data",
            resolved_named_volume(compose_config, services["caddy"], "/data"),
        ),
    }
    caddy_config_volume = resolved_named_volume(
        compose_config, services["caddy"], "/config"
    )
    baseline: dict[str, str] = {}
    for service in ("postgres", "caddy", "backend", "frontend"):
        containers = inspect_containers(service, environment)
        baseline[service] = service_container_id(containers, service)
        container = containers[0]
        labels = container.get("Config", {}).get("Labels", {})
        if (
            not isinstance(labels, dict)
            or labels.get("com.docker.compose.project") != PROJECT
            or labels.get("com.docker.compose.service") != service
        ):
            raise DeploymentError(f"Running {service} container has unexpected Compose labels.")
        if container.get("State", {}).get("Status") != "running":
            raise DeploymentError(f"Running {service} container is not active.")

    postgres_mount = container_mount(
        inspect_single(baseline["postgres"], environment),
        expected_volumes["postgres"][0],
    )
    if (
        postgres_mount.get("Type") != "volume"
        or postgres_mount.get("Name") != expected_volumes["postgres"][1]
    ):
        raise DeploymentError("Live PostgreSQL data volume does not match production Compose.")

    caddy_container = inspect_single(baseline["caddy"], environment)
    caddy_data = container_mount(caddy_container, "/data")
    caddy_config = container_mount(caddy_container, "/config")
    if (
        caddy_data.get("Type") != "volume"
        or caddy_data.get("Name") != expected_volumes["caddy"][1]
        or caddy_config.get("Type") != "volume"
        or caddy_config.get("Name") != caddy_config_volume
    ):
        raise DeploymentError(
            "Live Caddy certificate/configuration volumes do not match production Compose."
        )

    postgres = inspect_single(baseline["postgres"], environment)
    if postgres.get("State", {}).get("Health", {}).get("Status") != "healthy":
        raise DeploymentError("PostgreSQL must be healthy before an application deployment.")
    return baseline


def inspect_single(container_id: str, environment: dict[str, str]) -> dict[str, Any]:
    result = run(["docker", "inspect", container_id], environment=environment)
    try:
        containers = json.loads(result)
    except json.JSONDecodeError as error:
        raise DeploymentError("Docker returned invalid container metadata.") from error
    if not isinstance(containers, list) or len(containers) != 1:
        raise DeploymentError("Docker container inspection was incomplete.")
    return containers[0]


def compose_environment(path: Path) -> dict[str, str]:
    return {
        "PATH": "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "HOME": "/root",
        "LANG": "C.UTF-8",
        "COMPOSE_DISABLE_ENV_FILE": "1",
        "DOCKER_CONFIG": str(path),
    }


def health_status(container_id: str, environment: dict[str, str]) -> str:
    container = inspect_single(container_id, environment)
    return str(container.get("State", {}).get("Health", {}).get("Status", ""))


def wait_for_container_health(
    service: str, environment: dict[str, str], *, timeout: int = 180
) -> str:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        containers = inspect_containers(service, environment)
        container_id = service_container_id(containers, service)
        status = health_status(container_id, environment)
        if status == "healthy":
            return container_id
        if status == "unhealthy":
            raise DeploymentError(f"Production {service} container is unhealthy.")
        time.sleep(5)
    raise DeploymentError(
        f"Timed out waiting for production {service} health."
    )


def verify_backend_endpoint(container_id: str, environment: dict[str, str]) -> None:
    response = run(
        [
            "docker",
            "exec",
            container_id,
            "curl",
            "--fail",
            "--silent",
            "--show-error",
            "--max-time",
            "10",
            "http://localhost:8080/actuator/health",
        ],
        environment=environment,
        timeout=20,
    )
    try:
        health = json.loads(response)
    except json.JSONDecodeError as error:
        raise DeploymentError("Spring Boot health endpoint returned invalid JSON.") from error
    if not isinstance(health, dict) or health.get("status") != "UP":
        raise DeploymentError("Spring Boot health endpoint did not report UP.")


def public_probe(url: str, environment: dict[str, str]) -> tuple[int, str]:
    response = run(
        [
            "curl",
            "--silent",
            "--show-error",
            "--output",
            "/dev/null",
            "--write-out",
            "%{http_code}\t%{redirect_url}",
            "--max-time",
            "15",
            url,
        ],
        environment=environment,
        timeout=20,
    )
    status, _, redirect = response.partition("\t")
    try:
        return int(status), redirect
    except ValueError as error:
        raise DeploymentError("Public HTTPS health probe returned an invalid status.") from error


def verify_public_routes(environment: dict[str, str], *, timeout: int = 90) -> None:
    deadline = time.monotonic() + timeout
    last_error = "Public HTTPS checks did not pass."
    while time.monotonic() < deadline:
        try:
            primary_status, _ = public_probe("https://dirtyduty.app/", environment)
            redirect_status, redirect_url = public_probe(
                "https://www.dirtyduty.app/", environment
            )
            if (
                200 <= primary_status < 300
                and redirect_status == 308
                and redirect_url == "https://dirtyduty.app/"
            ):
                return
            last_error = "Primary HTTPS or www redirect returned an unexpected result."
        except DeploymentError as error:
            last_error = str(error)
        time.sleep(5)
    raise DeploymentError(last_error)


def append_history(record: dict[str, Any]) -> None:
    HISTORY_DIRECTORY.mkdir(mode=0o700, parents=True, exist_ok=True)
    descriptor = os.open(
        HISTORY_FILE,
        os.O_WRONLY | os.O_CREAT | os.O_APPEND | os.O_NOFOLLOW,
        0o600,
    )
    try:
        metadata = os.fstat(descriptor)
        if not stat.S_ISREG(metadata.st_mode) or metadata.st_uid != 0:
            raise DeploymentError("Deployment history must be a regular root-owned file.")
        os.fchmod(descriptor, 0o600)
        data = (json.dumps(record, sort_keys=True) + "\n").encode("utf-8")
        while data:
            written = os.write(descriptor, data)
            data = data[written:]
        os.fsync(descriptor)
    finally:
        os.close(descriptor)


def previous_release() -> dict[str, Any]:
    latest: dict[str, Any] = {}
    try:
        lines = HISTORY_FILE.read_text(encoding="utf-8").splitlines()
    except FileNotFoundError:
        return latest
    except OSError as error:
        raise DeploymentError("Deployment history could not be read.") from error
    for line in reversed(lines):
        try:
            record = json.loads(line)
        except json.JSONDecodeError as error:
            raise DeploymentError("Deployment history contains invalid JSON.") from error
        if isinstance(record, dict) and record.get("status") == "success":
            return record
    return latest


def ensure_directory_permissions(path: Path, mode: int) -> None:
    path.mkdir(mode=mode, parents=True, exist_ok=True)
    metadata = path.lstat()
    if (
        not stat.S_ISDIR(metadata.st_mode)
        or metadata.st_uid != 0
        or stat.S_IMODE(metadata.st_mode) & ~mode
    ):
        raise DeploymentError(
            f"Required server directory is not a private root-owned directory: {path}."
        )


def write_candidate_environment(
    temporary_directory: Path,
    lines: list[str],
    images: dict[str, str],
) -> Path:
    candidate = temporary_directory / "compose.env"
    candidate.write_text(image_environment(lines, images), encoding="utf-8")
    os.chmod(candidate, 0o600)
    return candidate


def validate_release_compose(
    compose_config: dict[str, Any], request: dict[str, str]
) -> None:
    services = compose_config.get("services")
    if not isinstance(services, dict):
        raise DeploymentError("Production Compose services are invalid.")
    for service in ("backend", "frontend"):
        config = services.get(service)
        if (
            not isinstance(config, dict)
            or config.get("image") != request[f"{service}_image"]
            or config.get("platform") != "linux/arm64"
        ):
            raise DeploymentError(
                f"Production Compose {service} image/platform does not match the selected release."
            )
    backend_deploy = services.get("backend", {}).get("deploy")
    replicas = backend_deploy.get("replicas", 1) if isinstance(backend_deploy, dict) else 1
    if replicas != 1:
        raise DeploymentError("Production backend must remain a single instance.")


def validate_pulled_image(
    service: str, image_reference: str, release_sha: str, environment: dict[str, str]
) -> None:
    result = run(
        ["docker", "image", "inspect", image_reference],
        environment=environment,
        timeout=60,
    )
    try:
        images = json.loads(result)
    except json.JSONDecodeError as error:
        raise DeploymentError(f"Docker returned invalid {service} image metadata.") from error
    if not isinstance(images, list) or len(images) != 1:
        raise DeploymentError(f"Docker did not find exactly one pulled {service} image.")
    image = images[0]
    if not isinstance(image, dict):
        raise DeploymentError(f"Docker returned invalid {service} image metadata.")
    config = image.get("Config")
    labels = config.get("Labels") if isinstance(config, dict) else None
    repo_digests = image.get("RepoDigests")
    if (
        image.get("Os") != "linux"
        or image.get("Architecture") != "arm64"
        or not isinstance(repo_digests, list)
        or image_reference not in repo_digests
        or not isinstance(labels, dict)
        or labels.get("org.opencontainers.image.revision") != release_sha
        or labels.get("org.opencontainers.image.source")
        != "https://github.com/DkFarhan/DirtyDuty"
    ):
        raise DeploymentError(
            f"Pulled {service} image platform, digest, or source revision "
            "did not match the release."
        )


def compose_command(compose_file: Path, env_file: Path, *arguments: str) -> list[str]:
    return [
        "docker",
        "compose",
        "--project-name",
        PROJECT,
        "--project-directory",
        str(ROOT),
        "--file",
        str(compose_file),
        "--env-file",
        str(env_file),
        *arguments,
    ]


def compose_config_json(
    compose_file: Path, env_file: Path, environment: dict[str, str]
) -> dict[str, Any]:
    # The resolved config holds secrets: it is parsed here and never printed.
    output = run(
        compose_command(compose_file, env_file, "config", "--format", "json"),
        environment=environment,
        timeout=60,
    )
    try:
        config = json.loads(output)
    except json.JSONDecodeError as error:
        raise DeploymentError("Production Compose returned invalid configuration JSON.") from error
    if not isinstance(config, dict):
        raise DeploymentError("Production Compose configuration was invalid.")
    return config


def validate_caddyfile(
    caddy_container_id: str, data: bytes, environment: dict[str, str]
) -> None:
    """Validates a candidate Caddyfile with the running Caddy (its version and environment)."""
    run(
        [
            "docker",
            "exec",
            "-i",
            caddy_container_id,
            "sh",
            "-c",
            "umask 077; f=$(mktemp) && cat > \"$f\" && "
            "caddy validate --config \"$f\" --adapter caddyfile >/dev/null 2>&1; "
            "status=$?; rm -f \"$f\"; exit $status",
        ],
        environment=environment,
        input_data=data,
        timeout=60,
    )


class ConfigPlan(NamedTuple):
    """The release's config files, checked and ready to install, and what they change."""

    candidate_compose: Path
    compose_config: dict[str, Any]
    installed_compose: bytes
    installed_caddyfile: bytes
    release_compose: bytes
    release_caddyfile: bytes
    compose_changed: bool
    caddyfile_changed: bool
    caddy_recreate: bool


def prepare_config(
    request: dict[str, Any],
    candidate_env: Path,
    environment: dict[str, str],
) -> tuple[ConfigPlan, dict[str, str]]:
    """Checks the release's Compose file and Caddyfile with the candidate environment before
    anything is installed. The candidate Compose file is a temporary file next to the installed
    one (so relative paths resolve the same); on any failure it is removed and nothing changes.
    Returns the plan and the live container baseline."""
    installed_compose = read_installed_config(COMPOSE_FILE)
    installed_caddyfile = read_installed_config(CADDYFILE)
    installed_config = compose_config_json(COMPOSE_FILE, ENV_FILE, environment)
    candidate = write_public_config_temporary(COMPOSE_FILE, request["compose_file"])
    try:
        compose_config = compose_config_json(candidate, candidate_env, environment)
        validate_release_compose(compose_config, request)
        validate_compose_hardening(compose_config)
        validate_postgres_unchanged(compose_config, installed_config)
        baseline = validate_live_project(compose_config, environment)
        caddyfile_changed = request["caddyfile"] != installed_caddyfile
        if caddyfile_changed:
            validate_caddyfile(baseline["caddy"], request["caddyfile"], environment)
        caddy_recreate = caddyfile_changed or compose_config["services"].get(
            "caddy"
        ) != installed_config.get("services", {}).get("caddy")
        plan = ConfigPlan(
            candidate_compose=candidate,
            compose_config=compose_config,
            installed_compose=installed_compose,
            installed_caddyfile=installed_caddyfile,
            release_compose=request["compose_file"],
            release_caddyfile=request["caddyfile"],
            compose_changed=request["compose_file"] != installed_compose,
            caddyfile_changed=caddyfile_changed,
            caddy_recreate=caddy_recreate,
        )
        return plan, baseline
    except BaseException:
        if candidate.exists():
            candidate.unlink()
        raise


def start_apps(environment: dict[str, str]) -> None:
    run(
        compose_command(
            COMPOSE_FILE, ENV_FILE, "up", "--detach", "--no-build", "--no-deps", "backend", "frontend"
        ),
        environment=environment,
        timeout=600,
    )


def recreate_caddy(environment: dict[str, str]) -> None:
    # The Caddyfile is a bind mount of one file: a replaced file is a new inode the running
    # container never sees, so Caddy is recreated (not reloaded) when it changed.
    run(
        compose_command(
            COMPOSE_FILE,
            ENV_FILE,
            "up",
            "--detach",
            "--no-build",
            "--no-deps",
            "--force-recreate",
            "caddy",
        ),
        environment=environment,
        timeout=300,
    )


def start_services(plan: ConfigPlan, environment: dict[str, str]) -> None:
    start_apps(environment)
    if plan.caddy_recreate:
        recreate_caddy(environment)


def install_release(
    plan: ConfigPlan,
    lines: list[str],
    images: dict[str, str],
    environment_metadata: os.stat_result,
    environment: dict[str, str],
) -> None:
    """Installs the image lines and the release's config files (each keeping its previous
    version as <name>.previous), then updates the services."""
    atomic_update_environment(lines, images, environment_metadata)
    if plan.compose_changed:
        atomic_write_config(backup_path(COMPOSE_FILE), plan.installed_compose)
        os.replace(plan.candidate_compose, COMPOSE_FILE)
        fsync_directory(COMPOSE_FILE.parent)
    if plan.caddyfile_changed:
        install_config(CADDYFILE, plan.release_caddyfile, plan.installed_caddyfile)
    start_services(plan, environment)


def restore_previous_release(
    plan: ConfigPlan,
    lines: list[str],
    previous_images: dict[str, str],
    environment_metadata: os.stat_result,
    environment: dict[str, str],
) -> str:
    """After a failed deploy: the previous images, Compose file and Caddyfile together, and the
    services restarted on them. The apps and Caddy are recovered independently, so a failure in
    one never leaves the other on the rejected release. Returns what happened, for the history;
    never raises."""

    def describe(error: BaseException) -> str:
        return str(error) if isinstance(error, DeploymentError) else type(error).__name__

    failures: list[str] = []
    try:
        atomic_update_environment(lines, previous_images, environment_metadata)
        if plan.compose_changed:
            atomic_write_config(COMPOSE_FILE, plan.installed_compose)
        if plan.caddyfile_changed:
            atomic_write_config(CADDYFILE, plan.installed_caddyfile)
    except (DeploymentError, OSError) as error:
        failures.append(f"files: {describe(error)}")
    try:
        start_apps(environment)
        wait_for_container_health("backend", environment)
        wait_for_container_health("frontend", environment)
    except (DeploymentError, OSError, subprocess.TimeoutExpired) as error:
        failures.append(f"apps: {describe(error)}")
    if plan.caddy_recreate:
        try:
            recreate_caddy(environment)
        except (DeploymentError, OSError, subprocess.TimeoutExpired) as error:
            failures.append(f"caddy: {describe(error)}")
    return "restored" if not failures else "failed: " + "; ".join(failures)


def schema_version(postgres_container_id: str, environment: dict[str, str]) -> str | None:
    """The newest applied Flyway migration (installed_rank), or None when it can't be read."""
    try:
        value = run(
            [
                "docker",
                "exec",
                postgres_container_id,
                "sh",
                "-c",
                'psql -X -q -At -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c '
                '"SELECT COALESCE(MAX(installed_rank), 0) FROM flyway_schema_history"',
            ],
            environment=environment,
            timeout=30,
        )
    except (DeploymentError, OSError, subprocess.TimeoutExpired):
        return None
    return value if value.isdigit() else None


def rollback_allowed(before: str | None, after: str | None) -> bool:
    """Migrations are forward-only: the previous backend goes back only when the database is
    provably where it was. A changed (or unreadable) schema history means recovering forward."""
    return before is not None and before == after


def disk_free_bytes() -> int | None:
    path = Path("/var/lib/docker")
    try:
        return shutil.disk_usage(path if path.exists() else Path("/")).free
    except OSError:
        return None


def format_bytes(value: int | None) -> str:
    return "unknown" if value is None else f"{value / 1024 ** 3:.1f} GiB"


def prune_images(keep: set[str], environment: dict[str, str]) -> list[str]:
    """After a healthy deploy: removes first-party backend/frontend images other than those in
    keep (the current and previous release), then other dangling images and the build cache.
    Never touches volumes. Returns log lines; never raises (a failure is only a warning)."""
    log: list[str] = []
    before = disk_free_bytes()
    removed = 0
    keep_ids: set[str] = set()
    try:
        for repository in (BACKEND_REPOSITORY, FRONTEND_REPOSITORY):
            listing = run(
                [
                    "docker",
                    "image",
                    "ls",
                    "--no-trunc",
                    "--digests",
                    "--format",
                    "{{.ID}}\t{{.Digest}}",
                    repository,
                ],
                environment=environment,
            )
            repository_keep: set[str] = set()
            all_ids: set[str] = set()
            for line in listing.splitlines():
                image_id, _, digest = line.partition("\t")
                if not image_id:
                    continue
                all_ids.add(image_id)
                if f"{repository}@{digest}" in keep:
                    repository_keep.add(image_id)
            keep_ids |= repository_keep
            for image_id in sorted(all_ids - repository_keep):
                try:
                    run(["docker", "image", "rm", image_id], environment=environment)
                    removed += 1
                except DeploymentError:
                    log.append("Image cleanup: an old image could not be removed (in use?).")
        # Not `docker image prune`: an image pulled by digest has no tag, so it counts as dangling
        # and the kept previous release would go with it. Dangling images go one by one instead,
        # except the kept ones.
        dangling = run(
            ["docker", "image", "ls", "--no-trunc", "--quiet", "--filter", "dangling=true"],
            environment=environment,
        )
        for image_id in sorted(set(dangling.split()) - keep_ids):
            try:
                run(["docker", "image", "rm", image_id], environment=environment)
                removed += 1
            except DeploymentError:
                log.append("Image cleanup: a dangling image could not be removed (in use?).")
        run(["docker", "builder", "prune", "--force"], environment=environment, timeout=300)
    except (DeploymentError, OSError, subprocess.TimeoutExpired) as error:
        message = str(error) if isinstance(error, DeploymentError) else type(error).__name__
        log.append(f"Image cleanup warning: {message}")
    log.append(
        f"Image cleanup: removed {removed} old image(s); disk free "
        f"{format_bytes(before)} -> {format_bytes(disk_free_bytes())}."
    )
    return log


def execute_deployment(request: dict[str, Any]) -> dict[str, Any]:
    if os.geteuid() != 0:
        raise DeploymentError("Production deployment entry point must run as root.")
    ensure_directory_permissions(Path("/opt"), 0o755)
    ensure_directory_permissions(Path("/var"), 0o755)
    ensure_directory_permissions(Path("/var/lib"), 0o755)
    ensure_directory_permissions(ROOT, 0o755)
    ensure_directory_permissions(HISTORY_DIRECTORY, 0o700)
    ensure_directory_permissions(LOCK_FILE.parent, 0o755)
    previous = {
        "commit": None,
        "backend_image": None,
        "frontend_image": None,
    }
    record: dict[str, Any] = {
        "release_sha": request["release_sha"],
        "backend_image": request["backend_image"],
        "frontend_image": request["frontend_image"],
        "requested_at": utc_now().isoformat(),
        "status": "failure",
        "previous_release": previous,
        "backup": None,
        "config": {
            "compose_sha256": sha256_hex(request["compose_file"]),
            "caddyfile_sha256": sha256_hex(request["caddyfile"]),
        },
        "rollback": None,
        "completed_at": None,
        "failure": None,
    }
    lock_descriptor = os.open(
        LOCK_FILE,
        os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW,
        0o600,
    )
    try:
        lock_metadata = os.fstat(lock_descriptor)
        if not stat.S_ISREG(lock_metadata.st_mode) or lock_metadata.st_uid != 0:
            raise DeploymentError("Production deployment lock must be a root-owned regular file.")
        os.fchmod(lock_descriptor, 0o600)
        fcntl.flock(lock_descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError as error:
        os.close(lock_descriptor)
        raise DeploymentError("Another production deployment is already running.") from error
    except (DeploymentError, OSError):
        os.close(lock_descriptor)
        raise

    try:
        require_root_owned_private_file(COMPOSE_FILE)
        require_root_owned_private_file(CADDYFILE)
        environment_metadata = require_root_owned_private_file(ENV_FILE, secret=True)
        lines, current_images = read_application_environment(ENV_FILE)
        history = previous_release()
        previous = {
            "commit": history.get("release_sha"),
            "backend_image": history.get(
                "backend_image", current_images["BACKEND_IMAGE"]
            ),
            "frontend_image": history.get(
                "frontend_image", current_images["FRONTEND_IMAGE"]
            ),
        }
        record["previous_release"] = previous

        for directory in (ROOT, ROOT / "caddy"):
            metadata = directory.lstat()
            if (
                not stat.S_ISDIR(metadata.st_mode)
                or metadata.st_uid != 0
                or metadata.st_mode & 0o022
            ):
                raise DeploymentError(
                    "Production Compose directory must be protected and root-owned."
                )

        verifier_metadata = require_root_owned_private_file(BACKUP_VERIFIER)
        if verifier_metadata.st_mode & 0o022 or not os.access(BACKUP_VERIFIER, os.X_OK):
            raise DeploymentError(
                "Off-host backup verifier must be executable and root-owned."
            )
        backup = verify_backup()
        record["backup"] = backup

        images = {
            "BACKEND_IMAGE": request["backend_image"],
            "FRONTEND_IMAGE": request["frontend_image"],
        }
        with tempfile.TemporaryDirectory(
            prefix="dirtyduty-deploy-", dir="/run"
        ) as temporary_directory_name:
            temporary_directory = Path(temporary_directory_name)
            os.chmod(temporary_directory, 0o700)
            docker_config = temporary_directory / "docker"
            docker_config.mkdir(mode=0o700)
            docker_environment = compose_environment(docker_config)
            run(
                [
                    "docker",
                    "login",
                    "ghcr.io",
                    "--username",
                    request["registry_username"],
                    "--password-stdin",
                ],
                environment=docker_environment,
                input_data=(request["registry_token"] + "\n").encode("ascii"),
                timeout=30,
            )
            candidate_env = write_candidate_environment(
                temporary_directory, lines, images
            )
            # Compose uses the protected candidate files instead of mutating or printing secrets.
            plan, baseline = prepare_config(request, candidate_env, docker_environment)
            record["config"].update(
                {
                    "previous_compose_sha256": sha256_hex(plan.installed_compose),
                    "previous_caddyfile_sha256": sha256_hex(plan.installed_caddyfile),
                    "compose_changed": plan.compose_changed,
                    "caddyfile_changed": plan.caddyfile_changed,
                    "caddy_recreated": plan.caddy_recreate,
                }
            )
            installing = False
            try:
                for service, image in (
                    ("backend", request["backend_image"]),
                    ("frontend", request["frontend_image"]),
                ):
                    run(
                        [
                            "docker",
                            "pull",
                            image,
                        ],
                        environment=docker_environment,
                        timeout=900,
                    )
                    validate_pulled_image(
                        service, image, request["release_sha"], docker_environment
                    )

                schema_before = schema_version(baseline["postgres"], docker_environment)
                installing = True
                install_release(
                    plan, lines, images, environment_metadata, docker_environment
                )

                backend_id = wait_for_container_health("backend", docker_environment)
                frontend_id = wait_for_container_health("frontend", docker_environment)
                for service, container_id, expected_image in (
                    ("backend", backend_id, request["backend_image"]),
                    ("frontend", frontend_id, request["frontend_image"]),
                ):
                    container = inspect_single(container_id, docker_environment)
                    if container.get("Config", {}).get("Image") != expected_image:
                        raise DeploymentError(
                            f"Production {service} is not running the requested immutable image."
                        )
                verify_backend_endpoint(backend_id, docker_environment)
                verify_public_routes(docker_environment)

                checked = ("postgres",) if plan.caddy_recreate else ("postgres", "caddy")
                for service in checked:
                    containers = inspect_containers(service, docker_environment)
                    if service_container_id(containers, service) != baseline[service]:
                        raise DeploymentError(f"Production {service} was unexpectedly recreated.")
            except (DeploymentError, OSError, subprocess.TimeoutExpired, json.JSONDecodeError):
                if installing:
                    schema_after = schema_version(baseline["postgres"], docker_environment)
                    if rollback_allowed(schema_before, schema_after):
                        record["rollback"] = restore_previous_release(
                            plan, lines, current_images, environment_metadata, docker_environment
                        )
                    else:
                        record["rollback"] = (
                            "skipped: the database schema changed (or could not be read); "
                            "recover forward with a fixed release"
                        )
                raise
            finally:
                if plan.candidate_compose.exists():
                    plan.candidate_compose.unlink()

        record["status"] = "success"
        record["completed_at"] = utc_now().isoformat()
        append_history(record)
        # Cleanup only after a healthy, recorded deploy; it never fails or undoes it.
        keep = {
            request["backend_image"],
            request["frontend_image"],
            *(
                image
                for image in (previous.get("backend_image"), previous.get("frontend_image"))
                if isinstance(image, str)
            ),
        }
        try:
            with tempfile.TemporaryDirectory(
                prefix="dirtyduty-prune-", dir="/run"
            ) as prune_directory:
                os.chmod(prune_directory, 0o700)
                for line in prune_images(keep, compose_environment(Path(prune_directory))):
                    print(line, file=sys.stderr)
        except OSError:
            print("Image cleanup warning: could not start.", file=sys.stderr)
        print(
            json.dumps(
                {
                    "status": "success",
                    "release_sha": request["release_sha"],
                    "backend_image": request["backend_image"],
                    "frontend_image": request["frontend_image"],
                    "completed_at": record["completed_at"],
                    "previous_release": previous,
                    "config": record["config"],
                },
                sort_keys=True,
            )
        )
        return record
    except (DeploymentError, OSError, subprocess.TimeoutExpired, json.JSONDecodeError) as error:
        record["failure"] = (
            str(error)
            if isinstance(error, DeploymentError)
            else f"Deployment operation failed ({type(error).__name__})."
        )
        record["completed_at"] = utc_now().isoformat()
        append_history(record)
        raise DeploymentError(record["failure"]) from error
    finally:
        os.close(lock_descriptor)


def main() -> int:
    try:
        request_bytes = sys.stdin.buffer.read(MAX_REQUEST_BYTES + 1)
        if len(request_bytes) > MAX_REQUEST_BYTES:
            raise DeploymentError("Deployment request exceeded the allowed size.")
        request = validate_request(json.loads(request_bytes))
        execute_deployment(request)
        return 0
    except (DeploymentError, OSError, json.JSONDecodeError) as error:
        message = (
            str(error)
            if isinstance(error, DeploymentError)
            else "Production deployment failed."
        )
        print(f"Production deployment failed: {message}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
