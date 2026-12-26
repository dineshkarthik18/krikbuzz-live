# Public deployment

[Match centre](https://krikbuzz.13-203-144-85.sslip.io/) · [Health](https://krikbuzz.13-203-144-85.sslip.io/api/health) · [Live scoreboard](https://krikbuzz.13-203-144-85.sslip.io/api/matches/demo/scoreboard)

Verified December 24, 2026 IST. The current automated commentary image was built using the repository Dockerfile and loaded over the existing authenticated SSH tunnel. Its Linux image configuration digest is `sha256:3cd915dc71cc442187c832082f44a226e01ef8e9978ad9e6e97a979628bac8aa`.

## Runtime

- One Amazon Linux 2023 EC2 `t3.small` in Mumbai runs the three containers. It has two vCPUs, 2 GiB RAM, Standard CPU credits and a 24 GiB encrypted gp3 volume.
- Caddy redirects HTTP to HTTPS and terminates TLS for the React app, API and WSS. The sslip.io hostname resolves to the retained Elastic IP. Only TCP 80 and 443 are publicly reachable through the security group.
- Spring Boot serves the embedded frontend and runs one simulator. Its published port binds to loopback. Caddy replaces forwarding headers before proxying requests. The deployment overrides the default with `SERVER_FORWARD_HEADERS_STRATEGY=native`.
- PostgreSQL 17.12 runs on the private Docker network. Its named volume persists on the same instance disk. Flyway applied V1–V6. A restart test covers persistence on that disk, and the December 25 off-host restore drill verified a separate logical copy. The single VM remains a shared failure point.
- A systemd timer stops the VM at 00:00 IST on February 1, 2027. The disk and Elastic IP continue to consume credits while retained. Check the deployment window and hostname before relying on these links after January 31.

## Automated commentary rollout

The rollout replaced only the backend container and retained the previous moderation-enabled backend for rollback. PostgreSQL, its volume, Caddy, the public URL and AWS resources stayed in place.

| Public check | December 24 result |
| --- | --- |
| Health and mobile | Health returned 200 with `{"status":"ok"}`. Chrome at 390 × 844 rendered newly committed delivery 23503 with **Automated commentary** and zero horizontal overflow. |
| Moderation and Ask | Clean chat 201, abusive chat 422, unsupported Ask 422. Supported Ask returned 82/1 after 7.3 overs, matching the stored scoreboard at sequence 23501. The temporary fan and accepted chat message were removed. |
| Delivery and reconnect | 50 clients received 800 frames, including 650 live and 150 replayed, with zero gaps, duplicates or ordering errors. Live and replayed commentary matched their persisted REST rows. |
| Commit-to-receive latency | 87 ms p95, 95 ms measured maximum and 164 ms conservative maximum with clock uncertainty included. The warmed steady phase stayed at or below 157 ms and live delivery after reconnect stayed at or below 164 ms. |
| Generation | Both generation gates were off, the request cap and reservation counter were zero, and production had no Cloudflare or Qwen configuration. |

The benchmark waited for all 50 clients to receive a live frame before starting the timed sample. It then reconnected all clients, compared each frame to its stored delivery and required each client to resume live. Server clock bounds came from HTTPS Date headers before and after the sample. The final group warmed up in 2.53 seconds, with a conservative 125 ms maximum for frames received during warmup. Earlier attempts rolled back after mobile or reconnect checks failed. A separate cold-connection test exceeded one second on both the candidate and the previous backend. This rollout verifies the steady delivery target and post-reconnect live delivery in the final sample. Cold startup and sustained-load performance remain limitations.

The image and its embedded app were scanned alongside the source. No configured credential values matched. An embedded PEM fixture in the GnuTLS binary matched the pinned base image byte for byte.

## December 25 cold connection investigation

Run the same read-only [Node 22 benchmark](backend/scripts/check-websocket-cold.mjs) against the local backend and public endpoint. The optional final argument sets the number of 50-client bursts.

```powershell
node backend/scripts/check-websocket-cold.mjs http://127.0.0.1:8080 3
node backend/scripts/check-websocket-cold.mjs https://krikbuzz.13-203-144-85.sslip.io 3
```

Each burst opens 50 fresh connections immediately after a witness observes a committed ball, requesting the three rows through that ball. The script times from client dial to the WebSocket open event, then from open to receipt of the third replayed row. It reports separately any clients whose replay grew while the simulator kept running. For live delivery it measures only from the server's after-commit timestamp to the client receive event. Waiting for the next simulator tick is outside that interval.

| Interval, ms | Local p95 range / largest max | Public p95 range / largest max |
| --- | ---: | ---: |
| Dial to WebSocket upgrade | 166–250 / 251 | 262–340 / 345 |
| Upgrade to third replayed ball | 77–162 / 235 | 85–205 / 221 |
| Published live ball to client receipt | 11–26 / 27 | 28–36 / 37 |

Each target delivered exactly 450 replayed and 450 live frames across three bursts, with zero gaps, duplicates or ordering errors. No client needed an expanded replay. The live figures use the midpoint of each burst's clock bounds. The local run shared the client clock (±1 ms allowance). Public HTTPS Date probes bounded the server ahead of the client within +1,315 to +1,474 ms across the runs. Including the full clock uncertainty, the largest live delay was 29 ms locally and 110 ms publicly. Upgrade and replay use only the client monotonic clock and need no clock correction.

The intermittent December 24 startup delay did not recur in these samples. Public upgrades were slower than loopback, and the client took 122–208 ms to start all 50 public dials, compared with 18–25 ms locally. The local Java backend used loopback HTTP. The public path includes the client's HTTPS connection setup, the network and the edge proxy. These measurements cannot isolate a Caddy, TLS or backend bottleneck. The benchmark and findings were retained. No production or WebSocket code change was made.

## December 25 sustained public WebSocket check

The 30-minute target run used 50 public WSS clients with rotating cohorts of 10 reconnecting every three minutes after missing at least three persisted balls. The run missed the one-second latency limit and stopped safely after **18 minutes 43 seconds**. At least 20% of measured live receipts exceeded one second on successive deliveries, triggering the latency guard. No production configuration was changed. Public health returned HTTP 200 and PostgreSQL was accepting connections immediately after the run.

| Measured before the stop | Result |
| --- | --- |
| Delivery and reconnect | 22,267 live receipts and 180 replay receipts. All 60 reconnects completed across six waves. No sequence gaps, duplicates or ordering errors were observed by the connected clients. |
| Live commit-to-receive latency | 38 ms p50, 104 ms p95, 586 ms p99 and 3,035 ms maximum. The maximum with clock uncertainty was 3,087 ms. Time waiting for the next simulator delivery was excluded. |
| Host and app | CPU credits stayed at 576 across five reads of five-minute CloudWatch datapoints. Sampled host CPU peaked at 4.62% and available memory stayed between 1,012 and 1,041 MiB. Peak app, PostgreSQL and Caddy memory was 256.7, 54.39 and 30.57 MiB respectively. |
| Storage | The database grew from 17,159,859 to 17,217,203 bytes over 38 telemetry samples. Host free disk remained between 18,723 and 18,724 MiB. |

Health was polled every 15 seconds and host resources every 30 seconds. Additional guards covered a stalled simulator or client, repeated health failure, low credits or memory, disk pressure, and sustained CPU use or CPU steal. The benchmark checked each client's sequence on receipt and compared delivered payloads across clients. It stopped before the planned final common-window REST reconciliation. Sampled resources had headroom when the latency guard tripped, so the run does not isolate the source of the delay or establish 30-minute performance. Clock bounds came from HTTPS Date probes, with an overall server-minus-client range of +1,237 to +1,593 ms.

## December 26 sustained latency investigation

The original soak runner, aggregate JSON report and host telemetry were recovered. The December 25 report retained summaries for six ten-client reconnect waves, clock probes, resource samples and final latency percentiles. It did not retain individual receipt records. The stop occurred at 1,123 seconds, 43 seconds after wave six began, but the affected ball sequences, client IDs and connection generations cannot be recovered from the saved traces. The single Node receiver reported 24.9 ms p95 and 493.4 ms maximum event-loop delay for the run as a whole. That maximum is not aligned to the late receipts. With public clock half-widths up to about 110 ms and no simultaneous loopback receipts, the saved evidence cannot assign the seconds-long delay to the fan-out, network or receiving host.

The diagnostic now runs 25 clients in the driver and 25 in a separate receiver process. Each process timestamps the receipt before IPC and logs its own event-loop delay windows. A trace can group slow receipts by sequence, client, and reconnect generation. Final reconciliation checks one ordered receipt per client against the common persisted REST window. The public mode requires existing host telemetry and EC2 credit checks and keeps the latency, availability and resource stop guards. The optional host sampler adds one read-only loopback witness. Its socket receipts can distinguish delays common to the app from delays along the public route, with connection-specific server queues still possible. No app send-return timestamp is treated as a receipt.

```powershell
# From the repository root, with the local Java app and demo simulator running.
node backend/scripts/check-websocket-sustained.mjs http://127.0.0.1:8080 52 backend/target/local-ws.json
node backend/scripts/check-websocket-sustained.mjs http://127.0.0.1:8080 42 backend/target/local-ws-control.json --inject-local-pause
node backend/scripts/summarize-websocket-sustained.mjs backend/target/local-ws.json
node backend/scripts/summarize-websocket-sustained.mjs backend/target/local-ws-control.json
```

The initial local capture observed 970 live and 30 replayed receipts, with a conservative live maximum of 19 ms and one successful ten-client reconnect wave. A roughly 207-second receiver pause interrupted that capture and its final REST request failed. The 52-second local retry verified exactly 1,000 receipts against 20 persisted balls, including 30 replayed across 10 reconnects, with no gaps, duplicates or ordering errors. Live p95 was 15 ms and the conservative maximum was 20 ms.

The 42-second control verified 800 receipts against 16 persisted balls. An intentional two-second pause in the independent receiver delayed all 25 of its clients on sequence 13,775 to a conservative maximum of 1,527 ms, while the driver clients saw that same ball within 4 ms. All 25 slow receipts were on the original connections before any reconnect wave. The independent process recorded a 2,002 ms event-loop delay. This establishes the signature of a receiver-side stall in the local control. The cause of the December 25 public delay remains open.

All 20 focused replay, chat, Ask and commentary regression tests passed with generation disabled. The optional public diagnostic was skipped within the timebox. Both receiver processes here used the same local host, so agreement between them cannot distinguish shared network or host delay from common server delay. The host sampler was syntax-checked and was not run on production. There was no production code, queue, resource or configuration change.

## December 25 off-host PostgreSQL restore

A read-only PostgreSQL transaction exported one snapshot and generated its verification manifest. PostgreSQL 17.12 `pg_dump` used that same snapshot in custom format while the exporting transaction stayed open. The 473,842-byte archive traveled over the existing pinned SSH tunnel and was sealed with AES-256-GCM in a private non-synced local directory. The decryption key was kept in memory for the drill.

The archive restored into a fresh, disposable local PostgreSQL 17.12 container and volume with no external network or published port. `pg_restore --exit-on-error --single-transaction` completed in 1.95 seconds. All ten table counts, per-match sequence high-water marks, Flyway V1–V6 statuses and checksums, and the single demo seed row matched the manifest. The demo high-water mark was 59,451 across 59,451 stored deliveries. The snapshot held zero generation reservations.

An isolated local app with the simulator and generation disabled used a SELECT-only database role to replay 129 deliveries, sequences 59,323–59,451. All frames matched the restored REST rows and the snapshot's ordered replay digest, with no gaps or duplicates. The encrypted file, temporary database, containers and volume were removed. Neither existing database was a restore target.

This was a point-in-time logical drill at the measured data size. It did not exercise recovery of server configuration or roles, point-in-time WAL recovery, failover, or a recurring backup and retention policy. The 1.95 seconds measures only the restore command.

## Initial public verification

HTTPS returned HTTP 200 and exactly `{"status":"ok"}` from `/api/health`. HTTP redirected with 308. Chrome showed live score changes over WSS at 1440 × 900 and 390 × 844 with zero horizontal overflow. Restarting the app and database preserved the full row at sequence 13. The simulator resumed at 14 with exactly one seed row.

| Public WSS check | Observed result |
| --- | --- |
| 50 simultaneous clients, sequences 52–59 | 400 of 400 deliveries, zero missing, duplicated or out of order |
| After-commit callback to client receipt | 305 ms p95, 612 ms maximum, below the 1 second target |
| Single reconnect from 60 | Replayed 61–63, then received 64–65 live, matching the continuous client |
| All 50 reconnecting after 83 | 150 replayed and 100 subsequent live deliveries, zero gaps, duplicates or ordering errors |

The public run adapted the [loopback benchmark](backend/scripts/check-websocket.mjs) to HTTPS and WSS. It compared delivered balls with persisted REST rows. Server time was 151–189 ms ahead of the client in probes before and after the sample. The reported latency uses the 170 ms midpoint, with an estimated ±19 ms clock uncertainty. This short sample measures transport after the commit callback. See [local measurements](ARCHITECTURE.md) for the separate Docker Desktop test.

## AI availability

The public simulator runs with generation disabled and a zero request cap. Free OpenAI moderation remains active. Automated commentary formats stored delivery facts. Ask computes answers from stored match facts after moderation. The rollout recorded zero generation reservations.

The current generation adapter uses OpenAI. Bedrock would require a separate adapter and approved usage limits. On December 24 the Mumbai Bedrock availability API returned `NOT_AUTHORIZED` for all 14 candidates checked, including Mistral 7B Instruct, Gemma 3 4B and GPT OSS 20B. Applied on-demand request and token quotas were zero for those three. Mistral 7B is also [Legacy with end of life scheduled for March 30, 2027](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-mistral-ai-mistral-7b-instruct.html). The review used metadata only. See [AI controls](backend/AI.md) and [moderation behavior](backend/CHAT.md).
