import type { Ball, Score, Target } from './types'

// Enough for a typical two-innings T20 cycle, including extras. The DOM only
// receives the newest 48 deliveries. A feed can never grow with match age.
export const HISTORY_WINDOW = 300
export const DISPLAY_LIMIT = 48

export interface Feed {
  score: Score
  balls: Ball[]
  firstInningsRuns: number | null
}

export function runsOn(ball: Ball) {
  return ball.bat_runs + ball.wide_runs + ball.no_ball_runs + ball.bye_runs + ball.leg_bye_runs
}

export function fromSnapshot(score: Score, history: Ball[]): Feed {
  // History is display context. Events committed between the two reads arrive
  // again in socket replay and must not advance the snapshot cursor here.
  const bySeq = new Map<number, Ball>()
  for (const ball of history) {
    if (ball.match_id === score.match_id && ball.seq <= score.seq) bySeq.set(ball.seq, ball)
  }
  const sorted = [...bySeq.values()].sort((a, b) => b.seq - a.seq)
  if (score.seq > 0 && sorted[0]?.seq !== score.seq) throw new Error('Incomplete score history')
  const hasStart = sorted.some(b => b.seq === 1 || b.demo_cycle < score.demo_cycle)
  const firstInningsRuns = score.innings === 2 && hasStart
    ? sorted.reduce((sum, b) => b.demo_cycle === score.demo_cycle && b.innings === 1 ? sum + runsOn(b) : sum, 0)
    : null
  return { score, balls: sorted.slice(0, DISPLAY_LIMIT), firstInningsRuns }
}

export function appendBall(feed: Feed, ball: Ball): Feed {
  const previous = feed.score
  if (ball.match_id !== previous.match_id || ball.seq !== previous.seq + 1) return feed
  const newCycle = previous.demo_cycle !== ball.demo_cycle
  const newInnings = newCycle || previous.innings !== ball.innings
  const runs = (newInnings ? 0 : previous.runs) + runsOn(ball)
  const legal = (newInnings ? 0 : previous.legal_balls) + Number(ball.is_legal)
  const score: Score = {
    match_id: previous.match_id, seq: ball.seq, demo_cycle: ball.demo_cycle,
    innings: ball.innings, runs, wickets: (newInnings ? 0 : previous.wickets) + Number(ball.is_wicket),
    legal_balls: legal, overs: Math.floor(legal / 6) + '.' + (legal % 6),
    run_rate: legal ? Math.round(runs * 600 / legal) / 100 : 0,
  }
  return {
    score,
    balls: [ball, ...feed.balls.slice(0, DISPLAY_LIMIT - 1)],
    firstInningsRuns: newCycle ? null : newInnings ? previous.runs : feed.firstInningsRuns,
  }
}

export function nextTarget({ score: s, balls, firstInningsRuns }: Feed): Target | null {
  const last = balls[0]
  if (!last) return null
  const ended = s.wickets >= 10 || s.legal_balls >= 120 ||
    (s.innings === 2 && firstInningsRuns !== null && s.runs > firstInningsRuns)
  // A persisted wide/no-ball starts the over even when legal_balls is zero.
  if (!ended && last.over_no < 19) {
    return { cycle: s.demo_cycle, innings: s.innings, over: last.over_no + 1 }
  }
  return s.innings === 1
    ? { cycle: s.demo_cycle, innings: 2, over: 0 }
    : { cycle: s.demo_cycle + 1, innings: 1, over: 0 }
}

export function targetKey(t: Target) {
  return [t.cycle, t.innings, t.over].join('/')
}
