import { useEffect, useState, useSyncExternalStore } from 'react'
import { api, HttpError, matchId } from './api'
import type { Session } from './api'
import { nextTarget, targetKey } from './feed'
import { LiveMatch } from './live'
import type { Bucket, MatchCentre, Target } from './types'

type Action = 'login' | 'signup' | 'predict' | 'chat' | 'ask'
const sessionKey = 'krikbuzz.session'
type Pick = { user: string; target: Target; bucket: Bucket | null; message: string }
const pickKey = 'krikbuzz.pick.' + matchId

function read<T>(key: string): T | null {
  try { return JSON.parse(sessionStorage.getItem(key) || 'null') } catch { return null }
}
function remember(key: string, value: unknown) {
  try {
    if (value == null) sessionStorage.removeItem(key)
    else sessionStorage.setItem(key, JSON.stringify(value))
  } catch { /* Browsers with storage disabled retain only the in-memory session. */ }
}

export function friendlyError(action: Action, status?: number) {
  if (status === 401) return action === 'login' ? 'Email or password is incorrect.' : 'Session expired. Please log in again.'
  if (status === 403) return 'This action requires a fan account.'
  if (status === 409 && action === 'signup') return 'This email is already registered. Try logging in.'
  if (status === 429 && action === 'chat') return 'You’ve reached the chat limit of 5 requests in 10 seconds. Please wait and try again.'
  if (status === 429) return 'Too many requests. Wait a minute and try again.'
  if (status === 422) return action === 'chat'
    ? 'Your message was rejected by moderation. Please rephrase it.'
    : 'Ask about the current score, wickets, run rate or top scorer. Other questions may be declined.'
  if (status === 503 && action === 'chat') return 'Moderation is unavailable. Your message wasn’t sent.'
  if (status === 503 && action === 'ask') return 'Ask the match is unavailable right now. Please try later.'
  if (status === 400 || status === 413) return 'Check your input and try again.'
  if (status === 404) return 'The requested match is unavailable.'
  return 'Couldn’t confirm this request. Check your connection and try again.'
}

export function useMatchCentre(): MatchCentre {
  const [live] = useState(() => new LiveMatch())
  const state = useSyncExternalStore(live.subscribe, live.get)
  useEffect(live.start, [live])

  const [session, setSession] = useState(() => read<Session>(sessionKey))
  const [pick, setPick] = useState(() => read<Pick>(pickKey))
  const [authNotice, setAuthNotice] = useState<string | null>(null)
  const user = session?.user ?? null

  function changeSession(next: Session | null, reason: string | null = null) {
    setAuthNotice(reason)
    setSession(next)
    remember(sessionKey, next)
    setPick(null)
    remember(pickKey, null)
  }

  async function call<T>(action: Action, fn: () => Promise<T>): Promise<T> {
    try {
      return await fn()
    } catch (error) {
      const status = error instanceof HttpError ? error.status : undefined
      const message = friendlyError(action, status)
      if (status === 401 && action !== 'login' && action !== 'signup') changeSession(null, message)
      throw new Error(message)
    }
  }

  function token() {
    if (!session || session.user.role !== 'fan') throw new Error('Log in with a fan account to continue.')
    return session.token
  }

  function savePick(target: Target, bucket: Bucket | null, message: string) {
    if (!user) return
    const saved = { user: user.id, target, bucket, message }
    remember(pickKey, saved)
    setPick(saved)
  }

  async function predict(target: Target, bucket: Bucket) {
    const current = live.get()
    const eligible = current.feed && nextTarget(current.feed)
    if (current.connection !== 'live' || !eligible || targetKey(target) !== targetKey(eligible)) {
      throw new Error('The over changed. Check the live score and choose again.')
    }
    const bearer = token()
    try {
      const saved = await api.predict(bearer, target, bucket)
      const accepted = { cycle: saved.demo_cycle, innings: saved.innings, over: saved.over }
      savePick(accepted, saved.bucket, 'Your pick for over ' + (accepted.over + 1) + ' is ' + saved.bucket + ' runs.')
    } catch (error) {
      if (error instanceof HttpError && error.status === 409) {
        const message = error.duplicate
          ? 'You already predicted this over.'
          : 'This over has locked. Waiting for the next available over.'
        savePick(target, null, message)
        if (!error.duplicate) live.retry()
        return
      }
      const status = error instanceof HttpError ? error.status : undefined
      const message = friendlyError('predict', status)
      if (status === 401) changeSession(null, message)
      throw new Error(message)
    }
  }

  const target = state.feed && nextTarget(state.feed)
  const saved = pick && pick.user === user?.id && target && targetKey(pick.target) === targetKey(target) ? pick : null
  return {
    ...state,
    score: state.feed?.score ?? null, balls: state.feed?.balls ?? [],
    firstInningsRuns: state.feed?.firstInningsRuns ?? null, retry: live.retry,
    prediction: target ? { target, locked: !!saved, bucket: saved?.bucket ?? null } : null,
    predictionNotice: saved?.message ?? null,
    user, authNotice, predict,
    async login(email, password) {
      changeSession(await call('login', () => api.login(email.trim(), password)))
    },
    async signup(name, email, password) {
      changeSession(await call('signup', () => api.signup(name.trim(), email.trim(), password)))
    },
    logout: () => changeSession(null),
    async sendChat(text) {
      const bearer = token()
      const clean = text.trim()
      if (!clean || [...clean].length > 500) throw new Error('Enter a message of 1 to 500 characters.')
      live.addChat(await call('chat', () => api.sendChat(bearer, clean)))
    },
    async ask(question) {
      const bearer = token()
      const clean = question.trim()
      if (!clean || clean.length > 200) throw new Error('Enter a question of 1 to 200 characters.')
      return (await call('ask', () => api.ask(bearer, clean))).answer
    },
  }
}
