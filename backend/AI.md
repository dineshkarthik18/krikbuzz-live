# M6 · Commentary and Ask the match

## Automated commentary

The backend returns `automated_commentary` alongside delivery facts in REST
history and in live and replayed `ball` frames. The frontend labels it
**Automated commentary**. It renders stored bat runs, each type of extra and
wicket events. It cannot infer a dismissal type, shot or player name from data
the simulator does not record. The server computes it on demand without a model
call, additional database query, job, migration or historical write.

This fallback is separate from optional model commentary. It works with
generation disabled. Ask continues to use the existing question allowlist,
moderation and database facts. No Cloudflare provider or model-based Ask routing
is integrated.

In the final Workers Free Granite check, the model returned usable phrase IDs
for three of twelve four-delivery batches and mapped ten of eleven supported
questions to the right intent. Six of 48 full-batch choices matched the tone
rules. The estimated 3,693 neurons per day with retries, partial batches and
500 Ask requests fit the quota, but the selection quality did not justify an
adapter. The automated feed does not provide generated analysis or predictions.

## Defaults and approval

Paid generation is off by default. The backend reads process environment
variables at startup. The root launcher only loads database values from
`.env`. Keep credentials server-side, outside Git, logs and command history.

| Environment variable | Meaning |
| --- | --- |
| `OPENAI_API_KEY` | Server credential shared with the existing moderation adapter |
| `KRICKBUZZ_AI_MODEL` | Generation model, default `gpt-4.1-mini` |
| `KRICKBUZZ_AI_WORKER_ENABLED` | Explicit opt-in for both paid features, default false |
| `KRICKBUZZ_AI_BUDGET_APPROVED` | Operator approval after reviewing expected usage and cost, default false |
| `KRICKBUZZ_AI_MAX_REQUESTS` | Positive **cumulative** request ceiling for this database, default 0 |

All gates must pass before any paid generation. Supplying a key alone
allows moderation and deterministic Ask answers. With no key, supported
questions fail closed with 503. Changing settings requires a backend restart.
To stop generation, disable the worker and restart. Do not reset usage or
enable live generation as part of verification.

The counter is shared by Ask, commentary and retries. PostgreSQL atomically
reserves one request before each provider call. A failed, timed-out or
interrupted call still counts. Read the current total with
`SELECT reserved FROM ai_request_usage WHERE singleton`. A ceiling of 100
and a current count of 90 allow ten more calls. There is no midnight or
restart reset. Increasing the ceiling requires a new spending decision.
The cap measures requests. Set a separate provider-side spending limit
where available and monitor actual token usage and charges.

## Continuous demo estimates

At one ball every 2.5 seconds, 24 hours gives 34,560 deliveries. At four
deliveries per batch that is 8,640 generation requests per day, or 259,200
per 30 days. One delivery per call would instead require 34,560 requests
per day. Three attempts per ball could reach 103,680 calls in the worst
unbatched case, subject to the configured ceiling. Add one generation
request per supported Ask when paid generation is on. Supported questions
also use the existing moderation endpoint.

Planning assumption for a four-ball batch is 250–400 input tokens and
100–200 output tokens, including instructions and JSON. That gives about
2.16–3.46 million input and 0.86–1.73 million output tokens per day at
8,640 calls. These estimates have yet to be metered. Actual totals depend
on the tokenizer, batch size, responses and retries. The adapter caps its
serialized request at 3,072 bytes and requests at most 384 output tokens.
Bytes and tokens are different units. For a daily cost estimate, multiply
input and output totals in millions by the chosen model's respective
[current rates](https://openai.com/api/pricing/) and add them.

## Per-ball commentary

The delivery INSERT writes a nullable queue timestamp only while generation
is enabled. No earlier deliveries or disabled-period balls are selected.
Rollback discards the marker. A separate worker polls every 500 ms and
atomically transfers committed markers into jobs keyed by `(match_id, seq)`.
It clears only the queue timestamp. The score, delivery sequence and ball
WebSocket path never wait on a model call.

A batch contains up to four deliveries from one match. It can run when full
or once the oldest has waited eight seconds, plus polling and worker load.
The worker takes a 30-second lease, commits the claim, then calls the
[Responses API](https://developers.openai.com/api/reference/resources/responses/methods/create/)
with a six-second deadline. It sends only server-derived cricket statements
and sequence numbers with fixed phrasing instructions. It requests
`store: false`. Only complete, unique, correctly mapped lines with the
exact facts and allowed wording variations pass validation. No part of an
invalid batch is stored as ready.

A failure leaves a short error code. Retry delays are five and ten seconds,
with a maximum of three attempts. A crash leaves a recoverable marker or
lease. A request can be repeated after a crash, but a stale lease cannot
overwrite a result or publish it twice. Budget exhaustion leaves jobs
pending and uses no model attempt. Re-enabling can resume previously
approved unfinished jobs. Historical and disabled-period backfill is absent.

Public `GET /api/matches/demo/commentary?since=0` returns `enabled` and
`commentary`, up to 100 rows ordered by ascending sequence strictly greater
than `since`. The enabled flag reports startup configuration. Per-row state
is `pending`, `processing`, `ready` or `failed`. Only ready rows have lines.
Revisit unresolved sequences on reconnect. The live frame after commit is
shaped like the following example.

```json
{"type":"commentary","match_id":"demo","seq":42,"line":"Batter 1 adds 4 runs!"}
```

Merge commentary by its match and sequence. Only a ball frame advances the
existing WebSocket replay cursor. Reconnects recover stored lines via HTTP.

## Ask the match

Send a fan Bearer token and JSON to `POST /api/matches/demo/ask`.

```json
{"question":"Who is the top scorer?"}
```

The response has exactly one `answer` string. Other supported questions
include “What is the current score?”, “How many wickets have fallen?” and
“What is the run rate?”. The whole question must match a supported form.
There is a 200-character question limit and a 2 KiB request limit.
Unsupported questions and appended instructions return 422 before calling
either provider. Supported questions go through moderation. A moderation
block returns 422. A failed moderation check, provider timeout, unavailable
budget or invalid generated answer returns 503.

Stats refer to the current cycle and innings at a single score snapshot.
Batter numbers identify lineup slots. Top scorers share ties and get only
bat runs. The total includes extras. Run rate uses legal deliveries and
is undefined before the first legal delivery. The generation provider
receives the computed statement and its sequence only. Fan questions,
chat, user names and credentials are excluded from the generation input.

## Local tests

Run `.\run-backend.ps1 -Test` from the repository root. The application
worker stays offline in tests. Isolated fixtures use in-process doubles
and loopback HTTP servers with generated test credentials. These checks
verify contracts and failure behavior. Live model quality and billing
require separate, explicitly approved verification.
