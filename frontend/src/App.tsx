import { useState } from 'react'
import { LogOut, MessageSquare, Radio, Sparkles, Target, Trophy } from 'lucide-react'
import { useMatchCentre } from './useMatchCentre'
import { BallFeed, ScoreHero } from './MatchFeed'
import { AuthDialog, FanPanel, Leaderboard, Predictions } from './Fans'
import type { AuthMode } from './Fans'
import './style.css'

const views = {
  feed: { icon: Radio, label: 'Match centre', short: 'Feed' },
  predictions: { icon: Target, label: 'Predictions', short: 'Predict' },
  leaderboard: { icon: Trophy, label: 'Leaderboard', short: 'Ranks' },
  chat: { icon: MessageSquare, label: 'Fan chat', short: 'Chat' },
  ask: { icon: Sparkles, label: 'Ask the match', short: 'Ask' },
} as const
type View = keyof typeof views

export default function App() {
  const centre = useMatchCentre()
  const [dialog, setDialog] = useState<AuthMode | null>(null)
  const [view, setView] = useState<View>('feed')
  const [feed, setFeed] = useState<'feed' | 'ask' | 'chat'>('feed')
  const user = centre.user
  const login = () => setDialog('login')

  function select(next: View, scroll = false) {
    setView(next)
    if (next === 'feed' || next === 'chat' || next === 'ask') setFeed(next)
    if (scroll) {
      const target = document.getElementById(next === 'feed' ? 'top' : next)
      target?.focus({ preventScroll: true })
      target?.scrollIntoView?.({ block: 'nearest', behavior: 'instant' })
    }
  }

  function navigation(items: View[], kind: 'top-nav' | 'desktop-tabs' | 'mobile-tabs') {
    const mobile = kind === 'mobile-tabs'
    return (
      <nav className={kind} aria-label={kind === 'top-nav' ? 'Main' : 'Match sections'}>
        {items.map(key => {
          const { icon: Icon, label, short } = views[key]
          const selected = kind === 'desktop-tabs' ? key === feed :
            kind === 'top-nav' && (view === 'chat' || view === 'ask') ? key === 'feed' : key === view
          return <button key={key} aria-current={selected ? 'page' : undefined} onClick={() => select(key, kind === 'top-nav')}>
            <Icon size={18} />{mobile ? short : kind === 'desktop-tabs' && key === 'feed' ? 'Live feed' : label}
          </button>
        })}
      </nav>
    )
  }

  return <>
    <header className="site-header" id="top">
      <div className="frame header-inner">
        <a className="brand" href="#top" onClick={() => select('feed')}>
          <img src="/krikbuzz.svg" alt="" width="45" height="36" />Krikbuzz
        </a>
        {navigation(['feed', 'predictions', 'leaderboard'], 'top-nav')}
        <div className="account">
          {user ? <>
            <span className="account-name" title={user.name}>{user.name}</span>
            <button className="btn login" onClick={() => centre.logout()}><LogOut size={16} />Log out</button>
          </> : <>
            <button className="btn login" onClick={login}>Log in</button>
            <button className="btn primary" onClick={() => setDialog('signup')}>Sign up</button>
          </>}
        </div>
      </div>
    </header>
    <main className="frame">
      {centre.authNotice && <div className="notice auth-notice" role="status">{centre.authNotice}</div>}
      <ScoreHero centre={centre} />
      {navigation(['feed', 'predictions', 'leaderboard', 'chat', 'ask'], 'mobile-tabs')}
      <div className="content" data-view={view}>
        <div className="panel stream">
          {navigation(['feed', 'chat', 'ask'], 'desktop-tabs')}
          {feed === 'feed' ? <BallFeed centre={centre} /> :
            <FanPanel key={feed + (user?.id ?? '')} ask={feed === 'ask'} centre={centre} onLogin={login} />}
        </div>
        <aside className="side" aria-label="Fan predictions and rankings">
          <Predictions centre={centre} onLogin={login} />
          <Leaderboard centre={centre} />
        </aside>
      </div>
    </main>
    {dialog && <AuthDialog centre={centre} initial={dialog} close={() => setDialog(null)} />}
  </>
}
