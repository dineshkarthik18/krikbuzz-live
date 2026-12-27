import { useState } from 'react'
import { ChevronDown, Filter, RefreshCw, Sparkles, WifiOff } from 'lucide-react'
import australia from 'flag-icons/flags/4x3/au.svg'
import india from 'flag-icons/flags/4x3/in.svg'
import { runsOn as runs } from './feed'
import type { Ball, Connection, MatchCentre, Score } from './types'

const flags: Record<string, string> = { india, australia }
const connectionText: Record<Connection, string> = {
  live: 'Live',
  connecting: 'Connecting',
  loading: 'Loading',
  'catching-up': 'Catching up',
  reconnecting: 'Reconnecting',
  offline: 'Offline',
}

function Team({ name }: { name: string }) {
  const flag = flags[name.toLowerCase()]
  return <span className="team">{flag && <img alt="" src={flag} />}{name}</span>
}

function count(value: number, noun: string) {
  return value + ' ' + noun + (value === 1 ? '' : 's')
}

function describe(ball: Ball): string {
  if (ball.automated_commentary) return ball.automated_commentary
  const batter = 'Batter ' + ball.batter_id
  const extras = [
    [ball.wide_runs, 'wide'], [ball.no_ball_runs, 'no-ball extra'],
    [ball.bye_runs, 'bye'], [ball.leg_bye_runs, 'leg-bye'],
  ] as const
  const extra = extras.filter(([value]) => value > 0)
    .map(([value, label]) => count(value, label)).join(', ')
  if (ball.is_wicket) {
    return 'Wicket! ' + batter + ' is out' + (runs(ball) ? ' · ' + count(runs(ball), 'run') : '')
  }
  if (extra) {
    const total = extra + (ball.bat_runs ? ' + ' + count(ball.bat_runs, 'run') + ' off the bat' : '')
    if (ball.wide_runs) return 'Wide · ' + count(ball.wide_runs, 'extra')
    if (ball.no_ball_runs) return 'No-ball · ' + count(runs(ball), 'run') + ' added'
    return total + ' added'
  }
  switch (ball.bat_runs) {
    case 0: return 'Dot ball to batter ' + ball.batter_id
    case 1: return batter + ' takes a single'
    case 2: return batter + ' takes two'
    case 4: return 'Four! ' + batter + ' scores 4 runs'
    case 6: return 'Six! ' + batter + ' scores 6 runs'
    default: return batter + ' scores ' + count(ball.bat_runs, 'run')
  }
}

function Result({ ball }: { ball: Ball }) {
  const result = ball.is_wicket ? 'W' : ball.wide_runs ? 'Wd' : ball.no_ball_runs ? 'Nb'
    : ball.bye_runs ? 'B' : ball.leg_bye_runs ? 'Lb' : String(ball.bat_runs)
  return <span className={'ball-token result-' + result} title={describe(ball)}>{result}</span>
}

function sameInnings(ball: Ball, other: Ball | Score) {
  return ball.demo_cycle === other.demo_cycle && ball.innings === other.innings
}

function sameOver(ball: Ball, prev?: Ball) {
  return !!prev && sameInnings(ball, prev) && ball.over_no === prev.over_no
}

function Recent({ balls, score }: { balls: Ball[]; score: Score }) {
  const recent = balls.filter(ball => sameInnings(ball, score)).slice(0, 12).reverse()
  const totalRuns = recent.reduce((sum, ball) => sum + runs(ball), 0)
  const wickets = recent.filter(ball => ball.is_wicket).length
  return (
    <div className="recent">
      <span className="recent-label">Recent balls</span>
      <div className="recent-window">
        <ol aria-label="Recent deliveries, newest last">
          {recent.map((ball, i) => (
            <li key={ball.seq} className={i && !sameOver(ball, recent[i - 1]) ? 'new-over' : ''}>
              <Result ball={ball} />
            </li>
          ))}
        </ol>
      </div>
      {!!recent.length && <div className="recent-total">
        <b>{count(totalRuns, 'run')}</b>
        {!!wickets && <> · {count(wickets, 'wicket')}</>} in {recent.length} {recent.length === 1 ? 'delivery' : 'deliveries'}
      </div>}
    </div>
  )
}

