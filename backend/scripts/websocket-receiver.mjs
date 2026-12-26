import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { monitorEventLoopDelay, performance } from 'node:perf_hooks';

export const now = () => performance.timeOrigin + performance.now();
export function ballDigest(ball) {
  const keys = Object.keys(ball).sort();
  return createHash('sha256').update(JSON.stringify(keys.map(key => [key, ball[key]]))).digest('hex');
}

export function receiver({ origin, first, count, cursor, injectPause }, emit) {
  const sockets = new Map();
  const eventLoop = monitorEventLoopDelay({ resolution: 10 });
  let intervalStart = now();
  let stopped = false;
  let injected = false;
  let injection;
  eventLoop.enable();
  const interval = setInterval(() => {
    const end = now();
    emit({ type: 'loop', from: intervalStart, to: end, max: eventLoop.max / 1e6,
      p95: eventLoop.percentile(95) / 1e6, timerOverrun: Math.max(0, end - intervalStart - 1000) });
    eventLoop.reset();
    intervalStart = end;
  }, 1000);

  function open(client, since, wave) {
    const wsUrl = new URL('/ws', origin);
    wsUrl.protocol = wsUrl.protocol === 'https:' ? 'wss:' : 'ws:';
    wsUrl.searchParams.set('matchId', 'demo');
    wsUrl.searchParams.set('since', since);
    const socket = new WebSocket(wsUrl);
    const state = { socket, cursor: since, closing: false };
    sockets.set(client, state);
    socket.onopen = () => emit({ type: 'open', client, wave, at: now() });
    socket.onmessage = ({ data }) => {
      const at = now();
      if (state.closing || stopped) return;
      try {
        const { type, commitObservedAtMs, ...ball } = JSON.parse(data);
        if (type !== 'ball') return;
        assert.equal(ball.match_id, 'demo', 'Wrong match');
        assert.equal(ball.seq, state.cursor + 1, 'Gap, duplicate or out-of-order delivery');
        assert.equal(typeof ball.automated_commentary, 'string', 'Missing automated commentary');
        assert(commitObservedAtMs === undefined || Number.isSafeInteger(commitObservedAtMs), 'Invalid commit timestamp');
        state.cursor = ball.seq;
        emit({ type: 'ball', client, wave, at, seq: ball.seq, commit: commitObservedAtMs ?? null, hash: ballDigest(ball) });
        // Optional local control. Block just this process across the next simulator tick.
        if (injectPause && !injected && commitObservedAtMs !== undefined) {
          injected = true;
          injection = setTimeout(() => {
            const begin = now();
            while (now() - begin < 2000) { /* intentional local diagnostic control */ }
            emit({ type: 'injection', from: begin, to: now() });
          }, 2000);
        }
      } catch (error) {
        emit({ type: 'error', client, wave, message: error.message });
      }
    };
    socket.onerror = () => { if (!state.closing && !stopped) emit({ type: 'error', client, wave, message: 'WebSocket transport error' }); };
    socket.onclose = ({ code }) => {
      if (!state.closing && !stopped) emit({ type: 'error', client, wave, message: 'Unexpected WebSocket close ' + code });
    };
  }

  function close(client) {
    const state = sockets.get(client);
    if (state) {
      state.closing = true;
      state.socket.close(1000);
      sockets.delete(client);
    }
  }

  for (let i = first; i < first + count; i++) open(i, cursor, 0);
  return {
    close,
    resume: open,
    stop() {
      stopped = true;
      clearInterval(interval);
      clearTimeout(injection);
      eventLoop.disable();
      for (const client of sockets.keys()) close(client);
    }
  };
}

if (process.send) {
  let active;
  process.on('message', ({ type, options, client, cursor, wave }) => {
    if (type === 'start') active = receiver(options, event => process.send(event));
    if (type === 'close') active.close(client);
    if (type === 'resume') active.resume(client, cursor, wave);
    if (type === 'stop') {
      active?.stop();
      process.disconnect();
    }
  });
  process.on('disconnect', () => active?.stop());
}
