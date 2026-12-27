import { afterEach, describe, expect, it, vi } from 'vitest'
import { api } from '../src/api'
import { appendBall, DISPLAY_LIMIT, fromSnapshot, HISTORY_WINDOW, nextTarget } from '../src/feed'
import { LiveMatch } from '../src/live'
import { readScorecard, saveScorecard } from '../src/scorecardCache'
import type { Frame } from '../src/types'
import { ball, match, message, score } from './fixtures'

const cursor = score.seq
const head = () => fromSnapshot(score, [ball(cursor)])

describe('score snapshots', () => {
  it('filters deliveries committed after the snapshot without double counting', () => {
    const feed = fromSnapshot(score, [ball(cursor), ball(cursor), ball(cursor + 1)])
    expect(feed.score).toEqual(score)
    expect(feed.balls.map(b => b.seq)).toEqual([cursor])
    expect(appendBall(feed, ball(cursor))).toBe(feed)
  })

  it('counts wides, no-balls and byes without advancing an illegal ball', () => {
    const wide = appendBall(head(), ball(cursor + 1, { bat_runs: 0, wide_runs: 2, is_legal: false }))
    const noBall = appendBall(wide, ball(cursor + 2, { bat_runs: 4, no_ball_runs: 1, is_legal: false }))
    expect(noBall.score).toMatchObject({ runs: 49, overs: '4.3', legal_balls: 27, run_rate: 10.89 })
    const bye = appendBall(noBall, ball(cursor + 3, { bat_runs: 0, leg_bye_runs: 2 }))
    expect(bye.score).toMatchObject({ runs: 51, overs: '4.4', legal_balls: 28, run_rate: 10.93 })
  })

  it('locks on the first wide and rolls over overs, innings and cycles', () => {
    const atEnd = fromSnapshot({ ...score, legal_balls: 29 }, [ball(cursor, { ball_no: 5 })])
    const sixth = appendBall(atEnd, ball(cursor + 1, { ball_no: 6 }))
    expect(sixth.score.overs).toBe('5.0')
    expect(nextTarget(sixth)).toEqual({ cycle: 11, innings: 1, over: 5 })
    const wide = appendBall(sixth, ball(cursor + 2, { over_no: 5, is_legal: false, wide_runs: 1, bat_runs: 0 }))
    expect(nextTarget(wide)?.over).toBe(6)
    const end = fromSnapshot({ ...wide.score, wickets: 10 }, wide.balls)
    expect(nextTarget(end)).toEqual({ cycle: 11, innings: 2, over: 0 })
    const chase = appendBall(end, ball(cursor + 3, { innings: 2, over_no: 0, bat_runs: 0, is_wicket: true }))
    expect(chase.score).toMatchObject({ runs: 0, wickets: 1, overs: '0.1' })
    expect(chase.firstInningsRuns).toBe(44)
    expect(nextTarget({ ...chase, firstInningsRuns: 0, score: { ...chase.score, runs: 1 } }))
      .toEqual({ cycle: 12, innings: 1, over: 0 })
    const next = appendBall(chase, ball(cursor + 4, { demo_cycle: 12, over_no: 0 }))
    expect(next.score).toMatchObject({ runs: 1, wickets: 0, overs: '0.1', demo_cycle: 12 })
    expect(next.firstInningsRuns).toBeNull()
  })
})

class Socket {
  readyState = 1
  onopen = () => {}
  onmessage = (_event: { data: string }) => {}
  onclose = () => {}
  close() { this.readyState = 3; this.onclose() }
  send(frame: Frame) { this.onmessage({ data: JSON.stringify(frame) }) }
  delivery(seq: number) { this.send({ ...ball(seq), type: 'ball' }) }
}
const unmount: (() => void)[] = []
afterEach(() => {
  unmount.splice(0).forEach(stop => stop())
  vi.useRealTimers()
  localStorage.clear()
})

