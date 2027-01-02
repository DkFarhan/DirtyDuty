# DirtyDuty

DirtyDuty is a chore coordination application with a Next.js frontend and a Spring Boot backend.

## Production deployment foundation

Production runs on one Oracle Linux 9 ARM64 VM using Docker Compose. Caddy
terminates HTTPS and routes `https://dirtyduty.app/api/*` to Spring Boot and all
other primary-host requests to Next.js. `https://www.dirtyduty.app/*` redirects
to the primary hostname. PostgreSQL is reachable only on the private Compose
network.

The [docker-compose.production.yml](./docker-compose.production.yml) deploys
PostgreSQL 17, Caddy, and digest-pinned ARM64 frontend/backend images from GHCR
using [Caddyfile.production](./caddy/Caddyfile.production). The root
[docker-compose.yml](./docker-compose.yml) and [Caddyfile](./caddy/Caddyfile)
remain the existing local build/run workflow. The production VM does not build
application images. Production Compose keeps the existing service and volume
keys; run it from the repository root so the default Compose project name and
named volume identity remain unchanged.

### Production configuration and secrets

For a new host, copy `.env.production.example` to `.env.production` and protect
the real file (`chmod 600 .env.production`). On an existing production host,
**do not replace its server-local `.env.production` with the template**. Keep
its database credentials and all existing secrets; reconcile only values that
must change, including the canonical domain and image references. Never read
secrets into CI, commit them, or paste them into logs or support requests.

The deployment file contains:

- `BACKEND_IMAGE` and `FRONTEND_IMAGE`: full GHCR `@sha256:` references copied
  from the successful image-publish artifact. Do not deploy `latest` or mutable
  tags.
- Caddy email, database connection values, session settings, auth/SMTP settings,
  and Web Push keys required by the existing application.
- `DOMAIN=dirtyduty.app`, `APP_BASE_URL=https://dirtyduty.app`,
  `FRONTEND_ORIGINS=https://dirtyduty.app`, and
  `SERVER_FORWARD_HEADERS_STRATEGY=framework`.
- `INSIGHTS_ADMIN_EMAILS`: the verified account emails (comma-separated,
  case-insensitive) that see the owner-only Insights page in Profile. Empty means
  nobody; anyone else gets 404 from `/api/insights/*`. Not a secret, but keep it
  out of logs and support requests like the rest of the file.
- `OPS_ALERT_EMAILS`: who gets the operational alerts below (comma-separated).
  Empty means the `INSIGHTS_ADMIN_EMAILS`; with both empty, alerts are off.

The production Compose file deliberately fails if the database password or
either image reference is missing. For a new database choose a unique generated
password; on an existing database, retain the current password rather than
changing the container environment independently of the PostgreSQL role.

`NEXT_PUBLIC_*` values are public and embedded during the frontend Docker build.
They are not runtime Compose settings and are not secrets. Configure them as
GitHub Actions repository variables before publishing frontend images;
publication fails if `NEXT_PUBLIC_SUPPORT_EMAIL` is missing.
`NEXT_PUBLIC_API_BASE_URL` may remain blank to use the same-origin `/api` route.

The current redesigned application is the only supported UI. No runtime
redesign switches or host-specific UI configuration are required.

Spring Session expires sessions after 30 days without activity by default
(`SESSION_TIMEOUT=30d`). The persistent `SESSION` cookie defaults to one year
(`SESSION_COOKIE_MAX_AGE=365d`) so browser/PWA restarts do not end a login and
the cookie does not impose the same 30-day absolute limit as the sliding server
timeout. The server-side session remains authoritative; adjust the cookie
lifetime only if accepting a different browser-persistence safety limit.

#### Operational alerts

The backend checks itself every five minutes and emails the owner through the
app's mail server when something needs a look:

- **Disk**: the disk that holds the container is 80% full, and again at 90%.
  The email also gives the database size.
- **Security counts**: unusually many wrong passwords, held-back sign-ins,
  requests over a rate limit, refused requests or content security policy
  reports within an hour.
- **Scheduled jobs**: the notification scheduler, the weekly close, an hourly
  job (turn planning, the points check, repeating Board posts), the usage rollup
  or a daily cleanup failed (for one household is enough), or hasn't finished in
  its usual time (15 minutes, 2 hours, 3 hours for the hourly ones, and 26 hours
  for the daily ones).
- **Pushes**: more than half failed within an hour.

There is at most one email per kind of alert every six hours. An alert counts as
sent once one address got it; if none did, checks try again after 30 minutes and
send what is still over its limit then. Counts live in
memory, so a restart resets them and may repeat an email. The emails hold numbers
and job names only. The checks and their emails have their own thread, so a job
that hangs is reported too. A backend that is down can't report itself.

Optional settings, each with its default:

| Variable | Default | Alerts from |
| --- | --- | --- |
| `OPS_ALERT_DISK_PERCENT` | 80 | disk use, in percent, of the first alert |
| `OPS_ALERT_DISK_CRITICAL_PERCENT` | 90 | disk use, in percent, of the second alert |
| `OPS_ALERT_LOGIN_FAILURES` | 200 | wrong passwords an hour |
| `OPS_ALERT_LOGIN_THROTTLES` | 100 | sign-ins held back an hour |
| `OPS_ALERT_RATE_LIMITED` | 500 | requests over a rate limit an hour |
| `OPS_ALERT_ACCESS_DENIED` | 500 | refused requests an hour |
| `OPS_ALERT_CSP_REPORTS` | 1000 | content security policy reports an hour |
| `OPS_ALERT_PUSH_MINIMUM` | 20 | pushes an hour before a failure rate over half alerts |
| `OPS_ALERT_CHECK_DELAY` | 300000 | milliseconds between checks |

