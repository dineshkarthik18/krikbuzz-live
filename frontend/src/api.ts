import type { Ball, Bucket, ChatMessage, Commentary, Leader, Match, Score, Target, User } from './types'

export const matchId = import.meta.env.VITE_MATCH_ID?.trim() || 'demo'
const apiBase = (import.meta.env.VITE_API_URL || '/api').replace(/\/+$/, '')
const route = '/matches/' + encodeURIComponent(matchId)
export interface Session { user: User; token: string }

export class HttpError extends Error {
  constructor(public readonly status: number, public readonly duplicate = false) {
    super('HTTP ' + status)
  }
}

export function socketUrl(since: number) {
  const ws = new URL(import.meta.env.VITE_WS_URL || '/ws', window.location.href)
  if (ws.protocol === 'http:') ws.protocol = 'ws:'
  if (ws.protocol === 'https:') ws.protocol = 'wss:'
  ws.searchParams.set('matchId', matchId)
  ws.searchParams.set('since', String(since))
  return ws.toString()
}

async function request<T>(path: string, body?: object, token?: string): Promise<T> {
  const headers = new Headers({ Accept: 'application/json' })
  if (token) headers.set('Authorization', 'Bearer ' + token)
  if (body) headers.set('Content-Type', 'application/json')
  const abort = new AbortController()
  const timer = setTimeout(() => abort.abort(), 15000)
  try {
    const response = await fetch(apiBase + path, {
      method: body ? 'POST' : 'GET', headers, signal: abort.signal, cache: 'no-store',
      body: body ? JSON.stringify(body) : undefined,
    })
    const payload = await response.json().catch(() => null)
    if (!response.ok) {
      // Don't display arbitrary server errors or reflect submitted content.
      throw new HttpError(response.status, response.status === 409 && /^Duplicate prediction/i.test(payload?.detail))
    }
    if (payload == null) throw new HttpError(502)
    return payload as T
  } finally {
    clearTimeout(timer)
  }
}

export const api = {
  matches: () => request<Match[]>('/matches'),
  score: () => request<Score>(route + '/scoreboard'),
  balls: (since: number) => request<{ balls: Ball[] }>(route + '/balls?since=' + since),
  commentary: (since: number) =>
    request<{ enabled: boolean; commentary: Commentary[] }>(route + '/commentary?since=' + since),
  leaders: () => request<Leader[]>(route + '/leaderboard'),
  chat: () => request<{ messages: ChatMessage[] }>(route + '/chat?limit=50'),
  login: (email: string, password: string) => request<Session>('/auth/login', { email, password }),
  signup: (name: string, email: string, password: string) =>
    request<Session>('/auth/signup', { name, email, password }),
  predict: (token: string, { innings, over }: Target, bucket: Bucket) =>
    request<{ demo_cycle: number; innings: number; over: number; bucket: Bucket }>(
      route + '/predictions', { innings, over, bucket }, token),
  sendChat: (token: string, text: string) => request<ChatMessage>(route + '/chat', { text }, token),
  ask: (token: string, question: string) => request<{ answer: string }>(route + '/ask', { question }, token),
}
