# Architecture and capacity

See the [Mumbai deployment report](DEPLOYMENT.md) for the public URL, runtime configuration, AI limitations and 50-client WSS results. The capacity measurements below describe the local environment.

## One origin, one application instance

The image builds React and TypeScript with Vite. Maven puts the compiled assets under `BOOT-INF/classes/static/` in the Spring Boot JAR. Browser requests use the same host for the application, `/api` and `/ws`. No Vite server, Node runtime or database is needed inside the final application image. PostgreSQL runs separately.

Spring serves the root and static files. The HTML navigation fallback forwards extensionless first-segment routes to the SPA and excludes the API, socket and asset namespaces. The UI currently selects the demo match. Deep links load the same match centre. Spring Security keeps an explicit method and path allowlist. Stateless Bearer credentials are attached to authorized requests. The browser holds the fan session in tab-scoped session storage. The app uses a same-origin content security policy. TLS termination and trusted proxy configuration remain operator responsibilities.

Signup creates fans only. PBKDF2-HMAC-SHA256 uses 600,000 iterations and a random salt. PostgreSQL enforces normalized email uniqueness. Only SHA-256 digests of opaque 256-bit tokens are persisted. Tokens expire after one hour. Logging out clears the browser session. It does not revoke a previously copied token. [Bounded request limits](backend/AUTH.md) use the socket peer before bearer lookup, then the normalized login email or authenticated fan ID. Review edge limits and token revocation before public exposure.

## Data flow

```mermaid
flowchart TD
    Browser["Browser"] <-->|HTTPS and WSS| Caddy["Caddy"]
    Caddy <-->|REST and WebSocket| Spring["Spring Boot"]
    Spring <-->|SQL| DB["PostgreSQL"]
    Simulator["Demo simulator"] --> Commit["Persist and commit delivery"]
    Commit --> DB
    Commit --> Fanout["After-commit live fan-out"]
    Browser --> Cursor["Reconnect with last applied sequence"]
    Cursor --> Buffer["Subscribe and buffer live frames"]
    Buffer --> Replay["Replay persisted balls in sequence order"]
    DB -.-> Replay
    Replay --> Handoff["Deduplicate and drain buffered live frames"]
    Fanout --> Buffer
    Fanout --> Spring
    Handoff --> Spring
```

1. The 2.5-second simulator and admin simulation endpoint use one writer. A row lock on the match serializes sequence allocation, persisted innings state and predictions. A delivery and any resulting settlement commit together. Two innings form one cycle. The sequence remains monotonic across cycles.
2. Wides and no-balls add runs without advancing legal deliveries. A persisted delivery of any kind locks the over for predictions. Partial final overs settle and never-started overs are void. Public ranking sums settled points per match and breaks ties by user ID.
3. WebSockets register before reading the replay upper bound. The per-subscriber worker sends persisted rows in ascending order, deduplicates live overlap and drains a bounded queue. Slow consumers reconnect from their cursor. Chat and commentary never advance the ball cursor. The leaderboard notice follows the closing ball. Clients refetch chat and rankings after reconnect.
4. The React client takes a scoreboard snapshot and loads the last 300 sequence positions for display and innings context. It retains 48 feed rows and ignores post-snapshot rows from this history read. The socket replays from the snapshot sequence. Gaps are buffered and persistent gaps trigger reconnect. After a long disconnect, large gaps trigger a bounded rebase. The raw REST balls API still supports arbitrary historical reads. Limit or paginate public historical traffic before opening it to untrusted load.
5. A fan and match scoped database upsert admits five chat attempts per rolling ten seconds. Only moderated, accepted text is saved. Ask classifies a restricted set of questions, moderates the question and computes the answer from a pinned score snapshot. Paid generation is optional. An asynchronous worker processes opted-in delivery markers using leases, unique match/sequence keys and validated output. See [AI controls](backend/AI.md).