## Optional authentication providers

Email/password sign-in remains available independently of the optional Google and
password-reset features. Set these values in the untracked `.env.production` file;
never put credentials in frontend build arguments or `NEXT_PUBLIC_*` variables.

### Google OpenID Connect

Create a Google OAuth web client with the `openid`, `profile`, and `email` scopes.
Register this exact authorized redirect URI:

```text
https://YOUR_DOMAIN/api/auth/oauth2/callback/google
```

Then set `GOOGLE_AUTH_ENABLED=true`, `GOOGLE_CLIENT_ID`, and
`GOOGLE_CLIENT_SECRET`. DirtyDuty validates the provider's OIDC signature and
issuer and only accepts a verified email. A Google email that matches an existing
password account is not linked automatically: the user must enter that account's
password in the sign-in screen to link it. Google access/refresh tokens are not
stored; the application uses the provider only for identity.

### Password reset email

Configure an SMTP provider that supports STARTTLS, set `MAIL_HOST`, `MAIL_PORT`,
`MAIL_USERNAME`, `MAIL_PASSWORD`, and a verified `MAIL_FROM_ADDRESS`, then set:

- `MAIL_STARTTLS_ENABLED=true`
- `MAIL_STARTTLS_REQUIRED=true`
- `MAIL_TLS_VERIFY_SERVER_IDENTITY=true`
- `PASSWORD_RESET_ENABLED=true`
- `APP_BASE_URL=https://YOUR_DOMAIN`
- `AUTH_RATE_LIMIT_HMAC_SECRET` to a private, randomly generated value of at
  least 32 bytes; this key is required for login throttling even while password
  reset is disabled, and must remain stable across deployments
- `HOUSEHOLD_INVITE_LINK_SECRET` to a different private, randomly generated value
  of at least 32 characters; it derives every household's invite link, the backend
  does not start without it, and changing it makes all current links stop working
- optionally `PASSWORD_RESET_TTL` (default 30 minutes; maximum two hours)

Reset requests have the same response whether an account exists or not. Tokens
are random, single-use, stored only as SHA-256 hashes, and placed in the URL
fragment so they are not sent to the server in HTTP requests or referrers.
Email delivery runs only after the reset-token transaction commits, avoiding
SMTP-dependent response delays; delivery failures revoke the token.
Request and confirmation limits are persisted in PostgreSQL; the HMAC key used
for pseudonymous rate-limit identifiers must remain private and stable.

### Mandatory email ownership verification

Production requires `EMAIL_VERIFICATION_ENABLED=true` and
`EMAIL_VERIFICATION_DELIVERY_ENABLED=true`. Email/password registrations receive
a limited authenticated session, but business APIs and household loading remain
blocked until the address is verified. Configure `MAIL_HOST`, `MAIL_PORT`,
`MAIL_USERNAME`, `MAIL_PASSWORD`, and `MAIL_FROM_ADDRESS` with verified SMTP
credentials and keep mandatory STARTTLS and server-identity validation enabled.
Production refuses to start if email verification is disabled, preventing new
password registrations from being accepted without email ownership proof.
Outside production, disabling verification leaves new accounts explicitly
unverified; the feature flag disables verification gating without fabricating
email ownership.
`AUTH_RATE_LIMIT_HMAC_SECRET` must be a private, stable value of at least 32
bytes; the production application fails to start when verification is enabled
without its secret or delivery configuration.

Verification codes are six digits, expire after ten minutes, and allow at most
five guesses per code. Resending is limited to once per minute, with additional
persistent per-email and per-IP hourly/daily limits. Email addresses, codes, and
raw IP addresses are not stored in the verification rate-event table; it stores
HMAC-derived identifiers. A successful Google sign-in with a verified Google
email remains verified. A Google email matching a password account is still
not linked automatically; only a successful password-authenticated linking
flow may verify that account.
Registration is limited to 5 attempts per email per hour and 10 per day, plus
60 per source IP per hour and 200 per day. Initial email delivery capacity is
reserved before password hashing and account creation; repeated rejected
requests do not add verification rate-event rows.

An abandoned password registration can be recovered using mailbox proof only
for a recent account that has no household or other business data. Recovery
lets the owner set a new password and display name. Existing/legacy
unverified accounts can sign in and request a verification code, but mailbox
recovery will not transfer or reclaim an account that may own household data;
those cases require a controlled support process. Correcting a mistyped
registration email additionally requires the current password and is limited
to a recent, data-free pending registration. It invalidates existing sessions.
Password-reset email is also withheld from accounts that remain unverified
while email verification is enabled. Legacy unverified accounts with household
or other business data therefore require support-led ownership verification;
mailbox-only recovery or password reset must not transfer access to those
accounts.
The V14 migration adds verification-state and pseudonymous rate-event tables;
it does not rewrite or delete existing user or household data.

