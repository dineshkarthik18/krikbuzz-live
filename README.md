# Krikbuzz Live

[Open the live match](https://krikbuzz.13-203-144-85.sslip.io/) · [Check service health](https://krikbuzz.13-203-144-85.sslip.io/api/health) · [Deployment and benchmark](DEPLOYMENT.md)

Krikbuzz runs a simulated T20 match with a live ball feed, fan predictions and a leaderboard. One Spring Boot process serves React, the REST API and WebSocket. PostgreSQL stores the match and fan data.

The Mumbai demo runs through January 31, 2027 IST. The December 24 automated commentary rollout delivered 800 sampled WebSocket frames to 50 clients, including 150 replayed frames after reconnect. All arrived once and in order. The warmed-client latency check recorded a conservative maximum of 164 ms. The [deployment report](DEPLOYMENT.md#automated-commentary-rollout) explains the measurement and startup limits.

## Feature status

| Feature | Public status |
| --- | --- |
| Simulator, live score, replay and predictions | Running against persistent PostgreSQL. |
| Automated commentary | Live. The backend formats stored runs, extras and wickets using fixed rules. |
| Fan chat and Ask the match | Free OpenAI moderation is enabled. Supported Ask answers come from stored match data. |
| LLM generation | Disabled with a zero request cap. No Granite or Qwen inference is configured. |

See [AI availability](DEPLOYMENT.md#ai-availability) and [automated commentary limitations](backend/AI.md#automated-commentary).

## Run locally from source

Use Java 21, Node 22.14 or compatible, npm and Docker Desktop. From the repository root, create a private `.env` with unique `POSTGRES_USER` and `POSTGRES_PASSWORD` values, following [.env.example](.env.example). Keep existing credentials for an initialized volume. The local Compose file uses PostgreSQL 17 on loopback port 5432 and database `krikbuzz`.

```powershell
docker compose up -d postgres
.\run-backend.ps1
```

In another PowerShell window run the following.

```powershell
Set-Location frontend
npm ci
npm run dev
```

Open [the Vite site](http://127.0.0.1:5173). The dev proxy targets port 8080 by default. The launcher reads only the two database variables from the root file and binds to loopback. Other settings come from the process environment. Never commit credentials or supply secrets to Vite.

## Production image

The root Dockerfile pins Node, the Java 21 JDK and JRE by digest. It uses the npm lockfile and the Maven Wrapper, copies the Vite output into Spring static resources and runs the resulting JAR as UID/GID 10001. The context allowlist excludes local environment files, development builds, test reports and Git metadata. [Docker build secret guidance](https://docs.docker.com/build/building/secrets/) applies if private dependencies are introduced. There are no credential build arguments. The container selects the prod profile and listens on all interfaces at `PORT` (default 8080).

```powershell
docker build -t krikbuzz:production-check .
```

For a local container smoke test, first stop any existing Spring simulator for this database. Keep PostgreSQL running. In the existing checkout the Compose network is `krickbuzz_default`. Confirm the actual network with `docker network ls`. The following command expects the two database values in the invoking process environment. Use a secret manager or secure local provisioning. The internal hostname is the Compose service name.

```powershell
docker run --rm --name krikbuzz-check --network krickbuzz_default --memory=768m --cpus=2 --read-only --tmpfs /tmp:rw,nosuid,size=96m -p 127.0.0.1:18080:18080 -e PORT=18080 -e DB_URL=jdbc:postgresql://postgres:5432/krikbuzz -e POSTGRES_USER -e POSTGRES_PASSWORD krikbuzz:production-check
```

Open [the container site](http://127.0.0.1:18080) and [health](http://127.0.0.1:18080/api/health). Stop the foreground app with Ctrl+C before restoring another simulator. No volume removal is needed. Do not use `docker compose down -v`.

## External configuration

Supply settings to the running service only. The example environment file is a template. The application does not automatically load it. Container metadata and the host environment can be read by privileged operators.

| Setting | Purpose |
| --- | --- |
| `DB_URL` | JDBC URL for an external PostgreSQL database. Keep usernames and passwords out of the URL. Use `sslmode=verify-full` with a trusted server hostname and mount the provider CA as `sslrootcert` when needed. See [pgJDBC TLS verification](https://jdbc.postgresql.org/documentation/ssl/). |
| `POSTGRES_USER`, `POSTGRES_PASSWORD` | Required runtime secrets. Use a dedicated role with access to the app schema and permission to apply the migrations. |
| `DB_POOL_SIZE` | Maximum Hikari connections, default 10. Stay within the database connection limit. |
| `PORT`, `SPRING_PROFILES_ACTIVE` | HTTP port and production profile `prod`. |
| `DEMO_SIMULATOR_ENABLED` | Defaults to true. Run one active writer per database. |
| `KRICKBUZZ_ADMIN_ENABLED` | Disabled by default. For first bootstrap only, explicitly enable and provide `KRICKBUZZ_ADMIN_EMAIL` and `KRICKBUZZ_ADMIN_PASSWORD` securely. Disable and remove the credentials afterwards. No default account exists. |
| `OPENAI_API_KEY` | Optional server-side moderation credential. Missing credentials cause chat and supported Ask requests to return 503. |
| `KRICKBUZZ_AI_WORKER_ENABLED`, `KRICKBUZZ_AI_BUDGET_APPROVED`, `KRICKBUZZ_AI_MAX_REQUESTS` | Paid generation requires both opt-ins, the key and a positive cumulative request cap. Leave off until approved. See [AI controls](backend/AI.md). |

Flyway validates checksums and applies pending migrations at startup. Production disables clean and baseline-on-migrate. Back up the database before a release. A validation failure requires investigation. Do not edit applied migrations or automatically repair or reset the database.

Use HTTPS and WSS on one origin. Preserve the host and WebSocket upgrade headers. The default configuration ignores forwarded headers, so clients behind one proxy may share [request limits](backend/AUTH.md). The public deployment enables native forwarding behind Caddy, which overwrites client address and protocol headers. Keep the app listener private when trusting the proxy. Health checks the process. Verify match reads separately for database readiness.

## Verification

```powershell
.\run-backend.ps1 -Test
Push-Location frontend
npm ci
npm test
npm run build
Pop-Location
$env:KRICKBUZZ_BENCH_PORT = '18080'
node backend/scripts/check-websocket.mjs
```

The benchmark always uses loopback. Set the port to 8080 for the source server. Backend tests apply pending Flyway migrations and use isolated fixtures. Use a separate test database for future production operations. Do not point the test launcher at production.

On 23 December 2026 IST, 44 backend tests and 18 frontend tests passed. Earlier Chromium checks verified the built app on desktop and mobile, including replay and bounded initial history. See [architecture and measured capacity](ARCHITECTURE.md), [AI usage and limitations](AI_USAGE.md), [authentication](backend/AUTH.md), [predictions](backend/PREDICTIONS.md) and [chat](backend/CHAT.md).
