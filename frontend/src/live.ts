import { api, matchId, socketUrl } from './api'
import { appendBall, DISPLAY_LIMIT, fromSnapshot, HISTORY_WINDOW } from './feed'
import type { Feed } from './feed'
import { readScorecard, saveScorecard } from './scorecardCache'
import type { Ball, ChatMessage, Commentary, Connection, Frame, Leader, Match, Score } from './types'

interface State {
  match: Match | null
  feed: Feed | null
  connection: Connection
  scoreUpdatedAt: number | null
  error: string | null
  leaderboard: Leader[]
  leaderboardLoading: boolean
  leaderboardError: string | null
  messages: ChatMessage[]
  chatLoading: boolean
  chatError: string | null
  commentary: Record<number, Commentary>
  commentaryEnabled: boolean | null
  commentaryError: string | null
}

function messagesById(messages: ChatMessage[]) {
  return [...new Map(messages.filter(m => m.match_id === matchId).map(m => [m.id, m])).values()]
    .sort((a, b) => a.id - b.id).slice(-50)
}

function trimNotes(notes: State['commentary'], cursor: number) {
  return Object.fromEntries(Object.entries(notes).filter(([seq]) => +seq > cursor - DISPLAY_LIMIT && +seq <= cursor + 8))
}

type Timer = ReturnType<typeof setTimeout>
const SCORECARD_REFRESH_MS = 120_000

// One subscription owns the authoritative cursor. React renders immutable views
// and never captures an old cursor in a reconnect callback.
export class LiveMatch {
  private state: State = {
    match: null, feed: null, connection: 'loading', scoreUpdatedAt: null, error: null,
    leaderboard: [], leaderboardLoading: true, leaderboardError: null,
    messages: [], chatLoading: true, chatError: null,
    commentary: {}, commentaryEnabled: null, commentaryError: null,
  }
  private listeners = new Set<() => void>()
  private generation = 0
  private attempts = 0
  private socket?: WebSocket
  private retryTimer?: Timer
  private watchdog?: Timer
  private gapTimer?: Timer
  private pending = new Map<number, Ball>()
  private barrier: Score | null = null
  private lastBallAt = 0
  private lastScorecardAttemptAt = 0
  private leaderRequest = 0
  private notesRequest = 0
  private duringRefresh?: ChatMessage[]

  constructor(private readonly backend = api,
              private readonly open = (since: number) => new WebSocket(socketUrl(since))) {}

  get = () => this.state
  subscribe = (fn: () => void) => {
    this.listeners.add(fn)
    return () => { this.listeners.delete(fn) }
  }

  private update(change: Partial<State>) {
    this.state = { ...this.state, ...change }
    this.listeners.forEach(fn => fn())
  }

  start = () => {
    window.addEventListener('offline', this.offline)
    window.addEventListener('online', this.retry)
    if (navigator.onLine) this.retry()
    else this.offline()
    return () => {
      window.removeEventListener('offline', this.offline)
      window.removeEventListener('online', this.retry)
      this.disconnect()
    }
  }

  private disconnect() {
    this.generation++
    clearTimeout(this.retryTimer)
    clearTimeout(this.watchdog)
    clearTimeout(this.gapTimer)
    this.gapTimer = undefined
    this.barrier = null
    this.pending.clear()
    this.duringRefresh = undefined
    const socket = this.socket
    this.socket = undefined
    if (socket && socket.readyState < WebSocket.CLOSING) socket.close()
  }

  private offline = () => {
    this.disconnect()
    const saved = this.savedState()
    this.update({ ...saved, connection: 'offline', error: this.state.feed || saved.feed
      ? 'You’re offline. Reconnecting when the network returns.'
      : 'You’re offline. Connect to save a scorecard on this device.' })
  }

  private savedState(): Partial<State> {
    if (this.state.feed) return {}
    const saved = readScorecard(matchId)
    if (!saved) return {}
    this.lastBallAt = saved.savedAt
    this.lastScorecardAttemptAt = saved.savedAt
    return { match: saved.match, feed: saved.feed, scoreUpdatedAt: saved.savedAt }
  }

  retry = () => {
    if (!navigator.onLine) return this.offline()
    this.disconnect()
    const id = this.generation
    this.update({
      connection: this.state.feed || this.attempts > 0 ? 'reconnecting' : 'loading',
      error: null,
    })
    void this.connect(id).catch(() => this.failed(id))
  }

