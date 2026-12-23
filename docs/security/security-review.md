# Security review (E6): OWASP ASVS 5.0 Level 2 + Top 10

December 2026. Scope: the backend API (Spring Boot), the frontend (Next.js), the production
Caddy front door, container images, CI/CD workflows and dependencies. Method: code review against
ASVS 5.0 L2, generated integration tests over every API endpoint, dependency and image scanners,
and ZAP (baseline in CI, plus an authenticated active scan of a throwaway stack).

Severity: **Critical**: remote compromise or cross-tenant data access with no preconditions.
**High**: a real exploit path or a known-exploitable component shipped. **Medium**: a missing
defence or a weakness that needs other conditions. **Low / Info**: hardening.

## Findings

| # | Sev. | Area | Finding | Status |
|---|------|------|---------|--------|
| 1 | High | SSRF (A10, ASVS V12/V13) | Web Push endpoints come from the client, and the server POSTs to them. The check allowed any HTTPS host, IP literals, IPv6 unique-local (fc00::/7), CGNAT (100.64/10) and other reserved ranges, and only ran when the subscription was saved (DNS could change before a send). | **Fixed.** `PushEndpointPolicy`: https on 443, no user info, a host name (no IP literals) on the browser push-service allowlist (fcm.googleapis.com, web.push.apple.com, \*.push.services.mozilla.com, \*.notify.windows.com), every resolved address public when the subscription is saved. At send time the URL rules are checked again (a refused URL deactivates the subscription). DNS is not checked again at send: a resolver hiccup must not deactivate subscriptions, and the allowlisted hosts are the browser vendors' own. The HTTP client doesn't follow redirects for POST. |
| 2 | High | Components (A06) | `org.asynchttpclient:async-http-client` 2.12.4 (14 advisories: 1 critical, 5 high, via Netty) came in through `web-push`, unused: only `PushAsyncService` needs it, and the app uses the synchronous `PushService`. | **Fixed.** Excluded in pom.xml. OSV over the resolved tree: 14 → 0. |
| 3 | High | Components (A06) | Frontend tooling: pnpm 12.3.4 (GHSA-jg5c-8mvg-5wph, 10.0). Transitive: cross-spawn 7.0.6 (9.2), ip-address 10.2.0, semver 6.3.1, vite 7.3.6. | **Fixed.** pnpm 12.30.1 in package.json, CI and the Dockerfile. Same-major overrides in pnpm-workspace.yaml. OSV: 19 → 0. |
| 4 | High | Components (A06) | The frontend image shipped Node's bundled npm and corepack (with cross-spawn, brace-expansion, tar, pacote… advisories: 1 critical, 36 high) and an old busybox (3 high). The server needs none of them. | **Fixed.** The runner stage removes npm, npx and corepack and runs `apk upgrade`. Trivy (fixable critical/high): 39 → 0. Backend image: 0. |
| 5 | Medium | Error handling (ASVS V16) | Malformed JSON, unknown enum values, wrong parameter types and transfer-ownership without `userId` answered 500 through the catch-all. | **Fixed.** 400 (415 for a non-JSON body), with generic messages. |
| 6 | Medium | Resource limits (ASVS V2/V4) | No cap on JSON request bodies (only per-field length checks after parsing). | **Fixed.** `RequestBodyLimitFilter`: 256 KiB for /api/\*. 413 on a declared length, counted for chunked bodies. |
| 7 | Medium | Rate limits (ASVS V2) | Writes that notify other people or send a push (board posts, reminders, list items, thanks, push test) had no request-rate limit. | **Fixed.** `WriteRateLimits`, per person per minute: posts 10, reminders 10, list items 60, thanks 30, invite-link resets 5, push test 5. Over the limit: 429. Login, signup, verification, password reset and invite links already had persistent limits. |
| 8 | Medium | Headers (A05, ASVS V3) | Pages had no HSTS, nosniff, X-Frame-Options, Referrer-Policy, Permissions-Policy or COOP. Responses carried `Server: Caddy` and `X-Powered-By: Next.js`. | **Fixed** in Caddy and Next (`poweredByHeader: false`). See "Headers". |
| 9 | Medium | CSP (ASVS V3) | No Content-Security-Policy. | **Report-Only** with a per-request nonce, and a collector at POST /api/csp-report shown in Insights → Security. Enforcing it is deferred until reports are quiet (see "Enforcing the CSP"). |
| 10 | Medium | CI/CD (A08) | Third-party actions were referenced by tag (only checkout was pinned), and most checkouts kept the token in .git/config. | **Fixed.** Every action is pinned to a commit SHA with its version as a comment, and every checkout sets `persist-credentials: false`. Dependabot keeps actions and base-image digests current. |
| 11 | Medium | Supply chain (A08) | No vulnerability gate on images, no SBOM, base images unpinned. | **Fixed.** The publish workflow scans both images with Trivy (fails on fixable critical/high before the deploy artifact exists) and uploads CycloneDX SBOMs. CI runs OSV over both dependency trees. Base images are pinned by digest. |
| 12 | Low | Error handling | An exception in a public endpoint was re-dispatched to /error, which wasn't permitted, so it came back as a misleading 401 "Authentication required". This likely explains the E5 "401 on login right after logout" observation. | **Fixed.** /error is permitted. Error bodies never include stack traces, exception names or messages (`server.error.*`). |
| 13 | Low | Logging (ASVS V16) | No security event log. | **Fixed.** Logger `security.events`: login success (user id), authentication failure (sign-in or password re-check), throttling, 403 refusals and rate limits. Never emails, IPs, passwords, tokens or codes. Existing logs were checked: none print secrets. |
| 14 | Info | CI/CD | zizmor flags `workflow_run` in publish-images as a dangerous trigger. | **Accepted, annotated.** It only runs for push-to-main CI runs in this repo and checks out the exact CI-validated SHA. No PR code or artifacts. |
| 15 | Low | Availability | Pre-existing: concurrent `POST /board/seen` calls from the same person can deadlock in Postgres (FK `KEY SHARE` on board_posts vs a post update) and answer 500. Seen once in a local e2e run. No security impact. | **Deferred.** Order the writes or retry on deadlock (a separate change). |

