// Node 22+. Reads only the demo match. Default target is a local Java backend.
import assert from 'node:assert/strict';
import { monitorEventLoopDelay, performance } from 'node:perf_hooks';
import { setTimeout as pause } from 'node:timers/promises';

const [address = 'http://127.0.0.1:8080', repetitions = '3'] = process.argv.slice(2);
const origin = new URL(address);
assert(['http:', 'https:'].includes(origin.protocol));
assert(!origin.username && !origin.password && origin.pathname === '/' && !origin.search && !origin.hash);
const local = ['127.0.0.1', 'localhost', '[::1]'].includes(origin.hostname);
assert(local || origin.protocol === 'https:', 'Use HTTPS for a public target');
const runs = Number(repetitions);
assert(Number.isInteger(runs) && runs >= 1 && runs <= 5);
const clients = 50;
const prefixSize = 3;
const sampleSize = 3;

function clockMs() {
  return performance.timeOrigin + performance.now();
}

async function request(path) {
  const response = await fetch(new URL(path, origin), { signal: AbortSignal.timeout(5000), cache: 'no-store' });
  assert.equal(response.status, 200, path);
  return response;
}

async function score() {
  return (await request('/api/matches/demo/scoreboard')).json();
}

async function publicClockBounds() {
  const samples = [];
  // The Date header has one-second resolution. Multiple probes at different
  // points in a second bound server-minus-client offset without assuming symmetric RTT.
  for (let i = 0; i < 20; i++) {
    const before = clockMs();
    const response = await request('/api/health');
    const after = clockMs();
    const date = Date.parse(response.headers.get('date'));
    assert(Number.isFinite(date), 'Missing public clock observation');
    samples.push({ low: date - after, high: date + 1000 - before, rtt: after - before });
    await response.arrayBuffer();
    await pause(39 + (i % 4) * 31);
  }
  const low = Math.max(...samples.map(s => s.low));
  const high = Math.min(...samples.map(s => s.high));
  assert(high >= low, 'Public clock probes disagree');
  return { low, high, minRttMs: Math.round(Math.min(...samples.map(s => s.rtt))) };
}

function connect(cursor, errors) {
  const url = new URL('/ws', origin);
  url.protocol = local && origin.protocol === 'http:' ? 'ws:' : 'wss:';
  url.searchParams.set('matchId', 'demo');
  url.searchParams.set('since', cursor);
  const dial = performance.now();
  const socket = new WebSocket(url);
  const fan = { dial, socket, upgraded: null, frames: [], closed: false };
  socket.onopen = () => { fan.upgraded = performance.now(); };
  socket.onmessage = ({ data }) => {
    const at = performance.now();
    try {
      const { type, commitObservedAtMs, ...ball } = JSON.parse(data);
      if (type !== 'ball') return;
      assert.equal(ball.match_id, 'demo');
      assert.equal(ball.seq, (fan.frames.at(-1)?.ball.seq ?? cursor) + 1, 'Gap, duplicate or out-of-order frame');
      if (commitObservedAtMs !== undefined) assert(Number.isSafeInteger(commitObservedAtMs));
      fan.frames.push({ at, commitObservedAtMs, ball });
    } catch (error) {
      errors.push(error.message);
    }
  };
  socket.onerror = () => errors.push('WebSocket transport error');
  socket.onclose = ({ code }) => { if (!fan.closed) errors.push('Unexpected WebSocket close ' + code); };
  return fan;
}

function close(fan) {
  if (!fan.closed) {
    fan.closed = true;
    fan.socket.close(1000);
  }
}

async function until(predicate, errors, ms, reason) {
  const end = performance.now() + ms;
  while (!predicate()) {
    assert.deepEqual(errors, []);
    assert(performance.now() < end, reason);
    await pause(20);
  }
  assert.deepEqual(errors, []);
}

function stats(values) {
  if (!values.length) return null;
  const ordered = [...values].sort((a, b) => a - b);
  const round = n => Math.round(n * 10) / 10;
  const percentile = p => ordered[Math.ceil(p * ordered.length) - 1];
  return { n: ordered.length, p50: round(percentile(.5)), p95: round(percentile(.95)), max: round(ordered.at(-1)) };
}