Password sign-in failures are also recorded as HMAC-pseudonymized account and
source-IP counters. Five failures in 15 minutes begin a 30-second cooldown;
continued failures increase this to 2, 5, and 15 minutes. After 100 consecutive
account failures, password sign-in is paused for 24 hours; successful sign-in,
password change, or reset clears the account counter. Password recovery remains
available during a login cooldown. IP-level cooldowns start at 60 failures in
15 minutes to reduce impact on shared networks. Production Caddy overwrites
`X-Forwarded-For` with the visitor's address: the connecting address, or
`CF-Connecting-IP` when the connection comes from one of Cloudflare's ranges
listed in `caddy/Caddyfile.production`. If Cloudflare changes its ranges
(<https://www.cloudflare.com/ips/>), update that list, or visitors arriving
through a new range share one address and its limits. The backend is only
exposed on the private Compose network; do not publish the backend port or put
any other proxy in front of Caddy.

### Manual verification after enabling

1. Use a new Google account to sign up, confirm the verified email account is
   created without a local password, and sign out/in again.
2. Try Google with an existing password account's email, confirm no account is
   silently linked, then link only after signing in with that account's password.
3. Verify a wrong password, a different Google email, or an expired pending link
   does not link accounts.
4. Request a reset for both a registered and unregistered email and confirm the
   same browser response; verify a valid link works once, then test expiry/reuse.
5. Confirm password reset invalidates existing sessions and then verify signing
   in with the new password.

## Local validation

Before pushing to `main`, run the following locally:

### Frontend environment

For local development, create or update `frontend/.env.local` and set your support contact:

```bash
NEXT_PUBLIC_SUPPORT_EMAIL=your-public-support-email@example.com
```

`frontend/.env.local` is ignored by Git. The committed `frontend/.env.local.example` leaves this value blank; without it, support messages can still be copied but email links are unavailable.

### Frontend

```bash
cd frontend
pnpm install --frozen-lockfile
pnpm format:check
pnpm lint
pnpm typecheck
pnpm test -- --run
pnpm build
```

While `pnpm dev` is running, the isolated Home redesign can be previewed at
`/design-preview`. Its Dark and Light controls use deterministic sample data and
do not change the production Home or the saved application theme. The route
returns 404 outside development.

The matching My Chores preview is available at `/design-preview/my-chores` with
independent Dark/Light, Upcoming/Completed, and state controls.

### Backend

```bash
cd backend
./mvnw spotless:check
./scripts/test-local.sh   # clean verify against a throwaway database
```

Use the Docker Compose setup in `backend/docker-compose.yml` for the local PostgreSQL 17 database. Tests refuse to run against the development database; see `backend/README.md`.
Run `python3 -m unittest scripts.test_deployment_helpers` to check the
deployment helper's input validation, image manifest, environment preservation,
backup evidence rules, release config-file checks and installation, rollback,
and image cleanup.

## CI and image publication

The existing `CI` workflow remains the validation gate. The separate
`Publish ARM64 images` workflow runs only after a successful CI push to `main`,
checks out that exact commit, builds `linux/arm64` images, and publishes them to
GHCR with the Actions-provided `GITHUB_TOKEN`. It has package-write permission
only for that job, adds source/revision labels and BuildKit SBOM/provenance, and
produces a 90-day artifact containing immutable image digest references.
The deployment verifies the artifact's publisher workflow/run, selected source
SHA, fixed GHCR repositories, digest syntax, and the pulled images' ARM64 and
OCI revision/source labels. It does not independently cryptographically verify
a signed provenance attestation; the publisher workflow and protected `main`
history remain part of the trusted computing base.

The production Compose file consumes only those digest references. The
manually triggered [production deployment workflow](./.github/workflows/deploy-production.yml)
resolves references from the successful publisher run; digests and image URLs
are not workflow inputs. The server receives the job-scoped token with
`packages: read` only to pull those two private images. It writes Docker
credentials to a private temporary directory under `/run` and removes that
directory after deployment; no persistent GHCR credential is required.

### Manual production deployment workflow

Run **Deploy production** with a full commit SHA from the approved `main`
history. The workflow checks that the commit is an ancestor of current `main`,
has a successful push-triggered `CI` run, and has a successful `Publish ARM64
images` run with an unexpired matching artifact. It accepts only the exact
first-party backend/frontend digest references in that artifact. It checks out
no release-controlled scripts and never builds or guesses an image reference.
It reads `docker-compose.production.yml` and `caddy/Caddyfile.production` from
that same validated release commit (never from a branch) and sends them, base64
encoded, inside the deploy request.

The job runs only when dispatched from `main`, targets the `production`
environment, and uses a non-canceling concurrency group. Configure the
environment's deployment branch rule to allow `main` only. Configure required
reviewers and disable self-review where available. GitHub environment settings
are not created by repository code; without them, the workflow's own `main`
branch condition still applies, but there is no environment approval gate.
Do not manually cancel a deployment after it has started.

#### Exact GitHub `production` environment configuration

Add these **environment-level variables** to GitHub's `production` environment:

- `DEPLOY_HOST`: Oracle server DNS name or IPv4 address (SSH port 22).
- `DEPLOY_USER`: dedicated deployment-only Linux account name.
- `DEPLOY_SSH_KNOWN_HOSTS`: the server's out-of-band verified SSH host-key
  entry with a literal, exact `DEPLOY_HOST` field (no wildcard/negated
  patterns); do not obtain/trust it with `ssh-keyscan` in a workflow run.

Add this **environment-level secret**:

- `DEPLOY_SSH_PRIVATE_KEY`: private key for the dedicated deployment identity,
  not a personal Oracle login key.

`GITHUB_TOKEN` is supplied by Actions and is not a manually created secret.
The release-resolution job has only `actions: read` and `contents: read`; the
separate deployment job has only `packages: read`. Only the latter job's
temporary token is sent to Oracle for GHCR pulls. In **each** private GHCR
backend and frontend package's package settings, grant the
`DkFarhan/DirtyDuty` repository Actions access with read/pull permission. A
repository token permission alone does not grant access to a package that has
not granted this repository access. That package setting must be verified
manually; a failed remote pull stops deployment.

The existing `NEXT_PUBLIC_*` build variables remain repository-level variables
for image publication; they are public build-time values, not production
deployment credentials.

#### Production deployment

Each deploy installs the release's own config files: the workflow sends
`docker-compose.production.yml` and `caddy/Caddyfile.production` from the
release commit, and the root entry point updates the digest references in the
server's `.env.production`. A Compose or Caddy change merged to `main` reaches
production with the next deploy; nobody edits the server copies by hand.

`/opt/dirtyduty/.env.production` stays server-only: it is never sent, never
logged, and the deploy changes only its two image lines. A release that needs a
new setting (a new variable in the Compose file) still needs that line added to
`.env.production` by hand **before** the deploy, keeping the file `root:root`
and mode `0600`. Check it resolves without printing secrets, for example for
`HOUSEHOLD_INVITE_LINK_SECRET`:
`sudo docker compose -p dirtyduty -f /opt/dirtyduty/docker-compose.production.yml --env-file /opt/dirtyduty/.env.production config --format json | python3 -c 'import json,sys; v=json.load(sys.stdin)["services"]["backend"]["environment"].get("HOUSEHOLD_INVITE_LINK_SECRET") or ""; print("ok" if len(v) >= 32 else "missing or too short")'`
(run it against the release's Compose file if the installed one predates the
variable).

What the root entry point does with the release's config files:

- **Checks before changing anything.** Each file must be non-empty UTF-8 of at
  most 64 KiB. The Compose file is resolved with `docker compose config`, using
  the candidate environment, from a temporary file next to the installed one.
  It must still define the four reviewed services with the release's
  digest-pinned ARM64 images, a single backend, and the live PostgreSQL and
  Caddy volumes. It must not change PostgreSQL's image or storage (that stays an
  operator step), and no service may use privileged mode, added capabilities,
  devices, host namespaces, any host mount other than the read-only
  Caddyfile, or a volume with a non-local driver or driver options. A changed Caddyfile is checked with `caddy validate` in the running
  Caddy. Any failure stops the deploy with the server files untouched.