**Checked, no change needed**

- **Access control.** `AccessControlIntegrationTest` discovers all 139 endpoints from Spring's handler mappings, so new endpoints are covered automatically:
  - Signed out: 401 everywhere except the public auth and beacon routes.
  - A member of another household gets 403/404 on every household-scoped endpoint, with the victim's real ids, and nothing in the victim household changes.
  - A plain member gets 403 on owner/admin actions.
  - A removed member loses access on the session they already have.
  - Insights returns 404 to anyone off the admin list.
  - No missing check was found. Every request in the sweep is valid (real ids, bodies and query parameters, including a checklist step to tick), so the answer comes from the membership check, not from request validation.
- **Sessions.**
  - The session id rotates on login (fixation protection).
  - Logout, password change and account deletion invalidate sessions, including the user's other sessions (credentials-version filter).
  - Cookie: HttpOnly, Secure, SameSite=Lax. Sliding expiry.
  - Unverified accounts are held to the verification routes.
  - All of this is covered by the existing AuthSession, CredentialsVersionSession and AccountSecurity tests.
- **Credentials.**
  - Passwords use argon2. Wrong and unknown credentials get the same 401, and failures are throttled per account and per IP.
  - Reset and verification tokens come from SecureRandom, are stored only as SHA-256 hashes, are single use and expire.
  - The invite token is compared in constant time (`MessageDigest.isEqual`).
  - Google sign-in goes through Spring Security's OIDC client, which checks issuer, audience, expiry and nonce.
- **Injection.**
  - All SQL is parameterised. The two concatenations join constant fragments.
  - No user-controlled ORDER BY. The one LIKE is a constant pattern.
  - Mail headers use constant subjects and the account's own validated address.
  - React escapes output. The one `dangerouslySetInnerHTML` is a constant theme script, which now carries the nonce.
- **Mass assignment.** Requests bind to records with only the editable fields. Ownership, roles and ids come from the path and the session. The cross-household sweep also sends forged bodies (e.g. `transfer-ownership` to the outsider, a role change to ADMIN, a chore assigned to the outsider), and all are refused.
- **CSRF / CORS.**
  - CSRF tokens are session-bound on every state-changing route. Exemptions: the anonymous product beacon and the CSP report collector. Both are anonymous, store nothing about the caller and change no user data.
  - CORS allows only the configured frontend origins, with credentials.

