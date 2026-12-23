# Fan chat

Use `POST /api/matches/demo/chat` with a fan Bearer token and
`Content-Type: application/json`. The body has exactly one field.

```json
{"text":"Nice shot!"}
```

A successful request returns 201 and the saved message. The public
`GET /api/matches/demo/chat?limit=50` returns `{"messages":[...]}` with the latest
50 messages by default. The allowed limit is 1–100. Results are ordered by
ascending message ID within that recent window.

The POST response, history entries and live WebSocket messages share the
following fields.

| Field | Meaning |
| --- | --- |
| `type` | Always `chat` |
| `id` | PostgreSQL message ID, independent of ball sequence |
| `match_id` | Subscribed match |
| `user_id`, `name` | Fan ID and display name. Email-like names appear as `Fan`. |
| `text` | Accepted plain text. Render as text, without interpreting HTML. |
| `created_at` | Database timestamp serialized as a UTC instant |

Connect to the usual match WebSocket, then fetch recent history. Merge by
message ID when history overlaps live events. Repeat on reconnect. Only
ball frames advance `since`. Chat and leaderboard notices share the bounded
per-connection send queue with balls. The server emits chat only after the
insert commits.

## Validation and rate limits

The JSON body is limited to 8 KiB. After trimming, the message must contain
1–500 Unicode code points with visible content. The server takes the user
ID from the token. Each fan has a separate rolling window per match. An
atomic PostgreSQL upsert retains the last five admitted request times.
Validation failures, blocked messages and provider outages consume slots.
Excess requests do not extend the window. The database lock is released
before the moderation request begins.

| HTTP status | Meaning |
| --- | --- |
| 400 | Invalid JSON, text or history limit |
| 401 / 403 | Missing or invalid login / user lacks the fan role |
| 404 | Unknown match |
| 413 | Request body exceeds 8 KiB |
| 422 | Provider blocked the message |
| 429 | Five attempts already admitted in the past ten seconds |
| 503 | Moderation unavailable or provider decision invalid |

## Moderation

The default adapter uses the [OpenAI moderation endpoint](https://developers.openai.com/api/reference/resources/moderations/methods/create/)
with `omni-moderation-latest`. Supply `OPENAI_API_KEY` through the launching
process environment before starting `.\run-backend.ps1`. The root dotenv
loader reads database credentials only. Keep the key out of project files,
command history and logs. The adapter sends the trimmed message and model
name. It omits match IDs, account details and login tokens.

Only a single explicit boolean `flagged: false` on a successful response
allows persistence. A missing key, network error, timeout, unexpected status
or malformed decision leaves the message unsaved and unpublished. The full
provider exchange has a three-second deadline. Existing history stays readable.

To change providers, supply another `ModerationProvider` implementation as the
primary Spring bean. Test sources use a loopback HTTP double and a generated
test credential. Run `.\run-backend.ps1 -Test` from the repository root.
The automated suite never requires a live moderation account.
