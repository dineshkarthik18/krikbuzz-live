import { DISPLAY_LIMIT } from './feed'
import type { Feed } from './feed'
import type { Ball, Match, Score } from './types'

const version = 1
const storageKey = (id: string) => `krikbuzz:public-scorecard:${id}`

interface Scorecard {
  version: number
  savedAt: number
  match: Match
  feed: Feed
}

// Project the public cricket fields explicitly. The API may add unrelated
// properties without changing what can be persisted on this device.
function publicBall(ball: Ball): Ball {
  const {
    match_id, seq, demo_cycle, innings, over_no, ball_no, bat_runs,
    wide_runs, no_ball_runs, bye_runs, leg_bye_runs, is_legal, batter_id,
    non_striker_id, is_wicket, automated_commentary,
  } = ball
  return {
    match_id, seq, demo_cycle, innings, over_no, ball_no, bat_runs,
    wide_runs, no_ball_runs, bye_runs, leg_bye_runs, is_legal, batter_id,
    non_striker_id, is_wicket,
    automated_commentary: typeof automated_commentary === 'string'
      ? automated_commentary.slice(0, 280) : undefined,
  }
}

function publicScorecard(match: Match, feed: Feed, savedAt: number): Scorecard {
  const { id, team_a, team_b } = match
  const { match_id, seq, demo_cycle, innings, runs, wickets, legal_balls, overs, run_rate } = feed.score
  return {
    version, savedAt, match: { id, team_a, team_b },
    feed: {
      score: { match_id, seq, demo_cycle, innings, runs, wickets, legal_balls, overs, run_rate },
      balls: feed.balls.slice(0, DISPLAY_LIMIT).map(publicBall),
      firstInningsRuns: feed.firstInningsRuns,
    },
  }
}

const nonNegativeInteger = (value: unknown) =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
const innings = (value: unknown) => value === 1 || value === 2
const text = (value: unknown, max: number) =>
  typeof value === 'string' && value.length > 0 && value.length <= max

function validScore(score: Score, matchId: string) {
  return score.match_id === matchId && innings(score.innings) &&
    [score.seq, score.demo_cycle, score.runs, score.wickets, score.legal_balls].every(nonNegativeInteger) &&
    typeof score.overs === 'string' && /^\d{1,5}\.[0-5]$/.test(score.overs) &&
    Number.isFinite(score.run_rate) && score.run_rate >= 0
}

function validBall(ball: Ball, score: Score, index: number) {
  return ball.match_id === score.match_id && ball.seq === score.seq - index && ball.seq > 0 &&
    innings(ball.innings) && typeof ball.is_legal === 'boolean' && typeof ball.is_wicket === 'boolean' &&
    [ball.demo_cycle, ball.over_no, ball.ball_no, ball.bat_runs, ball.wide_runs, ball.no_ball_runs,
      ball.bye_runs, ball.leg_bye_runs, ball.batter_id, ball.non_striker_id].every(nonNegativeInteger)
}

function decode(raw: string | null, matchId: string): Scorecard | null {
  if (!raw || raw.length > 66000) return null
  const { savedAt, match, feed, version: storedVersion } = JSON.parse(raw) as Scorecard
  if (storedVersion !== version || !nonNegativeInteger(savedAt) || savedAt > 8.64e15 ||
    match.id !== matchId || !text(match.team_a, 120) || !text(match.team_b, 120) ||
    !validScore(feed.score, matchId) || !Array.isArray(feed.balls) || feed.balls.length > DISPLAY_LIMIT ||
    (feed.score.seq > 0 && feed.balls.length === 0) ||
    !feed.balls.every((ball, index) => validBall(ball, feed.score, index)) ||
    (feed.firstInningsRuns !== null && !nonNegativeInteger(feed.firstInningsRuns))) return null
  return publicScorecard(match, feed, savedAt)
}

export function readScorecard(matchId: string) {
  try {
    return decode(localStorage.getItem(storageKey(matchId)), matchId)
  } catch {
    return null
  }
}

export function saveScorecard(match: Match, feed: Feed, savedAt: number) {
  try {
    const raw = JSON.stringify(publicScorecard(match, feed, savedAt))
    if (decode(raw, match.id)) localStorage.setItem(storageKey(match.id), raw)
  } catch {
    // Storage can be disabled or quota-limited. Live viewing still works.
  }
}