- **Installs atomically.** Each changed file is written to a temporary file in
  its own directory (root-owned, `0644`, fsynced) and moved into place with
  `os.replace`. The version it replaces is kept beside it as
  `docker-compose.production.yml.previous` / `Caddyfile.production.previous`.
- **Recreates Caddy only when needed.** The Caddyfile is a single-file bind
  mount, so a replaced file is only seen by a new container: Caddy is recreated
  when the Caddyfile or its service settings changed, and otherwise left
  running (the deploy still checks it was not recreated).
- **Rolls back together, unless the database moved.** If the deploy fails after
  installing (health checks, the image check, or the public HTTPS routes), the
  previous image lines, Compose file and Caddyfile are restored together. Then
  the apps and Caddy are restarted on them, each separately, so one failing
  doesn't leave the other on the rejected release. Migrations are forward-only, so
  if the newest applied Flyway migration changed during the deploy (or can't be
  read), nothing is rolled back and the release is left running for a forward
  fix. The result is recorded as `rollback` in the deployment history.
- **Records what was deployed.** Each history record in
  `/var/lib/dirtyduty-deploy/releases.jsonl` includes the sha256 of the Compose
  file and Caddyfile deployed and of those they replaced, plus whether each
  changed. The workflow summary shows the release's hashes.
- **Cleans up old images.** After a healthy, recorded deploy it removes
  first-party backend/frontend images except the current and the previous
  release (kept for rollback), then other dangling images one by one (never
  `docker image prune`, which would take the untagged, digest-pulled previous
  release too) and the build cache, and logs disk free before and after. It
  never removes volumes and never runs `docker system prune`. A cleanup failure
  is only a warning.

Perform the rollout in this order:

**a. Verify recovery readiness and record the current release.** Confirm the
existing root-owned `/usr/local/sbin/dirtyduty-backup-verify` is a regular,
executable file that is not group- or world-writable. Run the existing
deployment verifier contract:

```bash
sudo -n /usr/local/sbin/dirtyduty-backup-verify \
  --json --max-age-hours 24 --require-offsite-restore-verification
```

