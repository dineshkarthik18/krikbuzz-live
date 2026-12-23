// Node 22+, same Windows clock as the backend. Run only against the local simulator.
import assert from 'node:assert/strict';
import { setTimeout as pause } from 'node:timers/promises';

const port = Number(process.env.KRICKBUZZ_BENCH_PORT || 8080);
assert(Number.isInteger(port) && port > 0 && port <= 65535);
const host = '127.0.0.1:' + port;
const fans = [];
const errors = [];
const count = 50;
const sampleSize = 8;

async function read(path) {
  const res = await fetch(`http://${host}/api/matches/demo/${path}`, { signal: AbortSignal.timeout(5000) });
  assert.equal(res.status, 200);
  return res.json();
}

function connect(since) {
  const socket = new WebSocket(`ws://${host}/ws?matchId=demo&since=${since}`);
  const fan = { socket, frames: [], closing: false };
  fans.push(fan);
  socket.onmessage = ({ data }) => {
    const received = Date.now();
    const { type, commitObservedAtMs, ...ball } = JSON.parse(data);
    if (type === 'commentary') {
      assert.equal(ball.match_id, 'demo');
      assert(Number.isSafeInteger(ball.seq) && typeof ball.line === 'string');
      return;
    }
    if (type === 'chat') {
      assert.equal(ball.match_id, 'demo');
      assert(Number.isSafeInteger(ball.id) && typeof ball.text === 'string');
      assert(!('seq' in ball));
      return;
    }
    if (type === 'leaderboard') {
      assert.equal(ball.match_id, 'demo');
      assert(Number.isSafeInteger(ball.after_seq) && ball.after_seq <= last(fan));
      assert(!('seq' in ball));
      return;
    }
    assert.equal(type, 'ball');
    assert.equal(ball.match_id, 'demo');
    assert(Number.isSafeInteger(ball.seq) && ball.seq > since);
    fan.frames.push({ ball, received, commitObservedAtMs });
  };
  socket.onerror = event => errors.push(event.message ?? 'WebSocket error');
  socket.onclose = event => {
    if (!fan.closing) errors.push(`Unexpected close ${event.code} ${event.reason}`);
  };
  return fan;
}

function disconnect(fan) {
  fan.closing = true;
  fan.socket.close(1000);
}

async function waitFor(predicate, timeout, reason) {
  const deadline = Date.now() + timeout;
  while (!predicate()) {
    assert.deepEqual(errors, []);
    assert(Date.now() < deadline, reason);
    await pause(25);
  }
}

const last = fan => fan.frames.at(-1)?.ball.seq ?? -1;
const range = (fan, low, high) => fan.frames.filter(({ ball }) => ball.seq >= low && ball.seq <= high);

try {
  const { seq } = await read('scoreboard');
  const group = Array.from({ length: count }, () => connect(seq));
  const [a, b] = group;
  // Discard handshake/replay time. Every fan must have received a frame before the window.
  await waitFor(() => group.every(fan => last(fan) > seq), 15000, 'Warm-up timeout');
  const start = (await read('scoreboard')).seq + 1;
  const end = start + sampleSize - 1;
  await waitFor(() => last(a) > end, 35000, 'Live sample timeout');
  await pause(1000); // Allow a lagging client to finish; receive timestamps are recorded above.
  const { balls } = await read(`balls?since=${start - 1}`);
  const expected = balls.filter(ball => ball.seq <= end);
  assert.deepEqual(expected.map(b => b.seq), Array.from({ length: sampleSize }, (_, i) => start + i));

  const latencies = [];
  let missing = 0, duplicates = 0, outOfOrder = 0;
  for (const fan of group) {
    const frames = range(fan, start, end);
    const seen = new Set();
    let previous = start - 1;
    for (const { ball, received, commitObservedAtMs } of frames) {
      if (seen.has(ball.seq)) duplicates++;
      if (ball.seq < previous) outOfOrder++;
      seen.add(ball.seq);
      previous = ball.seq;
      assert.deepEqual(ball, expected[ball.seq - start]);
      assert(Number.isSafeInteger(commitObservedAtMs), 'Live sample has no after-commit timestamp');
      latencies.push(received - commitObservedAtMs);
    }
    missing += sampleSize - seen.size;
  }
  latencies.sort((a, b) => a - b);
  const p95Ms = latencies[Math.ceil(latencies.length * 0.95) - 1];
  const maxMs = latencies.at(-1);
  console.log(JSON.stringify({ scope: 'LOCAL', clients: count, start, end, received: latencies.length,
    missing, duplicates, outOfOrder, p95Ms, maxMs, underOneSecond: maxMs < 1000 }));
  assert.deepEqual(errors, []);
  assert.equal(missing + duplicates + outOfOrder, 0);
  assert(latencies[0] >= 0, 'Local clock moved backwards');
  assert.deepEqual(range(a, start, end).map(f => f.ball), range(b, start, end).map(f => f.ball));

  // Keep A online as the reference while B misses at least three committed deliveries.
  for (const fan of group.slice(1)) disconnect(fan);
  await waitFor(() => b.socket.readyState === WebSocket.CLOSED, 5000, 'Disconnect timeout');
  const cursor = last(b);
  await waitFor(() => last(a) >= cursor + 3, 15000, 'Waiting for three missed deliveries');
  const through = (await read('scoreboard')).seq;
  const resumed = connect(cursor);
  await waitFor(() => last(resumed) >= through + 2 && last(a) >= through + 2, 15000, 'Reconnect timeout');
  const recovered = range(resumed, cursor + 1, through + 2);
  const reference = range(a, cursor + 1, through + 2);
  assert.deepEqual(recovered.map(f => f.ball), reference.map(f => f.ball));
  assert.deepEqual(recovered.map(f => f.ball.seq),
    Array.from({ length: through + 2 - cursor }, (_, i) => cursor + 1 + i));
  const replay = recovered.filter(f => f.ball.seq <= through);
  assert(replay.length >= 3 && replay.every(f => f.commitObservedAtMs === undefined));
  assert(Number.isSafeInteger(recovered.at(-1).commitObservedAtMs));
  assert.deepEqual(errors, []);
  console.log(JSON.stringify({ cursor, replayed: replay.map(f => f.ball.seq),
    subsequent: recovered.slice(replay.length).map(f => f.ball.seq), matchesContinuousFan: true }));
  assert(maxMs < 1000, 'Local maximum exceeded latency target');
} finally {
  for (const fan of fans) if (!fan.closing) disconnect(fan);
}