async function setup() {
  vi.useFakeTimers()
  const backend = {
    ...api,
    matches: vi.fn(async () => [match]),
    score: vi.fn(async () => score),
    balls: vi.fn(async () => ({ balls: [ball(cursor), ball(cursor + 1)] })),
    leaders: vi.fn(async () => []),
    chat: vi.fn(async () => ({ messages: [message] })),
    commentary: vi.fn(async () => ({ enabled: false, commentary: [] })),
  }
  const sockets: Socket[] = []
  const connect = vi.fn((_since: number) => {
    const socket = new Socket()
    sockets.push(socket)
    return socket as unknown as WebSocket
  })
  const stream = new LiveMatch(backend, connect)
  unmount.push(stream.start())
  await vi.advanceTimersByTimeAsync(0)
  sockets[0].onopen()
  await vi.advanceTimersByTimeAsync(0)
  return { backend, sockets, connect, stream }
}

describe('live delivery and replay', () => {
  it('requests bounded history, ignores duplicates and drains gaps in sequence', async () => {
    const { backend, sockets: [s], connect, stream } = await setup()
    expect(backend.balls).toHaveBeenCalledWith(cursor - HISTORY_WINDOW)
    expect(connect).toHaveBeenCalledWith(cursor)
    s.delivery(cursor + 2)
    expect(stream.get().connection).toBe('catching-up')
    expect(stream.get().feed?.score.seq).toBe(cursor)
    s.delivery(cursor + 1)
    s.delivery(cursor + 1)
    s.delivery(cursor + 2)
    expect(stream.get().feed?.score.runs).toBe(44)
    expect(stream.get().feed?.balls.map(b => b.seq)).toEqual([cursor + 2, cursor + 1, cursor])
    expect(stream.get().connection).toBe('live')
  })

  it('reconnects from last applied seq, waits for replay and refreshes side data', async () => {
    const { backend, sockets, connect, stream } = await setup()
    sockets[0].delivery(cursor + 1)
    sockets[0].close()
    expect(stream.get().connection).toBe('reconnecting')
    backend.score.mockResolvedValue({ ...score, seq: cursor + 4, runs: 46, legal_balls: 31, overs: '5.1' })
    await vi.advanceTimersByTimeAsync(1000)
    expect(connect).toHaveBeenLastCalledWith(cursor + 1)
    sockets[1].onopen()
    await vi.advanceTimersByTimeAsync(0)
    sockets[0].delivery(cursor + 2)
    expect(stream.get().feed?.score.seq).toBe(cursor + 1)
    for (const n of [2, 3, 3]) sockets[1].delivery(cursor + n)
    expect(stream.get().connection).toBe('catching-up')
    sockets[1].delivery(cursor + 4)
    expect(stream.get().connection).toBe('live')
    expect(backend.chat).toHaveBeenCalledTimes(2)
    expect(backend.leaders).toHaveBeenCalledTimes(2)
    expect(backend.balls).toHaveBeenCalledTimes(1)
    expect(stream.get().feed?.score.runs).toBe(46)
  })

  it('keeps chat, leaderboard, foreign matches and commentary off the ball cursor', async () => {
    const { backend, sockets: [s], stream } = await setup()
    s.send({ ...ball(cursor + 1), match_id: 'other', type: 'ball' })
    s.send({ type: 'commentary', match_id: 'demo', seq: cursor, line: 'Batter 2 adds 1 run.' })
    s.send(message)
    s.send({ ...message, id: 5 })
    s.send({ type: 'leaderboard', match_id: 'demo', after_seq: cursor })
    expect(backend.leaders).toHaveBeenCalledTimes(2)
    expect(stream.get().messages).toHaveLength(2)
    expect(stream.get().commentary[cursor].line).toContain('Batter 2')
    expect(stream.get().feed?.score.seq).toBe(cursor)
  })

  it('reconnects on a persistent gap without skipping the missing ball', async () => {
    const { sockets, connect } = await setup()
    sockets[0].delivery(cursor + 2)
    await vi.advanceTimersByTimeAsync(3100)
    expect(connect).toHaveBeenCalledTimes(2)
    expect(connect).toHaveBeenLastCalledWith(cursor)
  })

  it('rebases after a long offline period without requesting an unbounded replay', async () => {
    const { backend, connect } = await setup()
    window.dispatchEvent(new Event('offline'))
    const last = cursor + 3_000_000
    backend.score.mockResolvedValue({ ...score, seq: last })
    backend.balls.mockResolvedValue({ balls: [ball(last)] })
    await vi.advanceTimersByTimeAsync(75000)
    window.dispatchEvent(new Event('online'))
    await vi.advanceTimersByTimeAsync(0)
    expect(connect).toHaveBeenLastCalledWith(last)
    expect(backend.balls).toHaveBeenLastCalledWith(last - HISTORY_WINDOW)
  })

  it('replays after an offline reload from the saved cursor and deduplicates the catch-up', async () => {
    const { backend, connect, sockets } = await setup()
    unmount.splice(0).forEach(stop => stop())
    const savedAt = readScorecard('demo')?.savedAt
    const online = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false)
    const reloaded = new LiveMatch(backend, connect)
    unmount.push(reloaded.start())
    expect(reloaded.get()).toMatchObject({ connection: 'offline', scoreUpdatedAt: savedAt, feed: { score } })
    expect(connect).toHaveBeenCalledTimes(1)

    backend.score.mockResolvedValue({ ...score, seq: cursor + 3, runs: 45 })
    online.mockReturnValue(true)
    window.dispatchEvent(new Event('online'))
    expect(connect).toHaveBeenLastCalledWith(cursor)
    sockets[1].onopen()
    await vi.advanceTimersByTimeAsync(0)
    for (const seq of [cursor + 2, cursor + 1, cursor + 2]) sockets[1].delivery(seq)
    expect(reloaded.get().connection).toBe('catching-up')
    sockets[1].delivery(cursor + 3)
    expect(reloaded.get().connection).toBe('live')
    expect(reloaded.get().feed?.balls.map(b => b.seq)).toEqual([cursor + 3, cursor + 2, cursor + 1, cursor])
  })

  it('refreshes a saved scorecard with a bounded REST pair and retains it if a later read fails', async () => {
    const { backend, sockets: [socket], stream } = await setup()
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible')
    const newScore = { ...score, seq: cursor + 1 }
    backend.score.mockResolvedValue(newScore)
    vi.setSystemTime(Date.now() + 120_000)
    socket.delivery(cursor + 1)
    await vi.advanceTimersByTimeAsync(0)
    expect(backend.balls).toHaveBeenLastCalledWith(newScore.seq - DISPLAY_LIMIT)
    const persisted = readScorecard('demo')
    expect(persisted?.feed.score).toEqual(newScore)

    vi.setSystemTime(Date.now() + 120_000)
    backend.balls.mockRejectedValueOnce(new Error('offline'))
    socket.delivery(cursor + 2)
    await vi.advanceTimersByTimeAsync(0)
    expect(readScorecard('demo')).toEqual(persisted)
    expect(stream.get().feed?.score.seq).toBe(cursor + 2)
  })
})

describe('public scorecard storage', () => {
  it('projects known public fields, bounds history and rejects corrupt storage', () => {
    const privateFields = { email: 'example@example.invalid', token: 'do-not-persist', messages: ['private'] }
    const newMatch = { ...match, ...privateFields }
    const feed = {
      score: { ...score, ...privateFields },
      balls: Array.from({ length: 70 }, (_, index) => ({ ...ball(cursor - index), ...privateFields })),
      firstInningsRuns: null, ...privateFields,
    }
    saveScorecard(newMatch, feed, Date.now())
    expect(readScorecard('demo')?.feed.balls).toHaveLength(DISPLAY_LIMIT)
    expect(readScorecard('other')).toBeNull()
    const key = localStorage.key(0)!
    expect(localStorage.getItem(key)).not.toMatch(/example@example|do-not-persist|messages/)
    localStorage.setItem(key, '{"version":1}')
    expect(readScorecard('demo')).toBeNull()
  })
})
