import assert from 'node:assert/strict';
import fs from 'node:fs';

const [file] = process.argv.slice(2);
assert(file, 'Pass the JSON trace path');
const t = JSON.parse(fs.readFileSync(file, 'utf8'));
const live = t.receipts.filter(r => r.commit !== null);
const replay = t.receipts.length - live.length;
const slow = live.filter(r => r.lowMs > 1000);
const enough = live.filter(r => r.highMs > 1000);
const round = n => Math.round(n * 10) / 10;
function stats(numbers) {
  if (!numbers.length) return null;
  const values = [...numbers].sort((a, b) => a - b);
  return { count: values.length, p95: round(values[Math.ceil(values.length * .95) - 1]), max: round(values.at(-1)) };
}
function group(items, key) {
  const result = new Map();
  for (const x of items) {
    const k = key(x);
    if (!result.has(k)) result.set(k, []);
    result.get(k).push(x);
  }
  return result;
}
const mid = r => (r.lowMs + r.highMs) / 2;
const allBySeq = group(live, r => r.seq);
const witness = new Map((t.witness || []).map(r => [r.seq, r.latencyMs]));
const bySeq = [...group(slow, r => r.seq)].map(([seq, rows]) => {
  const combined = allBySeq.get(seq);
  const before = Math.min(...combined.map(r => r.receipt));
  const nearestWave = t.waves.filter(w => w.at <= before).at(-1)?.number ?? 0;
  const cohorts = {};
  for (const name of ['driver', 'independent']) {
    const receipts = combined.filter(r => r.group === name);
    const bad = rows.filter(r => r.group === name);
    const overlapping = t.loops.filter(l => l.group === name &&
      bad.some(r => l.from <= r.receipt && l.to >= r.receipt - r.highMs));
    cohorts[name] = { receipts: receipts.length, slow: bad.length, clockUpperMax: receipts.length ?
      Math.max(...receipts.map(r => r.highMs)) : null, maxLoopMs: overlapping.length ?
      round(Math.max(...overlapping.map(l => l.max))) : null };
  }
  return { seq, nearestWave, cohorts, witnessMs: witness.get(seq) ?? null,
    slowClients: rows.map(r => r.client).sort((a, b) => a - b) };
});
const countGroup = (items, fn) => [...group(items, fn)].map(([key, rows]) => ({ key, count: rows.length }));
const groups = Object.fromEntries([...group(live, r => r.group)].map(([name, rows]) => [name, {
  midpointLatencyMs: stats(rows.map(mid)), conservativeMaxMs: Math.max(...rows.map(r => r.highMs)),
  eventLoopMs: stats(t.loops.filter(l => l.group === name).map(l => l.max)),
}]));
const breakdown = {
  status: t.status, stopReason: t.stopReason, seconds: t.seconds, verified: t.verified,
  live: live.length, replay, midpointLatencyMs: stats(live.map(mid)),
  conservativeMaxMs: live.length ? Math.max(...live.map(r => r.highMs)) : null,
  aboveOneSecondEvenAtLowerBound: slow.length, aboveOneSecondAtUpperBound: enough.length,
  slowBySequence: bySeq, slowByClient: countGroup(slow, r => r.group + '/' + r.client),
  slowByReconnectWave: countGroup(slow, r => r.wave),
  groups, clockBoundsMs: [round(Math.min(...t.clocks.map(c => c.low))), round(Math.max(...t.clocks.map(c => c.high)))],
  maxClockHalfWidthMs: round(Math.max(...t.clocks.map(c => (c.high - c.low) / 2))),
  reconnects: t.waves.flatMap(w => w.members).filter(m => m.firstLive).length,
  hostSamples: t.resource.length, availableMemMinMiB: t.resource.length ? Math.min(...t.resource.map(r => r.host_memory.MemAvailable)) : null,
  credits: t.credits.map(c => c.balance), failedHealth: t.probes.filter(p => !p.ok).length,
  injectedPauses: t.injections,
  witness: stats([...witness].filter(([seq]) => allBySeq.has(seq)).map(([, ms]) => ms)),
  witnessErrors: t.witnessErrors,
};
console.log(JSON.stringify(breakdown, null, 2));