async function burst(number, offsetBefore) {
  const errors = [];
  const fans = [];
  const eventLoop = monitorEventLoopDelay({ resolution: 10 });
  eventLoop.enable();
  try {
    // Time the burst just after a commit to minimize new commits before replay.
    // Production keeps ticking, so replay growth is measured instead of suppressed.
    const tip = (await score()).seq;
    const witness = connect(tip, errors);
    fans.push(witness);
    await until(() => witness.frames.some(f => f.commitObservedAtMs !== undefined), errors, 15000, 'No fresh simulator tick');
    const anchor = witness.frames.find(f => f.commitObservedAtMs !== undefined).ball.seq;
    assert(anchor >= prefixSize);
    close(witness);
    const start = performance.now();
    const group = Array.from({ length: clients }, () => connect(anchor - prefixSize, errors));
    fans.push(...group);
    const launchSpreadMs = performance.now() - start;
    await until(() => group.every(fan => fan.upgraded !== null && fan.frames.length >= prefixSize),
      errors, 45000, 'Upgrade or fixed three-ball replay timed out');
    const liveSince = (await score()).seq;
    const liveThrough = liveSince + sampleSize;
    await until(() => group.every(f => f.frames.at(-1)?.ball.seq >= liveThrough),
      errors, 35000, 'Live sample timed out');
    group.forEach(close);
    const sample = (await (await request('/api/matches/demo/balls?since=' + (anchor - prefixSize))).json()).balls;
    const persisted = new Map(sample.map(ball => [ball.seq, ball]));
    const upgrade = [];
    const replay = [];
    const exact = [];
    const burstLive = [];
    const steadyLive = [];
    const extraReplay = [];
    for (const fan of group) {
      upgrade.push(fan.upgraded - fan.dial);
      const first = fan.frames.slice(0, prefixSize);
      assert.deepEqual(first.map(f => f.ball.seq), [anchor - 2, anchor - 1, anchor]);
      assert(first.every(f => f.commitObservedAtMs === undefined), 'An already committed prefix was labeled live');
      const replayMs = first.at(-1).at - fan.upgraded;
      assert(replayMs >= 0);
      replay.push(replayMs);
      const frames = fan.frames.filter(f => f.ball.seq <= liveThrough);
      assert.equal(frames.length, liveThrough - (anchor - prefixSize));
      const replays = frames.filter(f => f.commitObservedAtMs === undefined).length;
      extraReplay.push(replays - prefixSize);
      // A client whose replay grows beyond three is still in the prefix metric,
      // but excluded from the separate exact-three subset.
      if (replays === prefixSize) exact.push(replayMs);
      for (const f of frames) {
        assert.deepEqual(f.ball, persisted.get(f.ball.seq));
        assert.equal(typeof f.ball.automated_commentary, 'string');
        if (f.ball.seq > liveSince) {
          assert(Number.isSafeInteger(f.commitObservedAtMs), 'Steady sample was not delivered live');
        }
        if (f.commitObservedAtMs === undefined) continue;
        const latency = performance.timeOrigin + f.at - f.commitObservedAtMs;
        (f.ball.seq <= liveSince ? burstLive : steadyLive).push(latency);
      }
    }
    assert.equal(steadyLive.length, clients * sampleSize);
    const offsetAfter = local ? offsetBefore : await publicClockBounds();
    const low = Math.min(offsetBefore.low, offsetAfter.low);
    const high = Math.max(offsetBefore.high, offsetAfter.high);
    const midpoint = (low + high) / 2;
    function liveStats(values) {
      if (!values.length) return null;
      return { ...stats(values.map(n => n + midpoint)), conservativeMax: Math.ceil(Math.max(...values) + high) };
    }
    console.log(JSON.stringify({
      burst: number, target: origin.origin, clients, prefixThrough: anchor, sampledLive: [liveSince + 1, liveThrough],
      launchSpreadMs: Math.round(launchSpreadMs * 10) / 10, dialToUpgradeMs: stats(upgrade),
      upgradeToThirdReplayMs: stats(replay), strictThreeOnlyMs: stats(exact),
      clientsWithReplayGrowth: extraReplay.filter(n => n > 0).length, maxExtraReplay: Math.max(...extraReplay),
      earlyLiveCommitToReceiptMs: liveStats(burstLive), steadyLiveCommitToReceiptMs: liveStats(steadyLive),
      offsetBoundsMs: [Math.floor(low), Math.ceil(high)], clockProbeMinRttMs: offsetAfter.minRttMs,
      eventLoopP95Ms: Math.round(eventLoop.percentile(95) / 1e5) / 10,
      eventLoopMaxMs: Math.round(eventLoop.max / 1e5) / 10,
      gaps: 0, duplicates: 0, outOfOrder: 0,
    }));
  } finally {
    fans.forEach(close);
    eventLoop.disable();
  }
}

for (let i = 1; i <= runs; i++) {
  await burst(i, local ? { low: -1, high: 1 } : await publicClockBounds());
}