Proceed only on exit status zero with valid JSON containing non-empty
`backup_id`, `offsite_copy_id`, and `restore_test_id`, plus timezone-aware
`backup_created_at` and `offsite_restore_verified_at` timestamps no more than
24 hours old, with off-host restore verification at or after backup creation.
Keep this evidence in the protected operator release record; do not paste it
into CI logs or support requests. The deployment workflow repeats this
verification and stops if evidence is missing, untrusted, stale, or invalid.
The repository does not establish that the real host integration currently
exists or produces valid off-host restore evidence; that remains an operator
prerequisite, not an assumed success.

Record the currently running immutable image references before deployment:

```bash
for service in backend frontend; do
  id=$(sudo docker compose -p dirtyduty -f /opt/dirtyduty/docker-compose.production.yml \
    --env-file /opt/dirtyduty/.env.production ps -q "$service")
  test -n "$id" || exit 1
  printf '%s ' "$service"
  sudo docker inspect --format '{{.Config.Image}}' "$id"
done
```

Keep the recorded backend and frontend digests in the protected release record
for comparison and operator-authorized recovery.

**b. Deploy the reviewed release.** Dispatch the existing protected
**Deploy production** workflow from approved `main` for the reviewed release
SHA. It selects the CI-validated, digest-pinned images, updates only the two
image lines in `.env.production`, and installs the release's Compose file and
Caddyfile as described above.

**c. Verify the release.** Wait for the protected workflow's health
checks. Verify backend `/actuator/health`, frontend and public HTTPS routes,
backend logs, sign-in, and core household/chore behavior. Using an
authenticated browser, verify the current Home, My Chores, Household, Profile,
settings, and management flows in both themes. Confirm browser zoom remains
available. Check frontend health and logs, and confirm PostgreSQL was not
recreated, nor Caddy unless its configuration changed. For the backend:

- First release with household invite links (new backend image and the prepared
  environment): the backend is expected to be recreated. Confirm it runs the
  reviewed backend image digest, that its health check passes (it only starts
  with a valid `HOUSEHOLD_INVITE_LINK_SECRET`), and that a member can open the
  invite sheet and get a link.
- Frontend-only rollout (backend image and configuration unchanged): confirm the
  backend container was not recreated.

**d. Recover if needed.** If the frontend release requires recovery, use the
previously recorded immutable frontend digest and the established
operator-authorized recovery procedure. Do not change the protected Compose
configuration, database, backend image, or secrets as part of a UI recovery.
Verify the recovered frontend and confirm backend, PostgreSQL, and Caddy remain
unchanged.

#### Required Oracle host setup

Before using the workflow, manually establish and verify the following on the
existing Oracle VM. This repository does not connect to or configure the host:

- Keep the production Compose tree at `/opt/dirtyduty`, owned by `root:root`
  and not writable by the deployment account. `docker-compose.production.yml`
  and `caddy/Caddyfile.production` must exist there as regular root-owned files
  not writable by group or others (the deploy replaces them with the release's
  versions). The production Compose file must resolve project name
  `dirtyduty` and exactly the four services `backend`, `frontend`, `postgres`,
  and `caddy`.
- Provide Python 3.9 or newer, Docker Engine with the Compose v2 plugin, and
  host `curl`; the root entry point uses these fixed system tools.
- Keep `/opt/dirtyduty/.env.production` root-owned with mode `0600`. Preserve
  its existing database credentials, Google OAuth, Resend SMTP, session
  settings, Web Push keys, and all other local configuration. Define exactly
  one valid digest-pinned `BACKEND_IMAGE` and `FRONTEND_IMAGE`; the workflow
  changes only those two lines.
- Verify the live `dirtyduty` Compose project and its PostgreSQL data, Caddy
  `/data`, and Caddy `/config` named volumes match the production Compose
  configuration. The root entry point checks this before pulling. It refuses
  to continue on any mismatch, and checks the PostgreSQL and Caddy container
  identities again after the app update.
- Install `scripts/production-deploy.py` as the root-owned executable
  `/usr/local/sbin/dirtyduty-deploy`, and reinstall it whenever that script
  changes, before the next deploy (the workflow and the entry point must agree
  on the request format). The deployment account must not belong
  to the `docker` group, have Docker socket access, write to deployment files,
  or have general sudo rights. Docker daemon control is root-equivalent; the
  root-owned entry point is deliberately limited to fixed paths and only
  `backend`/`frontend` pulls and updates.
- Restrict the dedicated SSH public key in the deployment account's
  `authorized_keys` to the forced command and no interactive/forwarded access.
  For example, the options should include
  `command="sudo -n /usr/local/sbin/dirtyduty-deploy",no-port-forwarding,no-agent-forwarding,no-X11-forwarding,no-pty,no-user-rc`.
  Add a `sudoers` rule granting only that exact executable with **no
  arguments**. Keep its wrapper, sudoers file, public key, and executable
  root-owned and non-writable by the deployment account. Confirm the root
  script runs as UID 0 and can use the Docker daemon. Never reuse a personal
  SSH key or give the deployment account a shell-capable Docker privilege.
- Obtain and verify the SSH server host key out of band, then put its exact
  `known_hosts` entry in the environment variable. The workflow enforces
  `StrictHostKeyChecking=yes`, disables global/updated host keys, and requires
  the entry to match `DEPLOY_HOST`.
