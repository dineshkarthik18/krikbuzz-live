# Public deployment

[Match centre](https://krikbuzz.13-203-144-85.sslip.io/) · [Health](https://krikbuzz.13-203-144-85.sslip.io/api/health) · [Live scoreboard](https://krikbuzz.13-203-144-85.sslip.io/api/matches/demo/scoreboard)

Verified December 24, 2026 IST. The running image was built from [revision 5f3b5c7](https://github.com/dineshkarthik18/krikbuzz-live/commit/5f3b5c7c7dc3560c5d76e50e2f37043078e09981) using the repository Dockerfile.

## Runtime

- One Amazon Linux 2023 EC2 `t3.small` in Mumbai runs the three containers. It has two vCPUs, 2 GiB RAM, Standard CPU credits and a 24 GiB encrypted gp3 volume.
- Caddy redirects HTTP to HTTPS and terminates TLS for the React app, API and WSS. The sslip.io hostname resolves to the retained Elastic IP. Only TCP 80 and 443 are publicly reachable through the security group.
- Spring Boot serves the embedded frontend and runs one simulator. Its published port binds to loopback. Caddy replaces forwarding headers before proxying requests. The deployment overrides the default with `SERVER_FORWARD_HEADERS_STRATEGY=native`.
- PostgreSQL 17.12 runs on the private Docker network. Its named volume persists on the same instance disk. Flyway applied V1–V6. The single VM is a shared failure point. A restart test covers persistence on that disk. Off-host backup restoration remains untested.
- A systemd timer stops the VM at 00:00 IST on February 1, 2027. The disk and Elastic IP continue to consume credits while retained. Check the deployment window and hostname before relying on these links after January 31.

## Public verification

HTTPS returned HTTP 200 and exactly `{"status":"ok"}` from `/api/health`. HTTP redirected with 308. Chrome showed live score changes over WSS at 1440 × 900 and 390 × 844 with zero horizontal overflow. Restarting the app and database preserved the full row at sequence 13. The simulator resumed at 14 with exactly one seed row.

| Public WSS check | Observed result |
| --- | --- |
| 50 simultaneous clients, sequences 52–59 | 400 of 400 deliveries, zero missing, duplicated or out of order |
| After-commit callback to client receipt | 305 ms p95, 612 ms maximum, below the 1 second target |
| Single reconnect from 60 | Replayed 61–63, then received 64–65 live, matching the continuous client |
| All 50 reconnecting after 83 | 150 replayed and 100 subsequent live deliveries, zero gaps, duplicates or ordering errors |

The public run adapted the [loopback benchmark](backend/scripts/check-websocket.mjs) to HTTPS and WSS. It compared delivered balls with persisted REST rows. Server time was 151–189 ms ahead of the client in probes before and after the sample. The reported latency uses the 170 ms midpoint, with an estimated ±19 ms clock uncertainty. This short sample measures transport after the commit callback. See [local measurements](ARCHITECTURE.md) for the separate Docker Desktop test.

## AI availability

The public simulator runs with generation disabled and a zero request cap. The commentary endpoint reported `enabled: false` and the database recorded zero generation reservations. Chat submissions and supported Ask questions require a successful moderation decision. The deployed service lacks a provider credential and returns 503 for those fan requests. Public match reads, predictions and the leaderboard operate independently.

The current generation adapter uses OpenAI. Bedrock would require a separate adapter and approved usage limits. On December 24 the Mumbai Bedrock availability API returned `NOT_AUTHORIZED` for all 14 candidates checked, including Mistral 7B Instruct, Gemma 3 4B and GPT OSS 20B. Applied on-demand request and token quotas were zero for those three. Mistral 7B is also [Legacy with end of life scheduled for March 30, 2027](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-mistral-ai-mistral-7b-instruct.html). The review used metadata only. See [AI controls](backend/AI.md) and [moderation behavior](backend/CHAT.md).
