import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import App from '../src/App'
import { api, HttpError } from '../src/api'
import { fromSnapshot } from '../src/feed'
import { saveScorecard } from '../src/scorecardCache'
import { ball, match, score } from './fixtures'

let socket: TestSocket
class TestSocket {
  static CLOSING = 2
  readyState = 1
  constructor() {
    socket = this
    queueMicrotask(() => this.onopen())
  }
  onopen = () => {}
  onmessage = (_event: { data: string }) => {}
  close() { this.readyState = 3 }
}

function fan() {
  sessionStorage.setItem('krikbuzz.session', JSON.stringify({
    token: crypto.randomUUID(), user: { id: 'fan', name: 'Test', role: 'fan' },
  }))
}

beforeEach(() => {
  vi.stubGlobal('WebSocket', TestSocket)
  vi.spyOn(api, 'matches').mockResolvedValue([match])
  vi.spyOn(api, 'score').mockResolvedValue(score)
  vi.spyOn(api, 'balls').mockResolvedValue({ balls: [ball(score.seq)] })
  vi.spyOn(api, 'commentary').mockResolvedValue({ enabled: false, commentary: [] })
  vi.spyOn(api, 'leaders').mockResolvedValue([])
  vi.spyOn(api, 'chat').mockResolvedValue({ messages: [] })
})
afterEach(() => {
  cleanup()
  sessionStorage.clear()
  localStorage.clear()
  vi.unstubAllGlobals()
})

it('renders the real data shape, filters deliveries and shows separate commentary', async () => {
  render(<App />)
  expect(screen.getByLabelText('Loading deliveries')).toBeTruthy()
  await screen.findByText('Live')
  expect(screen.getByText('India')).toBeTruthy()
  expect(screen.getByText('Australia')).toBeTruthy()
  expect(screen.getByLabelText('42 runs, 2 wickets')).toBeTruthy()
  expect(screen.getByText('9.33')).toBeTruthy()
  act(() => socket.onmessage({ data: JSON.stringify({
    type: 'commentary', seq: score.seq, match_id: 'demo', line: 'Batter 2 adds 1 run!',
  }) }))
  expect(screen.getByText('Batter 2 adds 1 run!')).toBeTruthy()
  fireEvent.change(screen.getByLabelText('Filter deliveries'), { target: { value: 'Wickets' } })
  expect(screen.getByText(/No wickets in recent/)).toBeTruthy()
})

it('labels the server-rendered descriptions on history and live balls as automated', async () => {
  vi.mocked(api.balls).mockResolvedValue({ balls: [
    ball(score.seq, { automated_commentary: 'Batter 2 scores 4 runs. 1 no-ball extra.' }),
  ] })
  render(<App />)
  await screen.findByText('Live')
  expect(screen.getByText('Batter 2 scores 4 runs. 1 no-ball extra.')).toBeTruthy()
  act(() => socket.onmessage({ data: JSON.stringify({
    type: 'ball', ...ball(score.seq + 1, { automated_commentary: 'Dot ball for batter 3.' }),
  }) }))
  expect(screen.getByText('Dot ball for batter 3.')).toBeTruthy()
  expect(screen.getAllByText('Automated commentary')).toHaveLength(2)
  expect(screen.queryByLabelText('AI commentary')).toBeNull()
})

it('shows a retry action on a failed initial scoreboard fetch', async () => {
  vi.mocked(api.score).mockRejectedValueOnce(new Error('offline'))
  render(<App />)
  fireEvent.click(await screen.findByRole('button', { name: 'Retry' }))
  expect(await screen.findByText('Live')).toBeTruthy()
})

it('renders a saved score and deliveries with their timestamp on an offline reload', () => {
  const savedAt = Date.parse('2026-12-27T10:00:00Z')
  saveScorecard(match, fromSnapshot(score, [ball(score.seq, {
    automated_commentary: 'Batter 2 takes a single.',
  })]), savedAt)
  vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false)
  render(<App />)
  expect(screen.getByText(/Offline scorecard/).querySelector('time')?.dateTime).toBe(new Date(savedAt).toISOString())
  expect(screen.getByLabelText('Match scoreboard')).toBeTruthy()
  expect(screen.getByLabelText('42 runs, 2 wickets')).toBeTruthy()
  expect(screen.getByText('Batter 2 takes a single.')).toBeTruthy()
  expect(screen.queryByText('Live')).toBeNull()
  expect(api.score).not.toHaveBeenCalled()
})

