"""The production Caddyfile sends the security headers and keeps its proxy blocks as they are."""

import re
import unittest
from pathlib import Path

CADDYFILE = Path(__file__).resolve().parent.parent / "caddy" / "Caddyfile.production"

REQUIRED_HEADERS = {
    "Strict-Transport-Security": "max-age=31536000; includeSubDomains",
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "strict-origin-when-cross-origin",
    "X-Frame-Options": "DENY",
    "Cross-Origin-Opener-Policy": "same-origin-allow-popups",
    "X-XSS-Protection": "0",
}


class CaddyfileHeadersTest(unittest.TestCase):
    def setUp(self):
        self.text = CADDYFILE.read_text()

    def test_security_headers_are_set(self):
        for name, value in REQUIRED_HEADERS.items():
            with self.subTest(header=name):
                self.assertRegex(self.text, rf'\n\s*{re.escape(name)} "{re.escape(value)}"\n')
        self.assertRegex(self.text, r'\n\s*Permissions-Policy "[^"]*camera=\(\)[^"]*"\n')

    def test_server_identification_is_removed(self):
        self.assertRegex(self.text, r"\n\s*-Server\n")
        self.assertRegex(self.text, r"\n\s*-X-Powered-By\n")
        self.assertRegex(self.text, r"\n\s*-Via\n")

    def test_headers_replace_the_upstreams_copies(self):
        block = self.text.split("(security_headers) {", 1)[1].split("\n}\n", 1)[0]
        self.assertRegex(block, r"\n\s*defer\n")

    def test_api_gets_corp_and_auth_api_no_store(self):
        self.assertIn('header @api >Cross-Origin-Resource-Policy "same-origin"', self.text)
        self.assertIn("@authApi path /api/auth/*", self.text)
        self.assertIn('header @authApi >Cache-Control "no-store"', self.text)

    def test_both_sites_import_the_headers(self):
        for site in ("www.dirtyduty.app {", "dirtyduty.app {"):
            with self.subTest(site=site):
                block = self.text.split("\n" + site, 1)[1].split("\n}\n", 1)[0]
                self.assertIn("import security_headers", block)

    def test_proxy_blocks_set_the_client_address_headers(self):
        self.assertIn(
            "    reverse_proxy backend:8080 {\n"
            "      header_up X-Forwarded-For {remote_host}\n"
            "      header_up -Forwarded\n"
            "    }\n",
            self.text,
        )
        self.assertIn("    reverse_proxy frontend:3000\n", self.text)


if __name__ == "__main__":
    unittest.main()
