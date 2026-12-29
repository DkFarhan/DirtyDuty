"""Runs the production Caddyfile in front of an echo server and checks what the backend is told and
which answers are compressed.

Needs Caddy: CADDY_TEST_IMAGE (a Docker image, on Linux, as in CI) or CADDY_TEST_BINARY (a local
caddy). Skipped when neither is set. Only host names, ports, TLS and the trusted range are adapted.
"""

import gzip
import http.client
import json
import os
import re
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

CADDYFILE = Path(__file__).resolve().parent.parent / "caddy" / "Caddyfile.production"
IMAGE = os.environ.get("CADDY_TEST_IMAGE")
BINARY = os.environ.get("CADDY_TEST_BINARY")
VISITORS = ("203.0.113.7", "2001:db8:1:2::7")
FAKE = "198.51.100.66"


class Echo(BaseHTTPRequestHandler):
    """Answers with the request headers it got, as the backend would see them."""

    def do_GET(self):
        body = json.dumps([[name.lower(), value] for name, value in self.headers.items()]).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "public, max-age=14400")
        self.send_header("Set-Cookie", "first=1; Path=/; HttpOnly")
        self.send_header("Set-Cookie", "second=2; Path=/; HttpOnly")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


def free_port():
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


def adapted_config(trusted, port, http_port, echo_port):
    def replace(pattern, replacement, text):
        text, count = re.subn(pattern, lambda _: replacement, text, flags=re.M)
        assert count == 1, f"{pattern!r} matched {count} times"
        return text

    text = CADDYFILE.read_text()
    text = replace(
        r"trusted_proxies static (?:[^\n]*\\\n)*[^\n]*", f"trusted_proxies static {trusted}", text
    )
    text = replace(
        r"^  email .*$",
        "  admin off\n  local_certs\n  skip_install_trust\n"
        f"  http_port {http_port}\n  https_port {port}",
        text,
    )
    text = replace(r"^  tls .*$", "  tls internal", text)
    text = replace(r"backend:8080", f"127.0.0.1:{echo_port}", text)
    return replace(r"frontend:3000", f"127.0.0.1:{echo_port}", text)