  private failed(id: number) {
    if (id !== this.generation) return
    if (!navigator.onLine) return this.offline()
    this.disconnect()
    const saved = this.savedState()
    this.update({
      ...saved, connection: 'reconnecting',
      error: this.state.feed || saved.feed ? 'Connection lost. Showing the last verified score.' : 'Couldn’t load the match. Retrying…',
    })
    this.retryTimer = setTimeout(this.retry, Math.min(1000 * 2 ** this.attempts++, 15000))
  }

  private watch(id: number) {
    clearTimeout(this.watchdog)
    this.watchdog = setTimeout(() => this.failed(id), 20000)
  }

  private async snapshot(score: Score, window = HISTORY_WINDOW) {
    if (score.match_id !== matchId || !Number.isSafeInteger(score.seq)) throw new Error('Invalid match')
    const history = await this.backend.balls(Math.max(0, score.seq - window))
    return fromSnapshot(score, history.balls)
  }

  private acceptSnapshot(match: Match, feed: Feed, change: Partial<State>) {
    const now = Date.now()
    this.lastBallAt = now
    this.lastScorecardAttemptAt = now
    saveScorecard(match, feed, now)
    this.update({ match, feed, scoreUpdatedAt: now, ...change })
  }

  private refreshScorecard(id: number) {
    const now = Date.now()
    const { match, connection } = this.state
    if (!match || connection !== 'live' || document.visibilityState !== 'visible' ||
      now - this.lastScorecardAttemptAt < SCORECARD_REFRESH_MS) return
    this.lastScorecardAttemptAt = now
    // Keep the saved public snapshot reasonably current with a bounded REST
    // pair. This background read never changes the live cursor or feed.
    void this.backend.score().then(async score => {
      if (id !== this.generation) return
      const feed = await this.snapshot(score, DISPLAY_LIMIT)
      if (id !== this.generation) return
      const current = this.state.feed
      if (feed.firstInningsRuns === null && current && score.innings === 2 &&
        current.score.innings === 2 && current.score.demo_cycle === score.demo_cycle) {
        feed.firstInningsRuns = current.firstInningsRuns
      }
      saveScorecard(match, feed, Date.now())
    }).catch(() => { /* Keep the previous complete snapshot. */ })
  }

  private async connect(id: number) {
    let feed = this.state.feed
    if (!feed) {
      const [all, score] = await Promise.all([this.backend.matches(), this.backend.score()])
      if (id !== this.generation) return
      const match = all.find(m => m.id === matchId)
      if (!match) throw new Error('Missing match')
      feed = await this.snapshot(score)
      if (id !== this.generation) return
      this.acceptSnapshot(match, feed, { connection: 'connecting' })
    } else if (Date.now() - this.lastBallAt > 60000) {
      // A sleeping browser can be weeks behind. Rebase large gaps instead of
      // asking the WebSocket to stream a multiweek replay.
      const latest = await this.backend.score()
      if (id !== this.generation) return
      if (latest.seq - feed.score.seq > HISTORY_WINDOW || latest.seq < feed.score.seq) {
        feed = await this.snapshot(latest)
        if (id !== this.generation) return
        this.acceptSnapshot(this.state.match!, feed, { commentary: {} })
      }
    }
    const socket = this.open(feed.score.seq)
    this.socket = socket
    this.watch(id)
    socket.onclose = socket.onerror = () => this.failed(id)
    socket.onmessage = event => {
      if (id !== this.generation) return
      try {
        const frame: Frame = JSON.parse(event.data)
        if (frame.match_id === matchId) this.receive(id, frame)
      } catch {
        this.failed(id)
      }
    }
    socket.onopen = () => {
      if (id !== this.generation) return
      this.update({ connection: 'catching-up' })
      this.refreshLeaders(id)
      this.refreshChat(id)
      this.refreshNotes(id)
      // Subscribe before observing the replay target. Do not mark the feed live
      // until every sequence through that target has arrived.
      void this.backend.score().then(latest => {
        if (id !== this.generation) return
        if (latest.match_id !== matchId || !Number.isSafeInteger(latest.seq)) throw new Error('Invalid score')
        this.barrier = latest
        this.checkCaughtUp()
      }).catch(() => this.failed(id))
    }
  }