it.each([true, false])('locks the current prediction after a server conflict (duplicate=%s)', async duplicate => {
  fan()
  const post = vi.spyOn(api, 'predict').mockRejectedValue(new HttpError(409, duplicate))
  render(<App />)
  await screen.findByText('Live')
  fireEvent.click(screen.getByRole('radio', { name: '6-10' }))
  fireEvent.click(screen.getByRole('button', { name: 'Submit prediction' }))
  const locked = await screen.findByRole('button', { name: 'Prediction locked' })
  expect(locked.hasAttribute('disabled')).toBe(true)
  expect(post).toHaveBeenCalledWith(expect.any(String), { cycle: 11, innings: 1, over: 5 }, '6-10')
  expect(screen.getByText(duplicate ? /already predicted/ : /over has locked/)).toBeTruthy()
})

it('clears a stale selection when the next over starts with an illegal delivery', async () => {
  fan()
  render(<App />)
  await screen.findByText('Live')
  const choice = screen.getByRole('radio', { name: '0-5' }) as HTMLInputElement
  fireEvent.click(choice)
  expect(choice.checked).toBe(true)
  act(() => socket.onmessage({ data: JSON.stringify({ type: 'ball',
    ...ball(score.seq + 1, { over_no: 5, ball_no: 1, is_legal: false, bat_runs: 0, wide_runs: 1 }) }) }))
  expect(choice.checked).toBe(false)
  expect(screen.getByRole('button', { name: 'Submit prediction' }).hasAttribute('disabled')).toBe(true)
})

it('renders an authoritative leaderboard and handles live invalidation', async () => {
  vi.mocked(api.leaders).mockRejectedValueOnce(new Error('network'))
  render(<App />)
  await screen.findByText('Leaderboard is unavailable.')
  vi.mocked(api.leaders).mockResolvedValue([{ user_id: 'a', name: 'Leader', score: 13 }])
  act(() => socket.onmessage({ data: JSON.stringify({ type: 'leaderboard', match_id: 'demo', after_seq: score.seq }) }))
  expect(await screen.findByText('13 pts')).toBeTruthy()
  expect(screen.queryByText('Leaderboard is unavailable.')).toBeNull()
})

it.each([
  [422, /rejected by moderation/],
  [429, /5 requests in 10 seconds/],
  [503, /Moderation is unavailable/],
] as const)('shows chat failure %s and keeps unsent text', async (code, text) => {
  fan()
  vi.spyOn(api, 'sendChat').mockRejectedValue(new HttpError(code))
  render(<App />)
  await screen.findByText('Live')
  fireEvent.click(screen.getByRole('button', { name: 'Fan chat' }))
  const area = screen.getByLabelText('Message') as HTMLTextAreaElement
  fireEvent.change(area, { target: { value: 'Good fielding!' } })
  fireEvent.click(screen.getByRole('button', { name: 'Send' }))
  expect(await screen.findByText(text)).toBeTruthy()
  expect(area.value).toBe('Good fielding!')
})

it('displays only the returned answer and clears it on unavailability', async () => {
  fan()
  const ask = vi.spyOn(api, 'ask').mockResolvedValueOnce({ answer: 'The score is 42/2 after 4.3 overs.' })
    .mockRejectedValueOnce(new HttpError(503))
  render(<App />)
  await screen.findByText('Live')
  fireEvent.click(screen.getByRole('button', { name: 'Ask the match' }))
  const area = screen.getByLabelText('Question')
  const submit = () => {
    fireEvent.change(area, { target: { value: 'Current score?' } })
    fireEvent.submit(area.closest('form')!)
  }
  submit()
  expect(await screen.findByText('The score is 42/2 after 4.3 overs.')).toBeTruthy()
  await waitFor(() => expect((area as HTMLTextAreaElement).value).toBe(''))
  submit()
  expect(await screen.findByText(/Ask the match is unavailable/)).toBeTruthy()
  expect(screen.queryByText(/The score is 42/)).toBeNull()
  expect(ask).toHaveBeenCalledTimes(2)
})
