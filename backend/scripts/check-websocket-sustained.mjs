// Node 22+. Read-only diagnostic for Krikbuzz's demo feed.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { execFile, fork } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { setTimeout as pause } from 'node:timers/promises';
import { ballDigest, now, receiver } from './websocket-receiver.mjs';

const [endpoint = 'http://127.0.0.1:8080', secondsArg = '120', out = 'backend/target/ws-sustained.json', flag] = process.argv.slice(2);
const origin = new URL(endpoint);
const local = ['127.0.0.1', 'localhost', '[::1]'].includes(origin.hostname);
assert(!origin.username && !origin.password && origin.pathname === '/' && !origin.search && !origin.hash);
assert(local || origin.origin === 'https://krikbuzz.13-203-144-85.sslip.io');
const seconds = Number(secondsArg);
assert(Number.isInteger(seconds) && seconds >= 40 && seconds <= 1200);
assert(flag === undefined || (flag === '--inject-local-pause' && local));
assert(!fs.existsSync(out), 'Refusing to overwrite a trace');
const count = 50, split = 25, waveMs = local ? 30_000 : 180_000;
const exec = promisify(execFile);
const monitorPath = process.env.KFB_HOST_SAMPLES;
const ec2 = process.env.KFB_EC2_INSTANCE_ID;
if (!local) assert(monitorPath && ec2, 'Public runs require host samples and the existing EC2 instance ID');

const fans = new Map();
const seen = new Map();
const receipts = [];
const loops = [];
const clocks = [];
const probes = [];
const waves = [];
const injections = [];
const errors = [];
const resource = [];
const credits = [];
let stopReason, start, end, warmAt, endAt, last;
let lastHost;
let cpuStreak = 0, healthFailures = 0, slowStreak = 0, lastRiskSeq = 0;
let parent, child, finished = false, signal;
process.on('SIGINT', () => { signal = 'Interrupted'; });
process.on('SIGTERM', () => { signal = 'Terminated'; });