  private checkCaughtUp() {
    const feed = this.state.feed
    if (!feed || !this.barrier || this.pending.size || feed.score.seq < this.barrier.seq) return
    if (this.state.connection !== 'live') {
      this.attempts = 0
      const score = this.barrier.seq === feed.score.seq ? this.barrier : feed.score
      this.update({ feed: { ...feed, score }, scoreUpdatedAt: Date.now(), connection: 'live', error: null })
      if (this.state.commentaryEnabled && score.seq > 0) this.refreshNotes(this.generation)
    }
  }

  private receive(id: number, frame: Frame) {
    let feed = this.state.feed!
    switch (frame.type) {
      case 'leaderboard':
        this.refreshLeaders(id)
        return
      case 'chat':
        this.addChat(frame)
        return
      case 'commentary':
        if (Number.isSafeInteger(frame.seq) && typeof frame.line === 'string') {
          const note: Commentary = { seq: frame.seq, status: 'ready', line: frame.line }
          this.update({ commentary: trimNotes({ ...this.state.commentary, [frame.seq]: note }, feed.score.seq) })
        }
        return
      case 'ball':
        break
      default:
        return
    }
    if (!Number.isSafeInteger(frame.seq) || frame.seq <= feed.score.seq) return
    this.watch(id)
    this.pending.set(frame.seq, frame)
    if (this.pending.size > HISTORY_WINDOW) return this.failed(id)

    let next: Ball | undefined
    while ((next = this.pending.get(feed.score.seq + 1))) {
      this.pending.delete(next.seq)
      feed = appendBall(feed, next)
      this.lastBallAt = Date.now()
    }
    this.update({ feed, scoreUpdatedAt: this.lastBallAt, commentary: trimNotes(this.state.commentary, feed.score.seq) })
    if (this.pending.size) {
      this.update({ connection: 'catching-up' })
      this.gapTimer ??= setTimeout(() => this.failed(id), 1800)
      return
    }
    clearTimeout(this.gapTimer)
    this.gapTimer = undefined
    this.checkCaughtUp()
    this.refreshScorecard(id)
    if (this.state.commentaryEnabled && this.state.connection === 'live' && feed.score.seq % 8 === 0) {
      this.refreshNotes(id)
    }
  }

  addChat = (message: ChatMessage) => {
    this.duringRefresh?.push(message)
    this.update({ messages: messagesById([...this.state.messages, message]) })
  }

  private refreshChat(id: number) {
    const arrivals: ChatMessage[] = []
    this.duringRefresh = arrivals
    void this.backend.chat().then(({ messages }) => {
      if (id !== this.generation) return
      this.update({ messages: messagesById([...messages, ...arrivals]), chatLoading: false, chatError: null })
    }).catch(() => {
      if (id === this.generation) this.update({ chatLoading: false, chatError: 'Chat history is unavailable.' })
    }).finally(() => {
      if (id === this.generation) this.duringRefresh = undefined
    })
  }

  private refreshLeaders(id: number) {
    const request = ++this.leaderRequest
    void this.backend.leaders().then(leaderboard => {
      if (id === this.generation && request === this.leaderRequest) {
        this.update({ leaderboard, leaderboardLoading: false, leaderboardError: null })
      }
    }).catch(() => {
      if (id === this.generation && request === this.leaderRequest) {
        this.update({ leaderboardLoading: false, leaderboardError: 'Leaderboard is unavailable.' })
      }
    })
  }

  private refreshNotes(id: number) {
    const request = ++this.notesRequest
    const since = Math.max(0, this.state.feed!.score.seq - DISPLAY_LIMIT)
    void this.backend.commentary(since).then(({ enabled, commentary }) => {
      if (id !== this.generation || request !== this.notesRequest) return
      const merged = { ...this.state.commentary }
      for (const note of commentary) {
        if (merged[note.seq]?.status !== 'ready') merged[note.seq] = note
      }
      this.update({ commentary: trimNotes(merged, this.state.feed!.score.seq),
        commentaryEnabled: enabled, commentaryError: null })
    }).catch(() => {
      if (id === this.generation && request === this.notesRequest) {
        this.update({ commentaryError: 'Commentary is currently unavailable.' })
      }
    })
  }
}
