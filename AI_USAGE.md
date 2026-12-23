# Consolidated AI usage log

Project: Krikbuzz Live. Updated 23 December 2026 IST. OpenAI Codex assisted with implementation, debugging, testing, local verification and documentation. This log separates development assistance from application calls to an AI service. Earlier entries summarize the existing project and checkpoint records. The final section records the local production-image checks.

| Area | AI assistance | Evidence and limits |
| --- | --- | --- |
| Checkpoints 1–2 | Java 21 and Maven Wrapper setup, health, local PostgreSQL, Spring JDBC, Flyway and parameterized match reads | V1 seed at sequence 1, strict since queries and restart persistence verified previously. |
| Checkpoint 3 | Serialized demo writer, cycle recovery and cricket scoring | Tests cover extras, legal overs, wickets, innings transitions and restart. |
| Checkpoint 4 | After-commit WebSocket replay, bounded queues and reconnect tests | The deterministic replay race and the slow-subscriber tests remain in the suite. |
| Checkpoint 5 | Fan signup and login, password hashing, opaque tokens, role enforcement and optional admin bootstrap | Authorization tests include invalid and expired tokens, duplicate signup and concurrent simulation. |
| Checkpoint 6 | Prediction locking, per-cycle database uniqueness, one-time scoring and public leaderboard | Earlier local three-fan test awarded 10, 3 and 3 for an eight-run over. Original commit f27aac2 covers checkpoints 1–6. |
| Checkpoint 7 | Moderation adapter, persistent chat, rate limiting, public history and committed WebSocket messages | Local doubles exercised accepted, blocked, timed-out and failed moderation. Twelve concurrent submissions admitted five. |
| M6 | Asynchronous commentary, strict factual output validation, persisted retries, generation budget and Ask statistics | The suite used deterministic doubles and loopback HTTP servers. Live provider quality, billing and latency remain unverified. |
| Checkpoint 9 | React/TypeScript frontend, generated stadium artwork, responsive styling, auth flows, bounded history and reconnect logic | Frontend build and 18 tests passed. Chromium verified account flows, prediction lock and duplicate rejection, leaderboard settlement and honest unavailable states. |
| Production preparation | Docker build, single-origin routing and security rules, runtime profile, capacity analysis, browser and load tests | Local Docker Desktop only. No remote deployment, purchases or pushes. |
| Public-release review | Codex added bounded signup, login and Ask limits, corrected cooldown feedback, tested forwarding headers and reviewed source and Git history for secrets | 44 backend and 18 frontend tests passed. Local production image returned 429 with Retry-After on peer attempts 6, 16 and 31 respectively. All 400 sampled WebSocket deliveries arrived once in order. Reconnect replayed three missed deliveries. Public ingress remains untested. |

## Production preparation verification

- The Maven Wrapper completed all 41 backend tests with no failures, errors or skips. A multi-stage build packaged the Vite bundle into Spring Boot. The final runtime was non-root. The image and JAR audit found no local credential matches. The runtime received database credentials separately.
- The app ran on loopback port 18080 with the original external PostgreSQL container. Six migrations validated. Health, static assets, deep navigation, reserved routes, fan registration, login and admin denial were verified. Chromium verified bounded history, reconnect and responsive rendering using the container origin.
- The 50-client local check delivered all 400 events once and in order, with 20 ms p95 and 22 ms maximum callback-to-receipt latency. Peak sampled app and database memory were 196.3 and 69.12 MiB respectively. See [measurements, assumptions and limits](ARCHITECTURE.md).
- The original volume remained healthy with exactly one seed delivery. The app container stopped at sequence 3931. The restored source server advanced to 3933. The temporary test account and application container were removed. The production-check image remains local.

## Human configuration and review

Keep all real credentials in runtime secret storage. No real provider key was supplied and no paid generation requests were reserved. Keep worker and budget gates disabled until the operator approves a spending limit. Review provider handling of submitted chat and questions before enabling moderation. Complete external TLS, ingress, backup restoration and sustained-load checks in the selected hosting environment before release. No external hosting, DNS, payment or production infrastructure was configured.
