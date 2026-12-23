import type { Ball, Score } from '../src/types'

export function ball(seq: number, patch: Partial<Ball> = {}): Ball {
  return {
    match_id: 'demo', seq, demo_cycle: 11, innings: 1, over_no: 4, ball_no: 3,
    bat_runs: 1, wide_runs: 0, no_ball_runs: 0, bye_runs: 0, leg_bye_runs: 0,
    is_legal: true, batter_id: 2, non_striker_id: 1, is_wicket: false, ...patch,
  }
}

export const score: Score = {
  match_id: 'demo', seq: 1_500_000, demo_cycle: 11, innings: 1, runs: 42,
  wickets: 2, legal_balls: 27, overs: '4.3', run_rate: 9.33,
}
export const match = { id: 'demo', team_a: 'India', team_b: 'Australia' }
export const message = {
  id: 4, type: 'chat' as const, user_id: 'fixture', match_id: 'demo', name: 'Fan',
  text: 'Great shot', created_at: '2026-01-01T04:34:10Z',
}