- Install the independently managed root-owned executable
  `/usr/local/sbin/dirtyduty-backup-verify`. If absent, untrusted, stale, or
  unsuccessful, the deployment fails closed. It must perform an actual check
  of the newest PostgreSQL 17 custom-format backup and its off-host recovery
  copy—not read a checkbox or accept a local file as off-host evidence. In
  particular, it must retrieve/verify the off-host object, verify its
  integrity, restore it into an isolated disposable PostgreSQL 17 instance
  (never the production database), validate the restored result, and emit
  JSON only after that test succeeds. The command contract is:

  ```bash
  /usr/local/sbin/dirtyduty-backup-verify \
    --json --max-age-hours 24 --require-offsite-restore-verification
  ```

  Its JSON must include non-empty `backup_id`, `backup_created_at`,
  `offsite_copy_id`, `offsite_restore_verified_at`, and `restore_test_id`. The
  backup and successful restore test must both be no more than 24 hours old,
  the restore test must refer to a copy created from that backup, and failures
  must return non-zero. The command and its backup-system credentials/config
  must be root-owned and not group/world-writable. No such off-host backup
  integration is present in this repository today, so the workflow is not
  deployable until this real verifier and its underlying backup/restore
  process have been provisioned and tested.
- Allow the root entry point to use `/run` for its short-lived private Docker
  credential configuration and deployment lock, and
  `/var/lib/dirtyduty-deploy` for its root-only deployment ledger. The ledger
  records the requested commit and digests, timestamps, success or failure,
  backup evidence IDs, and previous successful application references.

#### Deployment and safety behavior

- The restricted SSH process accepts one validated JSON request over stdin.
  SHA and digest formats, the two exact GHCR repositories, and registry
  username/token shape are checked again on the server. The token is passed
  to `docker login --password-stdin`; it is never placed in a command-line
  argument, printed, or persisted outside a mode-`0700` temporary Docker
  configuration under `/run`, which is removed after the deployment.
- Before pulling, the root entry point requires the verified backup, validates
  the existing Compose project and named volume identities, and checks one
  running backend instance. It pulls only the selected backend and frontend
  digest references, checks each local image is `linux/arm64`, then runs
  Compose for `backend frontend` with `--no-build --no-deps`, and for Caddy only
  when its configuration changed. It never runs `down`, prunes/deletes volumes,
  or invokes PostgreSQL as a Compose target. It fails if PostgreSQL, or a Caddy
  whose configuration didn't change, was recreated.
- The backend and frontend images have Docker health checks. The server waits
  with bounded timeouts for backend and frontend Docker health,
  Spring Boot `/actuator/health` to report `UP`, `https://dirtyduty.app/` to
  return success, and `https://www.dirtyduty.app/` to return the expected
  `308` redirect. The backend remains one instance because its scheduled
  notification jobs run in-process.
- Failed health checks are recorded and fail the workflow. The previous
  release is put back automatically, unless the release's migrations changed
  the database (see "Rolls back together" above); a Flyway migration is never
  undone. The deployment ledger records the previous successful release and
  digest references for an operator-authorized rollback. Since publisher
  artifacts expire after 90
  days, a rollback through this workflow requires the previous release's
  successful publication artifact to remain available. If it has expired,
  stop rather than rebuild or guess the old digest.
- A committed Caddy change reaches production with the next deploy: it is
  checked with `caddy validate`, installed, and Caddy is recreated. Without a
  change Caddy keeps running.

For an application rollback, an authorized operator manually dispatches this
same workflow with the previous successful release commit recorded in the
server ledger. The workflow revalidates its main ancestry, CI, and publisher
artifact and deploys only those historical digests. Review database migration
compatibility first: rollback changes application images only, never attempts
Flyway rollback, and never recreates or deletes PostgreSQL data. If validation
or publication evidence is unavailable, do not bypass the checks with mutable
tags or arbitrary image URLs.

The manual host migration/recovery instructions below are for
operator-approved one-time setup or incident recovery only, not routine
releases. Ordinary releases must use the protected workflow.

#### Manual host migration/recovery runbook (not routine releases)

Use only for the one-time Compose transition or operator-approved recovery.
The deployment workflow above does not execute these commands.

##### First-time migration to the production Compose configuration

The first rollout switches the existing Caddy container's bind mount from the
server's current `caddy/Caddyfile` to the tracked
`caddy/Caddyfile.production`. Subsequent releases use that production mount
already; do not repeat the migration or recreate Caddy unless its configuration
has changed.

**1. Review the release.** Approve the release commit and image-manifest
artifact; confirm both image references target `linux/arm64`. Compare the
tracked `docker-compose.production.yml` and `caddy/Caddyfile.production` with
the server's current files first, preserving intentional server-local changes.

**2. Verify the existing project and storage before switching.** Identify the
exact running PostgreSQL and Caddy containers. Record their Compose project
labels, PostgreSQL data volume, Caddy `/data` and `/config` volumes, and current
Caddyfile bind source. These commands report container metadata only; they do
not print environment variables:

