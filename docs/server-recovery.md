# The server is gone: putting DirtyDuty back

For when the server or its database is lost. It rebuilds the app on a new server from the newest
off-host backup. If only the database is broken and the server still runs, start at
[Only the database is lost](#only-the-database-is-lost).

Everything that happened after the backup was made is lost. Nothing in this guide deletes a volume
or a backup.

## What must be kept somewhere else

Not on the server, and not only in the backup: a password manager, for example. Names only here,
never values.

| What | If it is lost |
| --- | --- |
| The newest database backup, off the server, and whatever opens it (storage login, encryption key) | Everything is lost. |
| `WEB_PUSH_PUBLIC_KEY`, `WEB_PUSH_PRIVATE_KEY` | Every device stops getting pushes until its owner turns them on again. |
| `HOUSEHOLD_INVITE_LINK_SECRET` | Every invite link already shared stops working; members have to share a new one. |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | Google sign-in is off until a new secret is made in the Google console (keep the same client, or people can't be matched to their account). |
| `MAIL_HOST`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_FROM_ADDRESS` | No codes, no password resets and no alerts until there is a new key from the mail provider. |
| `AUTH_RATE_LIMIT_HMAC_SECRET` | Can be a new one (at least 32 characters): open email codes stop working and sign-in limits start again. |
| `POSTGRES_PASSWORD` | Can be a new one on a new server. |
| The other lines of `.env.production` (`FRONTEND_ORIGINS`, `APP_BASE_URL`, `INSIGHTS_ADMIN_EMAILS`, `OPS_ALERT_EMAILS`, `WEB_PUSH_SUBJECT`, the `..._ENABLED` switches, limits) | Nothing secret, but a switch that is missing falls back to its default, and some defaults are off. |
| The logins for the DNS provider, the server provider, GitHub and the registry | No new server, no images, no way to point the name at it. |
| The server's `dirtyduty-backup-verify` and the backup job with their settings (they aren't in this repository) | Deploys stay refused until there is a new one. |

The simplest way: keep a copy of the whole `.env.production` in the password manager, and replace it
each time the file changes.

## On a new server

You need a fresh ARM64 server with Docker Engine, the Compose v2 plugin, Python 3.9 or newer, `curl`
and `git`, and ports 80 and 443 open. Run everything as root.

**1. Choose the release.** Use the release that was live when the backup was made, or a newer one.
Never an older one: the database can't go back. The images and their digests are in the
`Publish ARM64 images` run of that commit on GitHub (and in the last successful
**Deploy production** run).

**2. Put the files in place.** `RELEASE` is the full commit SHA:

```bash
RELEASE=<full commit SHA>
git clone https://github.com/DkFarhan/DirtyDuty.git /root/dirtyduty-release
git -C /root/dirtyduty-release checkout --detach "$RELEASE"
install -d -o root -g root -m 755 /opt/dirtyduty /opt/dirtyduty/caddy
cd /root/dirtyduty-release
install -o root -g root -m 644 docker-compose.production.yml /opt/dirtyduty/
install -o root -g root -m 644 caddy/Caddyfile.production /opt/dirtyduty/caddy/
```

Copy your saved `.env.production` to `/opt/dirtyduty/.env.production`, and set `BACKEND_IMAGE` and
`FRONTEND_IMAGE` to the two digest references of that release. Then:

```bash
chown root:root /opt/dirtyduty/.env.production
chmod 600 /opt/dirtyduty/.env.production
dc() { docker compose -p dirtyduty -f /opt/dirtyduty/docker-compose.production.yml \
  --env-file /opt/dirtyduty/.env.production "$@"; }
dc config --quiet && echo "settings are complete"
```

**3. Sign in to the registry and get the images.** Use a token that can only read packages:

```bash
docker login ghcr.io
dc pull
docker logout ghcr.io
```

**4. Start only the database**, and wait until it is healthy:

```bash
dc up -d --wait postgres
```

**5. Put the backup back.** `BACKUP` is the newest custom-format dump from the off-host copy.
`--single-transaction` means it is restored whole or not at all. A wrong or damaged file changes
nothing:

```bash
BACKUP=/root/dirtyduty.dump
dc exec -T postgres pg_restore --list < "$BACKUP" > /dev/null && echo "the backup can be read"
dc exec -T postgres sh -ec 'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
  --no-owner --no-privileges --exit-on-error --single-transaction' < "$BACKUP" && echo "restored"
dc exec -T postgres sh -ec 'psql -X -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "ANALYZE" -c "
  SELECT (SELECT count(*) FROM users) AS people, (SELECT count(*) FROM households) AS homes,
         (SELECT max(created_at) FROM activity_events) AS last_activity,
         (SELECT max(version::int) FROM flyway_schema_history WHERE success) AS migration"'
```

The restore itself takes a few minutes, and shows nothing while it runs.

**Go on only if it printed `restored` and the numbers look right.** Otherwise stop here: the database is
still empty, and the app would start as a new, empty one. Look at the error, or try the backup before
this one.

Everything after the moment the backup was made is lost. Write that time down; `last_activity` is the
last thing someone did before it.

**6. Start the app, without the website yet**, and check that it is well. Newer migrations run now.
`--pull never` uses the images from step 3; without it Compose asks the registry again, which needs the
sign-in.

```bash
dc up -d --no-build --pull never --wait backend frontend
dc exec -T backend curl -fsS http://localhost:8080/actuator/health
dc logs --no-log-prefix backend | grep -E " (WARN|ERROR) " | tail -20
```

The jobs catch up on their own within a few minutes: turns are planned, finished weeks are closed,
and reminders that are too old are dropped rather than sent.

**7. Point the name at the new server.** Change the DNS records of `dirtyduty.app` and
`www.dirtyduty.app` to the new server, then start Caddy. It asks for new certificates by itself,
which takes up to a few minutes and only works once the names lead to this server:

```bash
dc up -d --no-deps caddy
dc logs --no-log-prefix --since 5m caddy | grep -iE "certificate obtained|error" | tail
curl -sS -o /dev/null -w '%{http_code}\n' https://dirtyduty.app/
curl -sS -o /dev/null -w '%{http_code} %{redirect_url}\n' https://www.dirtyduty.app/
```

Expect `200`, and `308 https://dirtyduty.app/`. If the DNS provider also is the proxy in front of the
site, keep the name proxied, with the same TLS mode as before.

**8. Look at it as a person would.** Sign in, open Home, mark a chore done, open an invite link that
was shared before, and ask for a password reset to see that email works.

**9. Make it safe again, the same day:**

- Set up the backup job and its off-host copy, and make one backup right away.
- Install `dirtyduty-backup-verify`, `dirtyduty-deploy`, the deployment account, its SSH key and
  sudo rule, as in "Required host setup" in the [README](../README.md).
- Update the `production` environment in GitHub: `DEPLOY_HOST` and the new server's `known_hosts`
  entry, and the SSH key if it is a new one.
- Tell the outside uptime monitor if it watches an address instead of the name.

## Only the database is lost

The server runs, but the data is damaged or gone. Stop the app first, so nothing is written, and
restore into a new, empty database beside the old one. The old one is kept until you're sure:

```bash
dc() { docker compose -p dirtyduty -f /opt/dirtyduty/docker-compose.production.yml \
  --env-file /opt/dirtyduty/.env.production "$@"; }
BACKUP=/root/dirtyduty.dump
dc stop backend frontend
dc exec -T postgres sh -ec 'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres \
  -c "ALTER DATABASE \"$POSTGRES_DB\" RENAME TO dirtyduty_damaged" \
  -c "CREATE DATABASE \"$POSTGRES_DB\""'
```

If it says that the database doesn't exist, there is nothing to keep. Make only the new one:

```bash
dc exec -T postgres sh -ec 'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres \
  -c "CREATE DATABASE \"$POSTGRES_DB\""'
```

Then go on with step 5, and only if that went well, start the app with
`dc up -d --no-build --pull never --wait backend frontend`. Caddy can keep running: visitors see that
DirtyDuty can't be reached until the app is back.

If PostgreSQL itself doesn't start, don't delete its volume. Keep a copy of it, and follow the steps
for a new server.

## What people notice afterwards

- Anything they did after the backup is gone. Tell them from when.
- Sign-ins from before the backup still work. Someone who signed in, changed their password or
  signed up after it has to do that again. A device that was signed out after the backup is signed in
  again, and a password changed after it is the old one again: if that was done because an account
  was taken over, the old password works again too. Have its owner set a new password (Forgot password),
  then sign that account out everywhere.
- Accounts and households that were deleted after the backup exist again. Delete them again: people
  asked for that.
- Pushes that were already sent before the server was lost, but after the backup, may come once
  more if their time isn't over yet.
