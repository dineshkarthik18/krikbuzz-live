# Consolidated AI usage log

Updated December 27, 2026 IST. OpenAI Codex assisted with Krikbuzz Live implementation, debugging, testing, deployment and documentation. The log distinguishes development assistance from application calls to an AI service.

| Area | AI assistance | Evidence and limits |
| --- | --- | --- |
| Checkpoints 1–2 | Java 21 and Maven Wrapper setup, health, local PostgreSQL, Spring JDBC, Flyway and parameterized match reads | V1 seed at sequence 1, strict since queries and restart persistence verified previously. |
| Checkpoint 3 | Serialized demo writer, cycle recovery and cricket scoring | Tests cover extras, legal overs, wickets, innings transitions and restart. |
| Checkpoint 4 | After-commit WebSocket replay, bounded queues and reconnect tests | The deterministic replay race and the slow-subscriber tests remain in the suite. |
| Checkpoint 5 | Fan signup and login, password hashing, opaque tokens, role enforcement and optional admin bootstrap | Authorization tests include invalid and expired tokens, duplicate signup and concurrent simulation. |
| Checkpoint 6 | Prediction locking, per-cycle database uniqueness, one-time scoring and public leaderboard | Earlier local three-fan test awarded 10, 3 and 3 for an eight-run over. Published commit b5a52db covers checkpoints 1–6. |
| Checkpoint 7 | Moderation adapter, persistent chat, rate limiting, public history and committed WebSocket messages | Local doubles exercised accepted, blocked, timed-out and failed moderation. Twelve concurrent submissions admitted five. |
| M6 | Asynchronous commentary, strict factual output validation, persisted retries, generation budget and Ask statistics | Backend tests use deterministic doubles and loopback HTTP servers. Public Ask answers use stored match statistics after moderation. Paid generation is disabled. |
| Checkpoint 9 | React/TypeScript frontend, generated stadium artwork, responsive styling, auth flows, bounded history and reconnect logic | Frontend build and 18 tests passed. Chromium verified account flows, prediction lock and duplicate rejection, leaderboard settlement and honest unavailable states. |
| Production preparation | Docker build, single-origin routing and security rules, runtime profile, capacity analysis, browser and load tests | Local Docker Desktop only. No remote deployment, purchases or pushes. |
| Public-release review | Codex added bounded signup, login and Ask limits, corrected cooldown feedback, tested forwarding headers and reviewed source and Git history for secrets | 44 backend and 18 frontend tests passed. Local production image returned 429 with Retry-After on peer attempts 6, 16 and 31 respectively. All 400 sampled WebSocket deliveries arrived once in order. Reconnect replayed three missed deliveries. |

## Public deployment verification

Codex assisted with EC2 setup, TLS, database persistence checks, browser testing, WebSocket replay validation and the moderation-only rollout. The [public deployment report](DEPLOYMENT.md) records the runtime checks and clock correction. The Bedrock review used catalog, authorization, quota, pricing and lifecycle data and did not invoke a model.

Codex tested Qwen locally and Granite on Workers Free in separate feasibility exercises. The final Granite phrase-ID trial used 7.82 estimated neurons and returned usable output for 3 of 12 four-ball batches. These providers are absent from production. Codex then implemented the deterministic renderer, mobile labeling, and REST and WebSocket regression checks. The application renders automated commentary from stored delivery facts without an inference call.

For the automated commentary rollout, Codex ran 47 backend tests and 19 frontend tests, built and scanned the image, and assisted with the backend-only restart and rollback checks. The final public check verified 800 frames for 50 clients, including 150 replayed, and a conservative 164 ms warmed-client maximum. Mobile rendering, moderation and database-grounded Ask passed. Paid generation reservations stayed at zero. See the [rollout record](DEPLOYMENT.md#automated-commentary-rollout).

## Local production image verification

- The Maven Wrapper completed all 41 backend tests with no failures, errors or skips. A multi-stage build packaged the Vite bundle into Spring Boot. The final runtime was non-root. The image and JAR audit found no local credential matches. The runtime received database credentials separately.
- The app ran on loopback port 18080 with the original external PostgreSQL container. Six migrations validated. Health, static assets, deep navigation, reserved routes, fan registration, login and admin denial were verified. Chromium verified bounded history, reconnect and responsive rendering using the container origin.
- The 50-client local check delivered all 400 events once and in order, with 20 ms p95 and 22 ms maximum callback-to-receipt latency. Peak sampled app and database memory were 196.3 and 69.12 MiB respectively. See [measurements, assumptions and limits](ARCHITECTURE.md).
- The original volume remained healthy with exactly one seed delivery. The app container stopped at sequence 3931. The restored source server advanced to 3933. The temporary test account and application container were removed. The production-check image remains local.

## Human configuration and review

Keep all real credentials in runtime secret storage. Keep worker and budget gates disabled until the operator approves a spending limit. Review provider handling of submitted chat and questions before enabling moderation. A one-time logical backup restore passed. The 30-minute sustained-load target remains unverified. See the [restore drill](DEPLOYMENT.md#december-25-off-host-postgresql-restore) and [soak results](DEPLOYMENT.md#december-25-sustained-public-websocket-check).

## December 27 reviewer preparation

Codex compared the live and local behavior with the Round 2 brief, added the local offline scorecard and wrote targeted browser and regression checks. The candidate passed 47 backend and 23 frontend tests and the production-image build. Chromium verified offline refresh and ordered recovery at desktop and mobile sizes and retired an obsolete shell cache in an isolated update test. The acceptance check on the existing public deployment exercised auth, prediction settlement, chat delivery and limits, and grounded Ask. It used existing OpenAI moderation. Generation reservations remained at zero. No generation model was called or added in this review.