export function ScoreHero({ centre }: { centre: MatchCentre }) {
  const { score, match, connection, scoreUpdatedAt, error, retry, firstInningsRuns } = centre
  const interrupted = connection === 'offline' || connection === 'reconnecting'
  const stale = score && scoreUpdatedAt !== null && connection !== 'live' ? new Date(scoreUpdatedAt) : null
  return (
    <section className="hero panel" aria-label={connection === 'live' ? 'Live scoreboard' : 'Match scoreboard'} id="match">
      <div className="floodlights">
        <div className="meta-line">
          <span className={'connection status-' + connection} role="status">
            {interrupted ? <WifiOff size={13} /> : <i />}{connectionText[connection]}
          </span>
          {score && <>
            <span>T20</span><i className="separator" />
            <span>{score.innings === 1 ? '1st' : '2nd'} innings</span>
            {score.innings === 2 && firstInningsRuns !== null && <>
              <i className="separator" /><span>Target {firstInningsRuns + 1}</span>
            </>}
          </>}
        </div>
        {match && score ? <>
          <h1 className="teams"><Team name={match.team_a} /><span className="versus">vs</span><Team name={match.team_b} /></h1>
          <div className="score-line">
            <div className="score" aria-label={count(score.runs, 'run') + ', ' + count(score.wickets, 'wicket')}>
              {score.runs}<span>/</span>{score.wickets}
            </div>
            <div className="metric"><span>Overs</span><b>{score.overs}</b></div>
            <div className="metric"><span>Run rate</span><b>{score.run_rate.toFixed(2)}</b></div>
          </div>
        </> : error || interrupted ? (
          <h1 className="teams">Waiting for the match</h1>
        ) : <div className="hero-loading"><span /><span /></div>}
      </div>
      {(error || interrupted || connection === 'catching-up') && (
        <div className="reconnect" role="status">
          <span>{error || (connection === 'catching-up' ? 'Restoring missed deliveries…' :
            'Live updates interrupted. Reconnecting automatically…')}</span>
          {(error || interrupted) && <button type="button" onClick={retry}><RefreshCw size={15} /> Retry</button>}
        </div>
      )}
      {stale && <p className="score-as-of" role="status">
        {connection === 'offline' ? 'Offline scorecard' : 'Last verified score'} · As of{' '}
        <time dateTime={stale.toISOString()}>{stale.toLocaleString()}</time>
      </p>}
      {score && <Recent balls={centre.balls} score={score} />}
    </section>
  )
}

// Work backwards from the authoritative snapshot only while history is contiguous.
// No scores are guessed for earlier innings or across a gap in the recent window.
function scoreAfter(balls: Ball[], score: Score | null) {
  const totals = new Map<number, string>()
  if (!score) return totals
  let { seq, runs: total, wickets } = score
  for (const ball of balls) {
    if (ball.seq !== seq || !sameInnings(ball, score)) break
    totals.set(seq, total + '/' + wickets)
    total -= runs(ball)
    if (ball.is_wicket) wickets--
    seq--
  }
  return totals
}

const filters = ['All balls', 'Boundaries', 'Wickets', 'Extras'] as const

export function BallFeed({ centre }: { centre: MatchCentre }) {
  const { balls, score, commentary, commentaryError } = centre
  const [filter, setFilter] = useState<string>(filters[0])
  const totals = scoreAfter(balls, score)
  const visible = balls.filter(ball => {
    if (filter === 'Boundaries') return ball.bat_runs === 4 || ball.bat_runs === 6
    if (filter === 'Wickets') return ball.is_wicket
    if (filter === 'Extras') return runs(ball) > ball.bat_runs
    return true
  })
  if (centre.connection === 'loading' && !score) {
    return <div className="loading-feed" role="status" aria-label="Loading deliveries"><div /><div /><div /></div>
  }
  return (
    <section aria-label="Ball by ball feed">
      <div className="feed-tools">
        <h2>Ball by ball</h2>
        <label className="filter">
          <Filter size={15} />{filter}<ChevronDown size={14} />
          <select aria-label="Filter deliveries" value={filter} onChange={e => setFilter(e.target.value)}>
            {filters.map(option => <option key={option}>{option}</option>)}
          </select>
        </label>
      </div>
      {commentaryError && <p className="inline-error" role="status">{commentaryError}</p>}
      {!visible.length ? <p className="empty-feed">
        {balls.length ? 'No ' + filter.toLowerCase() + ' in recent deliveries.' : 'Waiting for deliveries…'}
      </p> : <ol className="feed-list">
        {visible.map((ball, i) => {
          const previous = visible[i - 1]
          const ai = commentary[ball.seq]
          return (
            <li key={ball.seq}>
              {!sameOver(ball, previous) && (
                <div className="over-strip">
                  <span>Over {ball.over_no + 1}</span>
                  {(!score || !sameInnings(ball, score)) && (
                    <span>Innings {ball.innings} · Cycle {ball.demo_cycle}</span>
                  )}
                  {i === 0 && centre.connection === 'live' && filter === filters[0] && <span className="latest">Latest</span>}
                </div>
              )}
              <div className="delivery">
                <span className="ball-number">{ball.over_no}.{ball.ball_no}</span>
                <Result ball={ball} />
                <div className="description">
                  {ball.automated_commentary && <small className="commentary-source">Automated commentary</small>}
                  {describe(ball)}
                  {ai && <div className="ai-line"><Sparkles size={14} aria-label="AI commentary" />
                    {ai.status === 'ready' && ai.line ? ai.line : ai.status === 'failed' ? 'Commentary unavailable' : 'Commentary pending…'}
                  </div>}
                </div>
                <span className="row-score">{totals.get(ball.seq)}</span>
              </div>
            </li>
          )
        })}
      </ol>}
    </section>
  )
}