```bash
docker ps --filter label=com.docker.compose.service=postgres \
  --format '{{.ID}} {{.Names}} {{.Label "com.docker.compose.project"}}'
docker ps --filter label=com.docker.compose.service=caddy \
  --format '{{.ID}} {{.Names}} {{.Label "com.docker.compose.project"}}'
docker inspect --format \
  '{{.Name}} project={{index .Config.Labels "com.docker.compose.project"}} mounts={{range .Mounts}}{{if .Name}}{{.Name}}:{{.Destination}} {{end}}{{end}}' \
  <postgres-container-id>
docker inspect --format \
  '{{.Name}} project={{index .Config.Labels "com.docker.compose.project"}} mounts={{range .Mounts}}{{if .Name}}{{.Name}}:{{.Destination}}{{else}}{{.Source}}:{{.Destination}}{{end}} {{end}}' \
  <caddy-container-id>
```

Enter the project label common to the PostgreSQL and Caddy containers when
prompted. The following prints only the resolved Compose project, volume names,
and Caddyfile mount source—not the interpolated environment values:

```bash
read -r -p "Enter the shared Compose project label shown above: " PROJECT
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production config --format json |
  python3 -c 'import json,sys; c=json.load(sys.stdin); print("project="+c["name"]); print("volumes="+", ".join(v["name"] for v in c["volumes"].values())); print("caddyfile="+next(v["source"] for v in c["services"]["caddy"]["volumes"] if v["target"]=="/etc/caddy/Caddyfile"))'
```

Use this exact `PROJECT` value explicitly for the production Compose commands
below. Compare each resolved Compose volume source and Caddyfile bind source
with the actual container mounts. Do not assume the generated volume name from
the key in the Compose file. **Stop if the project, containers, bind path, or
any volume identity is missing or different.** Do not infer volume identity
from a directory name.

**3. Back up PostgreSQL.** Use a protected location outside the repository,
verify the archive, and keep an off-host copy according to the operator's
backup policy. Choose a new private backup path:

```bash
umask 077
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production exec -T postgres \
  sh -ec 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom' \
  > /secure/backups/dirtyduty-pre-release.dump
pg_restore --list /secure/backups/dirtyduty-pre-release.dump
```

Do not store the backup in the repository or an application Docker volume. To put
a backup back, follow [docs/server-recovery.md](docs/server-recovery.md).

**4. Update and validate the deployment files.** Update the deployment working
tree from the reviewed commit without blindly replacing server-local files.
Keep the existing `.env.production` and all credentials. Change only the app
image digests and separately reviewed hostname settings. Validate Compose
without displaying interpolated values:

```bash
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production config --quiet
```

Recheck the resolved project and volume names against step 2 before proceeding.

**5. Pull and update backend and frontend only.** `--no-deps` prevents Compose
from recreating PostgreSQL as part of the migration:

```bash
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production pull backend frontend
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production up -d --no-build --no-deps backend frontend
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production ps
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production exec -T backend \
  curl -fsS http://localhost:8080/actuator/health
```

Proceed only when both application services are healthy and backend logs show
no migration errors. Flyway migrations run on backend startup; never attempt an
automatic schema rollback.

**6. Validate and switch Caddy.** Before replacing the existing Caddy container,
validate the production file in a one-off container without mounting or sharing
the live Caddy certificate volumes:

```bash
docker run --rm -e CADDY_EMAIL=ops@example.com \
  -v "$PWD/caddy/Caddyfile.production:/etc/caddy/Caddyfile:ro" \
  caddy:2.11.9-alpine caddy validate \
  --config /etc/caddy/Caddyfile --adapter caddyfile
```

The production Compose service mounts `./caddy/Caddyfile.production` at
`/etc/caddy/Caddyfile`. The existing container still has its old bind source,
so explicitly recreate only Caddy. `--no-deps` avoids recreating PostgreSQL or
any other dependency:

```bash
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production up -d --no-deps --force-recreate caddy
```

Verify the running container's mount source is the absolute path to
`caddy/Caddyfile.production`, validate that mounted file, and inspect service
status:

```bash
CADDY_ID=$(docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production ps -q caddy)
docker inspect --format \
  '{{range .Mounts}}{{if eq .Destination "/etc/caddy/Caddyfile"}}{{.Source}}{{end}}{{end}}' \
  "$CADDY_ID"
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production exec -T caddy \
  caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
docker compose -p "$PROJECT" -f docker-compose.production.yml \
  --env-file .env.production ps
```

Do not run `docker compose down -v`, prune volumes, or remove/recreate
PostgreSQL. Check HTTPS and the canonical redirect:

```bash
curl --fail --silent --show-error --output /dev/null \
  --write-out '%{http_code}\n' https://dirtyduty.app/
curl --silent --show-error --output /dev/null \
  --write-out '%{http_code} %{redirect_url}\n' https://www.dirtyduty.app/
```

Expect a successful primary-site response and a `308` redirect to
`https://dirtyduty.app/`. Review backend logs for migration errors and
notification scheduler startup.

##### Emergency manual application recovery

Use these manual application commands only for an operator-approved emergency
when the protected workflow is unavailable. Confirm the backup, project, and
volume identity preconditions above, then update only backend and frontend with
`pull` and `up -d --no-build --no-deps backend frontend`. Do not recreate
Caddy unless its configuration changed and was separately validated.
PostgreSQL remains in place.

##### Host recovery checks

