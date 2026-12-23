import { useEffect, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import {
  ArrowRight, ChevronRight, CircleHelp, Eye, EyeOff, LockKeyhole, MessageCircle,
  Send, Sparkles, Target, Trophy, X,
} from 'lucide-react'
import { targetKey } from './feed'
import type { Bucket, MatchCentre } from './types'

export type AuthMode = 'login' | 'signup'
type FanProps = { centre: MatchCentre; onLogin: () => void }

function message(error: unknown) {
  return error instanceof Error ? error.message : 'Request failed. Please try again.'
}

export function AuthDialog({ centre, initial, close }: {
  centre: MatchCentre; initial: AuthMode; close: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [mode, setMode] = useState(initial)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const signingUp = mode === 'signup'
  useEffect(() => {
    const dialog = ref.current!
    if (dialog.showModal) dialog.showModal()
    else dialog.setAttribute('open', '')
    return () => dialog.close?.()
  }, [])
  useEffect(() => {
    ref.current?.querySelector('input')?.focus()
  }, [mode])

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    const data = new FormData(event.currentTarget)
    const email = String(data.get('email')).trim()
    const password = String(data.get('password'))
    const name = String(data.get('name')).trim()
    if (signingUp && !name) return setError('Enter a display name.')
    setBusy(true)
    setError('')
    try {
      if (signingUp) await centre.signup(name, email, password)
      else await centre.login(email, password)
      close()
    } catch (err) {
      setError(message(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <dialog ref={ref} className="auth" aria-labelledby="auth-title" onCancel={close}
      onClick={e => { if (e.target === e.currentTarget) close() }}>
      <div className="auth-body">
        <button className="icon-btn auth-close" aria-label="Close" onClick={close}><X size={20} /></button>
        <img src="/krikbuzz.svg" width="46" height="40" alt="" />
        <h2 id="auth-title">{signingUp ? 'Create your account' : 'Log in to Krikbuzz'}</h2>
        <p className="muted">{signingUp ? 'Sign up to predict, chat and ask about the match.' : 'Welcome back to the match centre.'}</p>
        <form onSubmit={submit}>
          {signingUp && <label>Name<input name="name" autoComplete="name" maxLength={100} required /></label>}
          <label>Email<input type="email" name="email" autoComplete="email" maxLength={254} required /></label>
          <label htmlFor="auth-password">Password</label>
          <div className="password">
            <input id="auth-password" name="password" autoComplete={signingUp ? 'new-password' : 'current-password'}
              type={showPassword ? 'text' : 'password'} maxLength={256} minLength={signingUp ? 8 : 1} required />
            <button className="icon-btn" type="button" aria-label={showPassword ? 'Hide password' : 'Show password'}
              onClick={() => setShowPassword(v => !v)}>{showPassword ? <EyeOff size={17} /> : <Eye size={17} />}</button>
          </div>
          {signingUp && <p className="fine-print">Use at least 8 characters.</p>}
          {error && <p role="alert" className="form-error">{error}</p>}
          <button className="btn primary wide" disabled={busy}>
            {busy ? 'Please wait…' : signingUp ? 'Sign up' : 'Log in'}<ArrowRight size={17} />
          </button>
        </form>
        <p className="switch-auth">{signingUp ? 'Already a fan?' : 'New to Krikbuzz?'}{' '}
          <button className="link-btn" onClick={() => {
            setError(''); setShowPassword(false); setMode(signingUp ? 'login' : 'signup')
          }} disabled={busy}>{signingUp ? 'Log in' : 'Sign up'}</button>
        </p>
      </div>
    </dialog>
  )
}

const choices: Bucket[] = ['0-5', '6-10', '11+']

export function Predictions({ centre, onLogin }: FanProps) {
  const { user, prediction, connection, predictionNotice } = centre
  const [choice, setChoice] = useState<{ key: string; value: Bucket } | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [helpOpen, setHelpOpen] = useState(false)
  const key = prediction ? targetKey(prediction.target) : ''
  const selected = prediction?.locked ? prediction.bucket : choice?.key === key ? choice.value : null
  const locked = !!prediction?.locked
  const unavailable = !prediction || connection !== 'live' || busy || user?.role === 'admin'
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (unavailable || locked) return
    if (!user) return onLogin()
    if (!selected) return setError('Choose a run range first.')
    setError('')
    setBusy(true)
    try {
      await centre.predict(prediction.target, selected)
    } catch (err) {
      setError(message(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="panel predictions" id="predictions" tabIndex={-1} aria-labelledby="predict-heading">
      <div className="panel-title">
        <Target className="green" size={22} />
        <h2 id="predict-heading">Predict the over</h2>
        <button className="icon-btn" aria-label="How predictions work" aria-expanded={helpOpen} onClick={() => setHelpOpen(!helpOpen)}>
          <CircleHelp size={18} />
        </button>
      </div>
      {helpOpen && <p className="hint">
        Pick a range before the first delivery, including a wide or no-ball. Exact picks earn 10 points and an adjacent range earns 3. Extras count.
      </p>}
      <form onSubmit={submit}>
        <fieldset disabled={unavailable || locked}>
          <legend>
            {prediction ? <>How many runs in <strong>over {prediction.target.over + 1}</strong>?
              {centre.score && prediction.target.innings !== centre.score.innings &&
                <span className="next-innings"> Innings {prediction.target.innings}</span>}</> : 'Waiting for the next open over…'}
          </legend>
          <div className="range-choices">
            {choices.map(value => (
              <label key={value}>
                <input type="radio" name="bucket" aria-label={value} value={value}
                  checked={value === selected} onChange={() => { setError(''); setChoice({ key, value }) }} />
                <span>{value.replace('-', '–')}</span>
              </label>
            ))}
          </div>
        </fieldset>
        <button className="btn primary wide" disabled={unavailable || locked || (!!user && !selected)}>
          {locked ? <><LockKeyhole size={16} />Prediction locked</> :
            busy ? 'Submitting…' : !user ? <>Log in to predict<ArrowRight size={16} /></> :
              user.role === 'admin' ? 'Fans only' : 'Submit prediction'}
        </button>
      </form>
      {error && <p role="alert" className="form-error">{error}</p>}
      {predictionNotice && !error && <p className="notice" role="status">{predictionNotice}</p>}
    </section>
  )
}

export function Leaderboard({ centre }: Pick<FanProps, 'centre'>) {
  const { leaderboard, leaderboardLoading, leaderboardError, user } = centre
  return (
    <section className="panel board" id="leaderboard" tabIndex={-1} aria-labelledby="board-heading">
      <div className="panel-title">
        <Trophy size={21} className="gold" />
        <h2 id="board-heading">Leaderboard</h2>
      </div>
      {leaderboardError && <p className="form-error" role="alert">{leaderboardError}</p>}
      {leaderboard.length > 0 ? (
        <ol className="ranks">
          {leaderboard.map((fan, i) => (
            <li key={fan.user_id} className={user?.id === fan.user_id ? 'you' : ''}>
              <span className="rank">{i + 1}</span>
              <span className="rank-name">{fan.name}{user?.id === fan.user_id && <small> (you)</small>}</span>
              <strong>{fan.score} pts</strong>
            </li>
          ))}
        </ol>
      ) : !leaderboardError && (
        leaderboardLoading ? <p className="empty-feed" role="status">Loading rankings…</p> :
          <div className="empty-board">
            <div aria-hidden="true" className="podium">
              <span>2</span><span><Trophy size={16} />1</span><span>3</span>
            </div>
            <h3>No scores yet</h3>
            <p>Make a prediction to get on the board.</p>
          </div>
      )}
    </section>
  )
}

const time = new Intl.DateTimeFormat(undefined, { hour: 'numeric', minute: '2-digit' })
const suggestions = ['What is the current score?', 'Who is the top scorer?', 'How many wickets have fallen?', 'What is the run rate?']

export function FanPanel({ centre, onLogin, ask }: FanProps & { ask: boolean }) {
  const { user, messages, chatLoading, chatError } = centre
  const [text, setText] = useState('')
  const [pending, setPending] = useState(false)
  const [response, setResponse] = useState<{ question: string; answer: string } | null>(null)
  const [error, setError] = useState('')
  const list = useRef<HTMLOListElement>(null)
  const input = useRef<HTMLTextAreaElement>(null)
  const following = useRef(true)
  const limit = ask ? 200 : 500
  const length = ask ? text.length : Array.from(text).length
  const isFan = user?.role === 'fan'

  useEffect(() => {
    if (list.current && following.current) list.current.scrollTop = list.current.scrollHeight
  }, [messages])

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (pending) return
    if (!user) return onLogin()
    if (!text.trim()) return setError(ask ? 'Enter a question first.' : 'Enter a message first.')
    if (length > limit) return setError('Keep it to ' + limit + ' characters or fewer.')
    setPending(true)
    setError('')
    try {
      if (ask) {
        const question = text.trim()
        setResponse(null)
        setResponse({ question, answer: await centre.ask(question) })
      } else {
        following.current = true
        await centre.sendChat(text.trim())
      }
      setText('')
    } catch (err) {
      setError(message(err))
    } finally {
      setPending(false)
    }
  }

  return (
    <section className="fan-panel" aria-labelledby="fan-title">
      <h2 id="fan-title">{ask ? 'Ask the match' : 'Fan chat'}</h2>
      {ask ? <>
        <p className="muted">Ask about the current innings. Answers use recorded deliveries.</p>
        <div className="suggestions">
          {suggestions.map(question => <button key={question} onClick={() => {
            setError(''); setText(question); input.current?.focus()
          }} disabled={pending}>
            {question}<ChevronRight size={15} />
          </button>)}
        </div>
        {response && <div className="answer" role="status"><span>{response.question}</span><p>{response.answer}</p></div>}
      </> : <>
        {chatError && <p className="form-error" role="alert">{chatError}</p>}
        {messages.length ? (
          <ol ref={list} className="chat-list" role="log" aria-label="Match messages" onScroll={e => {
            const el = e.currentTarget
            following.current = el.scrollHeight - el.clientHeight - el.scrollTop < 30
          }}>
            {messages.map(m => <li key={m.id}>
              <div className="chat-author">{m.name}<time dateTime={m.created_at}>{time.format(new Date(m.created_at))}</time></div>
              <p>{m.text}</p>
            </li>)}
          </ol>
        ) : !chatError && (chatLoading ? <p className="empty-feed">Loading chat…</p> :
          <div className="empty-chat">
            <MessageCircle size={30} />
            <h3>Start the conversation</h3>
            <p>Share your take on the match.</p>
          </div>
        )}
      </>}
      <form onSubmit={submit}>
        <label className="sr-only" htmlFor="fan-input">{ask ? 'Question' : 'Message'}</label>
        <textarea ref={input} id="fan-input" rows={3} value={text} readOnly={pending}
          aria-invalid={length > limit} aria-describedby="limit"
          onChange={e => { setText(e.target.value); setError('') }}
          placeholder={ask ? 'Ask a match question…' : 'Write a message…'} />
        {error && <p role="alert" className="form-error">{error}</p>}
        <div className="composer-actions">
          <span id="limit" className={length > limit ? 'form-error' : 'fine-print'}>{length}/{limit}</span>
          <button className="btn primary" disabled={pending || (!!user && !isFan)}>
            {pending ? 'Please wait…' : !user ? ask ? 'Log in to ask' : 'Log in to chat'
              : !isFan ? 'Fans only' : ask ? 'Ask' : 'Send'}
            {ask ? <Sparkles size={16} /> : <Send size={16} />}
          </button>
        </div>
      </form>
    </section>
  )
}