async function read(path) {
  const res = await fetch(new URL(path, origin), { cache: 'no-store', signal: AbortSignal.timeout(6000) });
  assert.equal(res.status, 200, path);
  return res;
}
async function health() {
  const response = await read('/api/health');
  assert.equal(await response.text(), '{"status":"ok"}');
}
async function score() {
  return (await (await read('/api/matches/demo/scoreboard')).json()).seq;
}
async function calibrate() {
  if (local) {
    clocks.push({ at: now(), low: -1, high: 1 });
    return;
  }
  let low = -Infinity, high = Infinity;
  for (let i = 0; i < 16; i++) {
    const before = now();
    const r = await read('/api/health');
    const after = now();
    const date = Date.parse(r.headers.get('date'));
    assert(Number.isFinite(date), 'Missing health Date');
    assert.equal(await r.text(), '{"status":"ok"}');
    low = Math.max(low, date - after);
    high = Math.min(high, date + 1000 - before);
    await pause(57 + 29 * (i % 4));
  }
  assert(high >= low, 'HTTPS clock probes disagree');
  clocks.push({ at: now(), low, high });
}
async function creditCheck() {
  const wall = new Date(), since = new Date(wall.getTime() - 35 * 60_000);
  const { stdout } = await exec(process.env.KFB_AWS_CLI || 'aws', [
    'cloudwatch', 'get-metric-statistics', '--namespace', 'AWS/EC2', '--metric-name', 'CPUCreditBalance',
    '--dimensions', 'Name=InstanceId,Value=' + ec2, '--period', '300', '--start-time', since.toISOString(),
    '--end-time', wall.toISOString(), '--statistics', 'Minimum', '--query',
    'sort_by(Datapoints,&Timestamp)[-1].[Timestamp,Minimum]', '--output', 'json', '--no-cli-pager',
  ], { timeout: 16000, windowsHide: true });
  const [stamp, balance] = JSON.parse(stdout);
  assert(wall - Date.parse(stamp) < 16 * 60_000 && balance > 24, 'Stale CPU credits or balance at/below 24');
  credits.push({ at: now(), stamp, balance });
}
function hostLog() {
  if (!monitorPath || !fs.existsSync(monitorPath)) return [];
  return fs.readFileSync(monitorPath, 'utf8').trim().split(/\r?\n/).flatMap(line => {
    try { return [JSON.parse(line.replace(/^\uFEFF/, ''))]; } catch { return []; }
  });
}
function hostCheck() {
  const sample = hostLog().filter(row => row.host_memory || row.error).at(-1);
  if (!sample) return false;
  assert(!sample.error, 'Host telemetry failed');
  assert(Math.abs(now() / 1000 - sample.t) < 95, 'Host telemetry is stale');
  if (sample.t === lastHost) return true;
  lastHost = sample.t;
  resource.push(sample);
  assert(sample.host_memory.MemAvailable >= 300, 'Host memory below 300 MiB');
  assert(sample.disk_free_mib >= 2048 && sample.disk_free_mib / sample.disk_total_mib >= .2, 'Disk pressure');
  for (const name of ['krickbuzz-app', 'krickbuzz-db', 'krickbuzz-edge']) {
    assert(sample.containers[name]?.mem_pct < 85, 'Container memory pressure or missing container');
  }
  cpuStreak = (sample.host_cpu_pct > 80 || sample.host_steal_pct > 25) ? cpuStreak + 1 : 0;
  assert(cpuStreak < 2, 'Sustained CPU pressure');
  return true;
}
function event(group, e) {
  try {
    if (e.type === 'loop') { loops.push({ group, ...e }); return; }
    if (e.type === 'injection') { injections.push({ group, ...e }); return; }
    if (e.type === 'error') { errors.push(group + ' client ' + e.client + ': ' + e.message); return; }
    const fan = fans.get(e.client);
    if (e.wave !== fan.wave || fan.due !== null) return;
    if (e.type === 'open') { fan.opened = e.at; return; }
    assert.equal(e.seq, fan.seq + 1, 'Coordinator observed sequence mismatch');
    fan.seq = e.seq;
    fan.last = Math.max(fan.last, e.at);
    last = Math.max(last, e.at);
    if (e.commit !== null) fan.ready = true;
    if (fan.reconnect && e.commit === null) fan.reconnect.replayed++;
    if (fan.reconnect && e.commit !== null) {
      assert(fan.reconnect.replayed >= 3, 'Reconnected before its fixed replay backlog arrived');
      fan.reconnect.firstLive = e.at;
      fan.reconnect = null;
    }
    const old = seen.get(e.seq);
    if (old) assert.equal(old.hash, e.hash, 'Different ball payloads for the same sequence');
    else seen.set(e.seq, { hash: e.hash, receipts: [] });
    const row = { group, client: e.client, wave: e.wave, seq: e.seq, receipt: e.at, commit: e.commit };
    seen.get(e.seq).receipts.push(row);
    receipts.push(row);
  } catch (error) {
    errors.push(error.message);
  }
}
function command(fan, type, payload = {}) {
  if (fan.id < split) {
    if (type === 'close') parent.close(fan.id);
    else parent.resume(fan.id, payload.cursor, payload.wave);
  } else child.send({ type, client: fan.id, ...payload });
}
function rotate(number) {
  const wave = { number, at: now(), members: [] };
  waves.push(wave);
  for (const f of fans.values()) {
    // Five clients from each process rotate together.
    if (Math.floor((f.id % split) / 5) !== (number - 1) % 5) continue;
    assert(f.ready && !f.reconnect && f.due === null, 'Previous reconnect did not complete');
    command(f, 'close');
    f.due = f.seq + 3;
    f.wave = number;
    f.ready = false;
    f.reconnect = { client: f.id, lostFrom: f.seq + 1, disconnected: now(), replayed: 0 };
    wave.members.push(f.reconnect);
  }
}
function tickReconnect() {
  const head = Math.max(...[...fans.values()].map(f => f.seq));
  for (const f of fans.values()) {
    if (f.due !== null && head >= f.due) {
      f.due = null;
      f.reconnect.dialed = now();
      command(f, 'resume', { cursor: f.seq, wave: f.wave });
    }
  }
}
function latencyBounds(t) {
  let i = clocks.findIndex(c => c.at >= t);
  if (i < 0) i = clocks.length - 1;
  const a = clocks[Math.max(0, i - 1)], b = clocks[i];
  return [Math.min(a.low, b.low), Math.max(a.high, b.high)];
}
function safety() {
  assert(!signal, signal);
  assert.deepEqual(errors, []);
  if (local) return;
  assert(now() - last <= 15000, 'No deliveries for 15 seconds');
  for (const f of fans.values()) {
    assert(now() - f.last < 20000, 'Client did not catch up within 20 seconds');
  }
  const seq = Math.max(...seen.keys(), 0) - 1;
  if (seq <= lastRiskSeq || !start || seq <= start) return;
  lastRiskSeq = seq;
  const live = (seen.get(seq)?.receipts || []).filter(x => x.commit !== null);
  const lowerEdge = clocks.at(-1).low;
  const delays = live.map(r => r.receipt - r.commit + lowerEdge);
  if (!delays.length) return;
  assert(Math.max(...delays) <= 5000, 'A live receipt exceeded five seconds even at the lower clock bound');
  const fraction = delays.filter(ms => ms > 1000).length / delays.length;
  slowStreak = fraction >= .2 ? slowStreak + 1 : 0;
  assert(slowStreak < 2, 'At least 20% of live receipts exceeded one second on successive sampled balls');
}