If the project or volume identity checks do not match, stop before pulling or
starting services and have the operator reconcile the deployment directory,
project name, and actual volume mappings. If Caddy validation or HTTPS checks
fail after the first-time switch, restore the last-known-good Caddyfile from
the protected server copy, temporarily point the production Compose Caddy bind
mount back to that file, and recreate only Caddy using
`up -d --no-deps --force-recreate caddy`. Verify the restored mount and HTTPS
routes before continuing. If an application health check fails, restore the
previous application image digests and update only backend/frontend with
`up -d --no-build --no-deps backend frontend`. Never remove volumes or
automatically roll back database schema; retain Flyway changes and escalate
database recovery to an operator using the verified backup.

### Rollback and migrations

V12 adds a nullable timestamp column to `push_subscriptions`; it does not rewrite
existing subscription data. V19 adds per-subscription delivery results and marks
pre-existing notifications ineligible for target snapshots, preventing old
reminders from being delivered to later subscriptions. The schema is additive,
but a rollback to a backend without per-target tracking can resend a partially
accepted notification to devices that already accepted it. Do not roll back
that backend while partial push retries are outstanding. Always take and verify
a database backup before applying any migration.

V50 to V59 only add to the schema, so an older backend starts on the newer
database; Flyway logs one warning. It then ignores what it doesn't know, and
nothing says so. Going back by hand isn't refused by the deploy, so check this
first:

| Going back to before | What happens |
| --- | --- |
| V59 (sent requests) | A save that is sent again after a lost answer can be saved twice. |
| V57 (age check) | An account that the age check closed can be used again. |
| V56 (activity) | Nothing is written to the activity history; the gap stays. |
| V53 (repeating posts) | Repeating Board posts stop repeating until the newer release is back. |
| V50 (chore version) | Two people editing one chore at the same time can overwrite each other. |
| a change of the terms or privacy version | Everyone is asked to accept the older version, and again after the next update. |

If a release with a new migration fails, nothing is rolled back. When its backend
or frontend keeps restarting, the next deploy is refused with "Running ...
container is not active". Put a working image in place by hand first: set
`BACKEND_IMAGE` or `FRONTEND_IMAGE` in `/opt/dirtyduty/.env.production` to the
digest of the last good release (in the deployment history), and run

```bash
docker compose -p dirtyduty -f /opt/dirtyduty/docker-compose.production.yml \
  --env-file /opt/dirtyduty/.env.production up -d --no-build --no-deps --pull never --wait frontend
```

(`backend` for the backend). If it says that the image isn't there, sign in with
`docker login ghcr.io`, run it again without `--pull never`, and sign out. Then
deploy the fixed release as usual.

### Deployment behavior and constraints

- PostgreSQL data and Caddy certificate/configuration state are persisted in
  named volumes. Never use `docker compose down -v` or volume-pruning commands.
- Flyway migration occurs on backend startup. Deploy exactly one backend
  instance: scheduled notifications run in-process, so horizontal backend
  scaling could duplicate scheduled work unless a distributed scheduler lock
  is introduced separately.
- Spring Boot trusts forwarded TLS headers using
  `server.forward-headers.strategy=framework`. Production Caddy sets
  `X-Forwarded-For`, `X-Forwarded-Proto` and `X-Forwarded-Host` itself and
  removes `Forwarded`, so the backend never sees a visitor's own values. The
  visitor's address comes from `CF-Connecting-IP` only for Cloudflare's ranges
  in `caddy/Caddyfile.production`, which must be updated there if Cloudflare
  changes them; `/actuator/*` is not exposed publicly.
- The frontend same-origin API default reaches `/api/*` through Caddy. The
  frontend and backend have container health checks; PostgreSQL readiness gates
  backend startup and application health gates Caddy startup.
- A single Compose backend replacement can cause a short API interruption.
  Monitor the first workflow deployment and schedule it for an appropriate
  traffic window.
- The production certificate, DNS, Oracle host, firewall, server-local
  configuration, and actual backup restoration must be verified by an operator;
  none are tested or changed by repository CI.

### Web Push real-device acceptance

Before calling Android Web Push ready, test with a real Android device and the
same authenticated account used by the app:

1. In Android Chrome, open DirtyDuty in a normal tab, sign in, enable the
   account push preference, and use **Enable or restore this device**. Confirm
   the UI reports permission granted, worker ready, subscription present, and
   server sync confirmed.
2. Repeat in the installed PWA. For a fresh install, verify the permission
   prompt and that the browser subscription is created only after the explicit
   action. Dismiss the prompt once, allow notifications through Chrome Site
   Controls, return to DirtyDuty, and verify the pending explicit setup
   completes without another prompt.
3. Use **Send test notification to this device**. “Push service accepted” only
   confirms provider acceptance; verify the notification actually appears on
   the device, including with the tab in the background and the app closed.
   Tap it and verify it opens the in-app notifications view.
4. Check Android’s app notification settings and Chrome’s site notification
   settings if delivery is accepted but nothing appears.
5. Confirm an existing iPhone subscription still receives a normal test or
   application notification after Android setup. A test to one browser does
   not prove delivery to another device.

Automated tests stub the external push service. They do not replace these
physical-device checks or establish the reported Android device’s root cause.

## Branch protection

Configure GitHub branch protection or a ruleset for `main` to require pull
requests, at least one trusted review, successful `CI`, and no force pushes or
unreviewed bypasses. The workflows define validation checks, but branch
protection is a GitHub-side setting and is not configured by this repository.
Verify those settings before treating the `main` history as approved.