## Versions and advisories (checked 23 Dec 2026)

| Component | Version | Advisories since June 2026 | Affected? | Action |
|---|---|---|---|---|
| Next.js | 16.5.3 | RSC RCE GHSA-xqc2-xf4c-x3h3 / GHSA-673q-mjm6-r5xr (Oct 14, fixed 16.4.1); image optimizer SVG RCE CVE-2026-96889 (fixed 16.4.1); May batch incl. CVE-2026-23870 (fixed 16.2.6) | No | Latest 16.x already |
| React / react-dom (RSC) | 19.3.1 | Oct 14 RSC fix (19.3.1) | No | Latest |
| sharp | 0.35.6 | Needs ≥0.35.5 for the SVG fix | No | — (and `images.unoptimized: true`) |
| Spring Boot | 4.2.1 | Nov 19: CVE-2026-59414 (path normalisation, 4.1.0–4.1.2/4.0.x), CVE-2026-59411 (Cloud Foundry actuator) | No | Latest |
| Spring Security | 7.2.1 | Nov 19: CVE-2026-59273 (ELRequestMatcher, 7.1.0–7.1.2/7.0.x); Dec 17: CVE-2026-59402/59421/59423/59448/59458/59459 (7.2.0, mostly Authorization/Resource Server) | No (fixed in 7.2.1; those modules unused) | Latest |
| Spring Framework | 7.1.1 | Dec 17: CVE-2026-123889/123896/59451 (7.1.0); 123897 (7.0.x); Nov 19: CVE-2026-59418 (WebFlux, unused) | No (fixed in 7.1.1) | Latest |
| Spring Session JDBC | 4.2.0 | CVE-2026-59466 (Secure cookie under WAR deployment) | No (jar deployment, cookie set by Boot) | Latest |
| Tomcat (embedded) | 11.0.30 | — newer than every advisory's fixed version | No | Latest |
| Jackson | 3.1.9 / 2.21.9 | — | No | Latest |
| PostgreSQL JDBC | 42.7.15 | — | No | Latest |
| web-push / Bouncy Castle / jose4j | 5.1.2 / bcprov 1.87 / 0.9.7 | async-http-client (transitive) — see finding 2 | Was shipped, unreachable | Excluded |
| Apache HttpClient (push) | 4.5.14 | — | No | Latest 4.x |
| Angus Mail | 2.0.5 | — | No | Latest |
| Node.js | 22.24.0 (image) | — | No | Pinned by digest |
| pnpm | 12.30.1 | GHSA-jg5c-8mvg-5wph (12.3.4) | Was | Upgraded |
| Caddy | 2.11.9 | (2.9 → latest 2.x) | — | Pinned by digest |

Base images (all pinned by digest, Dependabot `docker` keeps them current):
`maven:3.9.16-eclipse-temurin-21`, `eclipse-temurin:21-jre-jammy` (21.0.13.1+2),
`node:22.24.0-alpine`, `caddy:2.11.9-alpine`. The database image `postgres:17-alpine` is
deliberately unchanged and excluded from Dependabot: see
[postgres-upgrade-runbook.md](postgres-upgrade-runbook.md).

## Headers

| Header | Before: pages | Before: /api | After (production, via Caddy) |
|---|---|---|---|
| Strict-Transport-Security | — | `max-age=31536000 ; includeSubDomains` (Spring) | `max-age=31536000; includeSubDomains` on everything |
| X-Content-Type-Options | — | nosniff | nosniff |
| X-Frame-Options | — | DENY | DENY (and CSP `frame-ancestors 'none'`) |
| Referrer-Policy | — | — | strict-origin-when-cross-origin |
| Permissions-Policy | — | — | camera, microphone, geolocation, payment, usb off |
| Cross-Origin-Opener-Policy | — | — | same-origin-allow-popups (keeps a popup sign-in working) |
| Cross-Origin-Resource-Policy | — | — | same-origin on /api/\* |
| X-XSS-Protection | — | 0 | 0 |
| Cache-Control | `s-maxage=31536000` (static prerender) | no-store (Spring) | pages: `private, no-store` (rendered per request); /api/auth/\*: no-store |
| Content-Security-Policy-Report-Only | — | — | nonce-based policy (below), reports to /api/csp-report |
| Server | Caddy | Caddy | removed |
| X-Powered-By | Next.js | — | removed (`poweredByHeader: false`, and stripped by Caddy) |