class ClientAddressChecks:
    """`direct` connects straight to Caddy; `proxy` is the one trusted address."""

    direct: str
    proxy: str

    @classmethod
    def setUpClass(cls):
        cls.echo = ThreadingHTTPServer(("127.0.0.1", 0), Echo)
        threading.Thread(target=cls.echo.serve_forever, daemon=True).start()
        cls.addClassCleanup(cls.echo.server_close)
        cls.addClassCleanup(cls.echo.shutdown)
        folder = tempfile.TemporaryDirectory()
        cls.addClassCleanup(folder.cleanup)
        cls.port = free_port()
        config = Path(folder.name) / "Caddyfile"
        config.write_text(
            adapted_config(cls.proxy, cls.port, free_port(), cls.echo.server_address[1])
        )
        arguments = ["caddy", "run", "--config", str(config), "--adapter", "caddyfile"]
        environment = dict(os.environ)
        if IMAGE:
            name = f"caddy-client-address-{uuid.uuid4().hex[:12]}"
            mount = f"{config}:{config}:ro"
            arguments = [
                *("docker", "run", "--rm", "--name", name, "--network", "host", "-v", mount),
                *(IMAGE, *arguments),
            ]
        else:
            arguments[0] = BINARY
            environment |= {"XDG_DATA_HOME": folder.name, "XDG_CONFIG_HOME": folder.name}
        cls.log = open(Path(folder.name) / "caddy.log", "w+")
        cls.addClassCleanup(cls.log.close)
        cls.caddy = subprocess.Popen(
            arguments, env=environment, stdout=cls.log, stderr=subprocess.STDOUT
        )
        cls.addClassCleanup(cls.stop_caddy, name if IMAGE else None)
        cls.wait_until_ready()

    @classmethod
    def stop_caddy(cls, container):
        if container:
            subprocess.run(["docker", "stop", "-t", "2", container], capture_output=True)
        else:
            cls.caddy.terminate()
        cls.caddy.wait(timeout=20)

    @classmethod
    def wait_until_ready(cls):
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline and cls.caddy.poll() is None:
            try:
                cls.get(cls.direct, "/api/ready")
                return
            except OSError:
                time.sleep(0.2)
        cls.log.seek(0)
        raise AssertionError(f"Caddy did not start:\n{cls.log.read()}")

    @classmethod
    def get(cls, address, path="/api/echo", headers=None, host="dirtyduty.app"):
        """A request to Caddy over loopback, so the address connected to is also the source."""
        context = ssl.create_default_context()
        # Caddy's own test certificate.
        context.check_hostname = False
        context.verify_mode = ssl.CERT_NONE
        with socket.create_connection((address, cls.port), timeout=5) as plain:
            with context.wrap_socket(plain, server_hostname=host) as secure:
                connection = http.client.HTTPConnection(host)
                connection.sock = secure
                connection.request("GET", path, headers={"Host": host, **(headers or {})})
                response = connection.getresponse()
                return response, response.read()

    def backend_saw(self, address, headers=None):
        response, body = self.get(address, headers=headers)
        self.assertEqual(response.status, 200)
        seen = {}
        for name, value in json.loads(body):
            seen.setdefault(name, []).append(value)
        return seen

    def test_direct_visitor_is_seen_by_their_own_address(self):
        seen = self.backend_saw(self.direct)
        self.assertEqual(seen["x-forwarded-for"], [self.direct])
        self.assertEqual(seen["x-forwarded-proto"], ["https"])
        self.assertEqual(seen["x-forwarded-host"], ["dirtyduty.app"])

    def test_direct_visitor_cannot_fake_an_address(self):
        seen = self.backend_saw(
            self.direct,
            {"CF-Connecting-IP": FAKE, "X-Forwarded-For": FAKE, "Forwarded": f"for={FAKE}"},
        )
        self.assertEqual(seen["x-forwarded-for"], [self.direct])
        self.assertNotIn("forwarded", seen)

    def test_trusted_proxy_names_the_visitor(self):
        for visitor in VISITORS:
            with self.subTest(visitor=visitor):
                seen = self.backend_saw(self.proxy, {"CF-Connecting-IP": visitor})
                self.assertEqual(seen["x-forwarded-for"], [visitor])

    def test_fake_headers_through_the_trusted_proxy_are_ignored(self):
        for visitor in VISITORS:
            with self.subTest(visitor=visitor):
                seen = self.backend_saw(
                    self.proxy,
                    {
                        "CF-Connecting-IP": visitor,
                        "X-Forwarded-For": f"{FAKE}, {visitor}",
                        "X-Forwarded-Proto": "http",
                        "X-Forwarded-Host": "evil.example",
                        "Forwarded": f"for={FAKE};host=evil.example;proto=http",
                        "X-Forwarded-Port": "81",
                        "X-Forwarded-Prefix": "/evil",
                        "X-Forwarded-Ssl": "off",
                    },
                )
                self.assertEqual(seen["x-forwarded-for"], [visitor])
                self.assertEqual(seen["x-forwarded-proto"], ["https"])
                self.assertEqual(seen["x-forwarded-host"], ["dirtyduty.app"])
                for name in ("forwarded", "x-forwarded-port", "x-forwarded-prefix",
                             "x-forwarded-ssl"):
                    self.assertNotIn(name, seen)

    def test_api_answers_are_compressed(self):
        # Long enough to be worth compressing.
        long = {"X-Long": "word " * 400}
        for path in ("/api/households/1/dashboard", "/api/households", "/api/notifications/page",
                     "/api/households/1/members"):
            with self.subTest(path=path):
                plain, body = self.get(self.direct, path, long)
                self.assertIsNone(plain.headers["Content-Encoding"])
                packed, small = self.get(self.direct, path, {"Accept-Encoding": "gzip", **long})
                self.assertEqual(packed.headers["Content-Encoding"], "gzip")
                self.assertLess(len(small), len(body))
                self.assertIn(b"word word", gzip.decompress(small))
                self.assertIn("Accept-Encoding", packed.headers["Vary"])
                # Everything else stays as it is.
                changed = {"content-encoding", "content-length", "vary", "date"}
                self.assertEqual(*(
                    sorted((name.lower(), value) for name, value in answer.headers.items()
                           if name.lower() not in changed)
                    for answer in (plain, packed)
                ))

    def test_secrets_and_pages_are_not_compressed(self):
        long = {"Accept-Encoding": "zstd, gzip", "X-Long": "word " * 400}
        for path in ("/api/auth/me", "/api/auth/csrf", "/api/household-links/preview",
                     "/api/households/1/invite-link", "/api/households/1/invite-link/reset",
                     "/api/notifications/push/public-key", "/api/notifications/push-subscriptions",
                     "/api/notifications/push-subscriptions/confirm", "/", "/service-worker.js"):
            with self.subTest(path=path):
                answer, _ = self.get(self.direct, path, long)
                self.assertIsNone(answer.headers["Content-Encoding"])

    def test_the_rest_is_the_same_with_and_without_the_proxy(self):
        for address in (self.direct, self.proxy):
            with self.subTest(address=address):
                worker, _ = self.get(address, "/service-worker.js")
                self.assertEqual(worker.headers.get_all("Cache-Control"), ["no-cache"])
                page, _ = self.get(address, "/")
                self.assertEqual(page.headers["Cache-Control"], "public, max-age=14400")
                self.assertEqual(page.headers["X-Frame-Options"], "DENY")
                www, _ = self.get(address, "/", host="www.dirtyduty.app")
                self.assertEqual((www.status, www.headers["Location"]),
                                 (308, "https://dirtyduty.app/"))


@unittest.skipUnless(IMAGE or BINARY, "needs CADDY_TEST_IMAGE or CADDY_TEST_BINARY")
class ProxyOverIpv6Test(ClientAddressChecks, unittest.TestCase):
    direct, proxy = "127.0.0.1", "::1"


@unittest.skipUnless(IMAGE or BINARY, "needs CADDY_TEST_IMAGE or CADDY_TEST_BINARY")
class ProxyOverIpv4Test(ClientAddressChecks, unittest.TestCase):
    direct, proxy = "::1", "127.0.0.1"


if __name__ == "__main__":
    unittest.main()
