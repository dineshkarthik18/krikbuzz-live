export interface Match {
  id: string
  team_a: string
  team_b: string
}

export interface Score {
  match_id: string
  seq: number
  demo_cycle: number
  innings: number
  runs: number
  wickets: number
  legal_balls: number
  overs: string
  run_rate: number
}

export interface Ball {
  /** Server-rendered from the stored delivery fields. */
  automated_commentary?: string
  match_id: string
  seq: number
  demo_cycle: number
  innings: number
  over_no: number
  ball_no: number
  bat_runs: number
  wide_runs: number
  no_ball_runs: number
  bye_runs: number
  leg_bye_runs: number
  is_legal: boolean
  batter_id: number
  non_striker_id: number
  is_wicket: boolean
}

export interface User {
  id: string
  email: string
  name: string
  role: 'fan' | 'admin'
}

export interface ChatMessage {
  id: number
  type: 'chat'
  user_id: string
  match_id: string
  name: string
  text: string
  created_at: string
}

export interface Leader {
  user_id: string
  name: string
  score: number
}

export type Bucket = '0-5' | '6-10' | '11+'
export interface Target {
  cycle: number
  innings: number
  /** Zero based on the wire. Display as over + 1. */
  over: number
}

export interface Prediction {
  target: Target
  bucket: Bucket | null
  locked: boolean
}

export type Connection = 'loading' | 'connecting' | 'catching-up' | 'live' | 'reconnecting' | 'offline'
export type Commentary = {
  seq: number
  status: 'ready' | 'failed' | 'pending' | 'processing'
  line: string | null
}
export type Frame =
  | (Ball & { type: 'ball'; commitObservedAtMs?: number })
  | ChatMessage
  | { type: 'commentary'; match_id: string; seq: number; line: string }
  | { type: 'leaderboard'; match_id: string; after_seq: number }

export interface MatchCentre {
  match: Match | null
  score: Score | null
  /** Most recent first. May cross innings and cycles. */
  balls: Ball[]
  firstInningsRuns: number | null
  connection: Connection
  scoreUpdatedAt: number | null
  error: string | null
  retry: () => void
  /** Null while connecting. Submit only while live. */
  prediction: Prediction | null
  /** Persists after moving to a different target. */
  predictionNotice: string | null
  leaderboard: Leader[]
  leaderboardLoading: boolean
  leaderboardError: string | null
  messages: ChatMessage[]
  chatLoading: boolean
  chatError: string | null
  commentary: Record<number, Commentary>
  /** Generation enabled is independent of question/moderation availability. */
  commentaryEnabled: boolean | null
  commentaryError: string | null
  user: User | null
  authNotice: string | null
  /** Promise rejections have UI-safe Error messages. Use local busy/error state in each form. */
  login: (email: string, password: string) => Promise<void>
  signup: (name: string, email: string, password: string) => Promise<void>
  logout: () => void
  predict: (target: Target, bucket: Bucket) => Promise<void>
  sendChat: (text: string) => Promise<void>
  ask: (question: string) => Promise<string>
}