`scripts/test_caddyfile_headers.py` asserts these headers (and that both reverse_proxy blocks are
unchanged). CI runs it and `caddy validate` with the production Caddy image ("Deploy scripts +
Caddyfile" job).

### The CSP (Report-Only)

```
default-src 'self'; script-src 'self' 'nonce-…' 'strict-dynamic'; style-src 'self' 'nonce-…';
style-src-attr 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self';
connect-src 'self' [NEXT_PUBLIC_API_BASE_URL origin]; worker-src 'self'; manifest-src 'self';
object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none';
report-uri /api/csp-report; report-to csp
```

`frontend/proxy.ts` makes a fresh nonce per request. Next.js puts it on its own scripts, and the
layout puts it on the inline theme script. Consequence: pages render per request instead of
being served as a static prerender. The app is client-rendered behind sign-in, so this costs a
small server render per page load. Not measured under production load.
`style-src-attr 'unsafe-inline'` is needed for React `style={…}` props.

The collector keeps directive, blocked host (or `inline`/`eval`), document path and counts in
memory (max 200 kinds, reset on restart). Query strings, samples and IPs are never kept. It
accepts 20 reports/min per IP, 8 KiB per request, and always answers 204. The owner sees the
list in **Insights → Security** (`GET /api/insights/csp`, 404 for others).

### Enforcing the CSP

1. Let Report-Only run in production for a week or two and check Insights → Security. Expect
   browser extensions' noise (`chrome-extension` hosts), which is harmless.
2. Fix anything real (a new third-party origin goes in the matching directive).
3. In `frontend/proxy.ts`, change the response header name from
   `Content-Security-Policy-Report-Only` to `Content-Security-Policy` (keep the report
   directives), and set `CSP_ENFORCED=true` in `.env.production` so Insights → Security stops
   saying "report-only". Deploy, and watch the card for a day.
4. Rolling back is the same one-line change and `CSP_ENFORCED=false`.

## Scanner results

| Scanner | Scope | Before | After |
|---|---|---|---|
| OSV-Scanner 2.8.1 | frontend/pnpm-lock.yaml (534 packages) | 19 (pnpm 10.0, cross-spawn 9.2, ip-address, semver, vite) | 0 |
| OSV-Scanner 2.8.1 | backend resolved tree, CycloneDX (131 packages) | 14 (async-http-client: 1 critical, 5 high) | 0 |
| Trivy 0.77.0 | backend image (fixable critical/high) | 0 | 0 |
| Trivy 0.77.0 | frontend image (fixable critical/high) | 39 (1 critical, 38 high: npm, corepack, busybox) | 0 |
| actionlint | .github/workflows | — | 0 errors (shellcheck style notes only: unused loop counters, `ls \| grep`) |
| zizmor 1.33.1 | .github/workflows | 1 high | 0 (one annotated, guarded `workflow_run`) |
| ZAP baseline | frontend :3002 (no Caddy) | — | 0 High; Medium/Low are the headers Caddy adds in production, plus "CSP not enforced" (Report-Only by design) |
| ZAP active, authenticated | 108 API routes with real ids + frontend spider, 20 min | — | 0 High, 0 Medium; no 500s in the backend log during the scan; the new write limits answered 429 to ZAP's floods |

**CSP report-only violations** in the e2e runs (every page and sheet the suite opens, light and dark): **0**.

**Local e2e** (machine heavily loaded by unrelated system processes, load average 24–36 on 8 cores; it also slept once mid-run): runs failed on timeouts and on a stale-DB-connection pool after the sleep. These are not app failures. CI's e2e job is the reference; it passed 13/13 on E5. The browser console showed no errors beyond expected 401s (sign-in checks before signing in, and after sign-out).

**Behind Caddy:** the built frontend image, served through this Caddyfile (local HTTP site address, same header snippet), sent every header above exactly once, the Report-Only CSP passed through, and Server, Via and X-Powered-By were gone. `caddy validate` passes with caddy:2.11.9.

**Tests:** backend 862 passed (incl. the new access-control, rate-limit, body-limit, CSP and push-policy tests); frontend unit 1120 passed; lint 0 errors, typecheck, Prettier clean; deploy helpers + Caddyfile header tests pass.

## Server hardening checklist (Oracle Linux, ARM)

Run as a sudo user. Check each item, don't paste blindly. The deploy scripts expect the compose
project in its current place.

```bash
# Updates: security errata automatically.
sudo dnf install -y dnf-automatic
sudo sed -i 's/^upgrade_type.*/upgrade_type = security/; s/^apply_updates.*/apply_updates = yes/' /etc/dnf/automatic.conf
sudo systemctl enable --now dnf-automatic.timer

# SSH: keys only, no root, few tries.
sudo tee /etc/ssh/sshd_config.d/90-hardening.conf >/dev/null <<'CONF'
PermitRootLogin no
PasswordAuthentication no
KbdInteractiveAuthentication no
PubkeyAuthentication yes
MaxAuthTries 3
LoginGraceTime 30
X11Forwarding no
AllowAgentForwarding no
CONF
sudo sshd -t && sudo systemctl reload sshd

# Firewall: only SSH, HTTP, HTTPS (and HTTP/3). Mirror this in the OCI security list.
sudo systemctl enable --now firewalld
sudo firewall-cmd --permanent --remove-service=cockpit 2>/dev/null || true
sudo firewall-cmd --permanent --add-service=ssh --add-service=http --add-service=https
sudo firewall-cmd --permanent --add-port=443/udp
sudo firewall-cmd --reload && sudo firewall-cmd --list-all

# Brute-force protection for SSH.
sudo dnf install -y oracle-epel-release-el9 && sudo dnf install -y fail2ban
sudo tee /etc/fail2ban/jail.d/sshd.local >/dev/null <<'CONF'
[sshd]
enabled = true
maxretry = 5
bantime = 1h
CONF
sudo systemctl enable --now fail2ban

# SELinux stays enforcing.
getenforce   # expect: Enforcing

# Docker: Postgres and the app containers aren't published on the host (compose uses "expose").
sudo ss -tlnp | grep -vE ':(22|80|443)\b'   # expect nothing but local listeners
# Log rotation for containers.
sudo tee /etc/docker/daemon.json >/dev/null <<'CONF'
{ "log-driver": "json-file", "log-opts": { "max-size": "20m", "max-file": "5" },
  "live-restore": true, "no-new-privileges": true }
CONF
sudo systemctl restart docker   # brief restart of all containers: do it in a quiet hour

# Secrets: .env.production readable by the deploy user only.
sudo chmod 600 /opt/dirtyduty/.env.production

# Time sync and audit.
sudo systemctl enable --now chronyd auditd
```

Also:
- OCI security list / NSG: ingress 22 (ideally your IP only), 80, 443 TCP, 443 UDP. Nothing else.
- Keep the backup job's off-site copy and the monthly restore test (the deploy checks for them).

## Environment variables

One new, optional: `CSP_ENFORCED` (default `false`), set it to `true` only when enforcing the CSP. `INSIGHTS_ADMIN_EMAILS` (existing) decides who sees Insights and its Security
card.

## Deferred

| Item | Why deferred |
|---|---|
| Caddy upstream image findings | `caddy:2.11.9-alpine` (the newest release, Nov 13) has 13 fixable HIGH in Trivy: Go stdlib 1.27.3 and golang.org/x/net 0.60.0 in the Caddy binary, plus busybox and OpenSSL 3.5.9 in Alpine. Still newer than the 2.9 it replaces. Dependabot moves the digest when upstream rebuilds; if that lags, build Caddy with xcaddy on a current Go in our own image. |
| Local e2e reliability on a loaded machine | Timeouts here only; CI is the reference run. |
| Enforce the CSP | Needs production Report-Only data first (see above). |
| Board `seen` deadlock (finding 15) | Not security; a separate concurrency fix. |
| COEP / full cross-origin isolation | Nothing needs SharedArrayBuffer; would risk breaking images/fonts. |
| Rate limits shared across instances | One backend instance today; in-memory windows are enough. Move to the DB/Redis if it scales out. |
| Postgres image digest pin / upgrade | Owner-run maintenance with a backup: runbook. |
| shadcn CLI in `dependencies` | It pulls dev tooling (execa, socks) into the install. Move it to devDependencies in a cleanup PR. The image doesn't ship it (Next standalone output). |