Flyway V1–V6 own matches, balls, batter and wicket fields, accounts, access tokens, predictions, chat, rate limits, commentary and generation usage. The backend is the only application writer. The live subscriber registry is process-local. Multiple instances would need coordinated scheduling and cross-instance event distribution. Keep one replica, including during upgrades.

## Local production-image verification

Measured on Docker Desktop on 23 December 2026 IST using the original PostgreSQL 17 container and volume. The Java container was limited to two CPUs and 768 MiB, with a read-only root and 96 MiB tmpfs for /tmp. The image ran as 10001:10001, with port 18080 on loopback. Image size from Docker inspect was 469,614,589 bytes. Flyway validated all six migrations without applying or repairing any.

- Health returned 200 and `{"status":"ok"}`. Root and /matches/demo/summary served React. Unknown API and WebSocket paths returned 401 or 404. Plain HTTP GET /ws returned 400. A missing asset returned 404. None of these errors returned the React shell. Signup returned 201, login 200 and fan simulation 403. The temporary fan was removed.
- Chromium checked desktop at 1440×1000 and mobile at 390×844, plus navigation and horizontal overflow at 320, 375, 390, 430 and 768 pixels. Desktop history used since 3574 with socket cursor 3874. Mobile used 3579 with 3879. Reconnection at 3875 delivered 3876–3879 once in order and the UI matched the score of 4/0. Chat and leaderboard reads refreshed.
- The local Node check used 50 simultaneous clients for eight deliveries, sequences 3887–3894. All 400 arrived with zero missing, duplicate or out-of-order deliveries. The application after-commit callback to local receipt took 20 ms p95 and 22 ms maximum. The maximum met the one-second target. From cursor 3895 the reconnecting client replayed 3896–3898, then received 3899–3900 live. This excludes public network latency.
- The staging image and Java archive checks found no local credential matches or packaged environment files. Static checks have limited coverage. No live AI requests were reserved.

### Memory and CPU

Docker stats was sampled 17 times at roughly two-second intervals during the benchmark, including its reconnect phase.

| Container | Before | Highest sampled memory | Highest sampled CPU |
| --- | ---: | ---: | ---: |
| Spring Boot with React assets | 180.6 MiB | 196.3 MiB | 7.22% |
| PostgreSQL | 66.53 MiB | 69.12 MiB | 8.23% |

The application cgroup lifetime memory peak was 210,808,832 bytes (201.04 MiB), with no OOM kill. [Docker stats](https://docs.docker.com/reference/cli/docker/container/stats/) accounts for cache separately on Linux. Samples can miss brief spikes. This was a short local test with AI off and modest authentication traffic.

For a small always-on demo, provision 768 MiB to 1 GiB for the app and at least 512 MiB to 1 GiB separately for PostgreSQL as a starting estimate. Leave host and filesystem cache headroom. Monitor heap, RSS, database cache, slow queries, disk growth and socket drops. Reassess under sustained traffic before increasing concurrency.

### Storage through January 31, 2027 IST

The estimate starts at 11:14:13 IST on December 23, 2026 and ends at midnight starting February 1, 2027 IST. At 34,560 scheduled deliveries per day, 1,366,219 additional balls are projected, assuming continuous uptime and no manual simulation.

A session-only temporary table copied the balls schema, generated columns and indexes. Repeating real demo records with distinct sequences gave 92,136 rows using 13,697,024 bytes, including 3,596,288 bytes of indexes. The observed 148.66 bytes per row implies about 193.7 MiB of additional table and index storage. At measurement time the original database used 9,369,267 bytes. The projected database total is about 202.6 MiB before other growth.

Plan at least 2 GiB of database storage for a low-traffic demo with AI off, plus space for retained backups and host logs. This is a planning allowance. WAL retention, bloat, snapshots, migrations, users, predictions, chat and enabled commentary can change it materially. Database storage is separate from application images and build caches. The app has no automated ball retention policy.