try {
  if (!local) {
    const timeout = now() + 35000;
    while (!hostCheck()) { assert(now() < timeout, 'No initial telemetry'); await pause(250); }
    await creditCheck();
  }
  await calibrate();
  const cursor = await score();
  last = now();
  for (let id = 0; id < count; id++) fans.set(id, { id, seq: cursor, wave: 0, due: null, last, ready: false });
  child = fork(fileURLToPath(new URL('./websocket-receiver.mjs', import.meta.url)), [], { stdio: ['ignore', 'ignore', 'inherit', 'ipc'] });
  child.on('message', e => event('independent', e));
  child.on('error', err => errors.push(err.message));
  child.on('exit', code => { if (!finished) errors.push('Independent receiver exited ' + code); });
  child.send({ type: 'start', options: { origin: origin.origin, first: split, count: split, cursor, injectPause: !!flag } });
  parent = receiver({ origin: origin.origin, first: 0, count: split, cursor }, e => event('driver', e));
  const warmDeadline = now() + 45000;
  while (![...fans.values()].every(f => f.ready)) {
    safety();
    assert(now() < warmDeadline, '50 clients could not warm up');
    await pause(40);
  }
  // Include any frame another process has already recorded ahead of this cursor in the final reconciliation.
  start = Math.min(...[...fans.values()].map(f => f.seq));
  warmAt = now();
  console.log('Diagnostic started at seq ' + start + ' with two 25-client processes');
  let wave = 1, nextHealth = now(), nextClock = now() + 120000, nextCredit = now() + 300000;
  let nextHost = 0, nextProgress = now() + 60000;
  while (now() - warmAt < seconds * 1000) {
    safety();
    if (!local && now() > nextHost) {
      assert(hostCheck(), 'Host telemetry missing');
      nextHost = now() + 1000;
    }
    if (now() - warmAt >= wave * waveMs && wave * waveMs + 18_000 < seconds * 1000) rotate(wave++);
    tickReconnect();
    if (now() >= nextHealth) {
      nextHealth = now() + 15000;
      try { await health(); probes.push({ at: now(), ok: true }); healthFailures = 0; }
      catch { probes.push({ at: now(), ok: false }); assert(++healthFailures < 2, 'Public health failed twice'); }
    }
    if (!local && now() >= nextClock) { nextClock = now() + 120000; await calibrate(); }
    if (!local && now() >= nextCredit) { nextCredit = now() + 300000; await creditCheck(); }
    if (now() >= nextProgress) {
      console.log(JSON.stringify({ elapsedSeconds: Math.round((now() - warmAt) / 1000), observedReceipts: receipts.length, waves: waves.length }));
      nextProgress = now() + 60000;
    }
    await pause(100);
  }
  safety();
  assert(waves.every(w => w.members.every(m => m.firstLive)), 'A reconnect wave did not return to live');
  endAt = now();
  end = Math.min(...[...fans.values()].map(f => f.seq));
  finished = true;
  parent.stop();
  if (child.connected) child.send({ type: 'stop' });
  const { balls } = await (await read('/api/matches/demo/balls?since=' + start)).json();
  const rows = balls.filter(b => b.seq <= end);
  assert.equal(rows.length, end - start, 'Persisted range length mismatch');
  for (const b of rows) {
    const s = seen.get(b.seq);
    assert.equal(s?.hash, ballDigest(b), 'WebSocket content does not match persisted row');
    assert.equal(s.receipts.length, count, 'Wrong receipt count in verified common range');
  }
  await health();
  if (!local) { await calibrate(); await creditCheck(); }
} catch (error) {
  stopReason = error.message;
  process.exitCode = 1;
  console.error('Stopped safely:', stopReason);
} finally {
  finished = true;
  parent?.stop();
  if (child?.connected) child.send({ type: 'stop' });
  if (child && child.exitCode === null) {
    for (let i = 0; i < 20 && child.exitCode === null; i++) await pause(50);
    if (child.exitCode === null) child.kill();
  }
  const observed = receipts.filter(r => start !== undefined && r.seq > start && (end === undefined || r.seq <= end));
  for (const r of observed) if (r.commit !== null) {
    const [lo, hi] = latencyBounds(r.receipt);
    r.lowMs = Math.round(r.receipt - r.commit + lo);
    r.highMs = Math.round(r.receipt - r.commit + hi);
  }
  const hostLines = hostLog();
  const trace = { target: origin.origin, status: stopReason ? 'stopped' : 'completed', stopReason,
    seconds: warmAt ? Math.round(((endAt ?? now()) - warmAt) / 1000) : 0,
    verified: end === undefined || stopReason ? null : { from: start + 1, through: end, deliveries: (end - start) * count },
    errors, receipts: observed, loops, clocks, probes, waves, injections, resource, credits,
    witness: hostLines.filter(r => r.witness).map(r => r.witness),
    witnessErrors: hostLines.filter(r => r.witnessError).map(r => r.witnessError) };
  fs.writeFileSync(out, JSON.stringify(trace));
  console.log(JSON.stringify({ status: trace.status, seconds: trace.seconds, verified: trace.verified,
    live: observed.filter(r => r.commit !== null).length, replay: observed.filter(r => r.commit === null).length,
    successfulReconnects: waves.flatMap(w => w.members).filter(m => 'firstLive' in m).length }));
}
