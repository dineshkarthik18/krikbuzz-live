# Over predictions

Send `POST /api/matches/demo/predictions` with a fan Bearer token and
`Content-Type: application/json`. An example for the second over of innings 1 is

```json
{"innings":1,"over":1,"bucket":"6-10"}
```

These three fields are required exactly once. Innings are integers 1 and 2.
Over numbers are integers **0 through 19**, matching `balls.over_no`.
The only bucket strings are `"0-5"`, `"6-10"` and `"11+"`.
The server takes the fan ID from the token and the demo cycle from match state.

## When a prediction is open

Only the next over that has yet to start is eligible. A fresh match opens
innings 1, over 0. When any delivery of over 0 is saved, including a wide or
no-ball, submissions move to over 1. Over 1 remains open after the sixth
legal ball of over 0 until the first delivery of over 1. Once over 19 starts
or the innings ends, the target moves to over 0 of the next innings.
After innings 2 this means innings 1 of the next demo cycle.

The prediction and delivery transactions both take `SELECT ... FOR UPDATE`
on the same match row before reading the latest committed deliveries in a
separate statement. If a submission wins the lock, it commits before the ball.
If the ball wins, a waiting submission sees the new target. The database
primary key permits one choice per fan, match, cycle, innings and over.

An accepted submission returns 201 with its match, cycle, innings, over,
bucket and pending status. Invalid input returns 400, missing or invalid
authentication 401, a non-fan 403 and an unknown match 404. A duplicate,
started or out-of-turn prediction returns 409 with the reason in `detail`.

## Settlement

The sixth legal ball, tenth wicket or successful chase closes the over.
The closing transaction adds bat runs, wides, no-balls, byes and leg-byes.
It scores the played part of a shortened over, even a chase won on a wide.
Any following over that never started in that innings is void and earns no points.
Only pending predictions are settled. Each scored row stores a single run
total and PostgreSQL derives one award from it.

“Next one” means **one adjacent bucket in either direction**.

| Prediction | 0–5 runs | 6–10 runs | 11 or more runs |
| --- | ---: | ---: | ---: |
| `0-5` | 10 | 3 | 0 |
| `6-10` | 3 | 10 | 3 |
| `11+` | 0 | 3 | 10 |

## Leaderboard and live updates

Public `GET /api/matches/demo/leaderboard` returns an array of
`user_id`, `name` and `score` entries for fans with settled predictions.
Scores accumulate across cycles of the same match, including zero-point
awards. Higher scores come first and ties use ascending user UUID.
The query omits email and substitutes `Fan` for names containing `@`.

Read the leaderboard on connect and reconnect. After a scoring commit,
the existing match WebSocket sends a separate refresh notification following
the closing ball. For example, a close at sequence 44 can produce

```json
{"type":"leaderboard","match_id":"demo","after_seq":44}
```

Fetch the leaderboard again on this message. Advance the replay cursor only
for `type:"ball"` messages. Refresh notices are live only. Ball replay
continues to use `/ws?matchId=demo&since=<last ball seq>`.
