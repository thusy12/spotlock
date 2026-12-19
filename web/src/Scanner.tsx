import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { AuthProvider, useAuth } from 'react-oidc-context'
import { WebStorageStateStore } from 'oidc-client-ts'
import { useQuery } from '@tanstack/react-query'
import { loadSchedule } from './schedule'
import type { ReportSlot } from './booking'
import { cachedRoster, checkIn, manifest, NetworkError, offlineScan, remember, syncPending } from './scans'
import type { Result, Roster, Scan } from './scans'
import { ScanCamera } from './ScanCamera'
import './scanner.css'

const authority = import.meta.env.VITE_OIDC_AUTHORITY || 'http://localhost:8081/realms/spotlock'
const callback = location.origin + '/scan'
const titles = { VALID: 'Welcome in', INVALID: 'Invalid ticket', WRONG_EVENT: 'Wrong session', ALREADY_USED: 'Already used' }

function accountKey(base: string, subject: string, token: string) {
  try {
    // Separate local rosters by login and business. The server validates every request independently.
    const claims = JSON.parse(atob(token.split('.')[1].replaceAll('-', '+').replaceAll('_', '/')))
    return claims.tenant_id ? JSON.stringify(['spotlock.scan', base, authority, subject, claims.tenant_id]) : null
  } catch { return null }
}

function deviceId() {
  const id = localStorage.getItem('spotlock.device') || crypto.randomUUID()
  localStorage.setItem('spotlock.device', id)
  return id
}

function time(value: string, timeZone: string) {
  return new Date(value).toLocaleString('en-GB', { timeZone, dateStyle: 'medium', timeStyle: 'short' })
}

function ResultCard({ result, zone }: Readonly<{ result: Result; zone: string }>) {
  return <div role="status" className="scan-result" data-result={result.result}>
    <strong>{titles[result.result]}</strong>
    {result.name && <p>{result.name} &middot; Ticket {result.position} &middot; {result.orderId?.slice(0, 8)}</p>}
    {result.usedAt && <p>{result.door} &middot; {time(result.usedAt, zone)}</p>}
    {result.provisional && <p>Offline admission. Waiting for sync.</p>}
    {result.result === 'INVALID' && <p>Check the session and refresh the ticket list.</p>}
  </div>
}

function Door({ base, token, account }: Readonly<{ base: string; token: string; account: string }>) {
  const auth = useAuth()
  const [roster, setRoster] = useState(() => cachedRoster(account))
  const [door, setDoor] = useState('Main entrance')
  const [selected, setSelected] = useState(roster?.slot.id ?? '')
  const [search, setSearch] = useState('')
  const [from, setFrom] = useState('')
  const [result, setResult] = useState<Result>()
  const [error, setError] = useState('')
  const [online, setOnline] = useState(navigator.onLine)
  const [busy, setBusy] = useState(false)
  const locked = useRef(false)
  const report = useQuery({
    queryKey: ['scanner-schedule', account, from],
    queryFn: ({ signal }) => loadSchedule(base, token, from, signal),
    enabled: online && auth.isAuthenticated, gcTime: 0,
  })
  const sessions = report.data?.slots.filter(s => s.status === 'OPEN' && Date.parse(s.endsAt) > Date.now()) ?? []
  const choice = sessions.find(s => s.id === selected)
  const pending = roster?.pending.length ?? 0
  const canSwitch = !pending && !roster?.conflicts.length
  const ended = !!roster && Date.parse(roster.slot.endsAt) <= Date.now()

  function save(data: Roster) {
    localStorage.setItem(account, JSON.stringify(data))
    setRoster({ ...data })
  }

  async function task(work: (data: Roster | null) => Promise<void>) {
    if (locked.current) return
    locked.current = true
    setBusy(true)
    setError('')
    try {
      const run = () => work(cachedRoster(account))
      if (navigator.locks) await navigator.locks.request(account, run)
      else await run()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not save this scan. Please retry.')
    } finally {
      setBusy(false)
      locked.current = false
    }
  }

  function sync(slot?: ReportSlot) {
    void task(async data => {
      if (!slot && !data) return
      if (data?.pending.length) {
        await syncPending(data, scan => checkIn(base, token, scan), () => save(data))
        setResult(previous => previous?.provisional ? undefined : previous)
      }
      const current = slot ?? data!.slot
      const same = data?.slot.id === current.id
      if (!same && data?.conflicts.length) throw new Error('Review conflicts before changing sessions.')
      const tickets = await manifest(base, token, current.id)
      save({ slot: current, zone: same ? data!.zone : report.data!.timeZone, tickets,
        synced: new Date().toISOString(), pending: [], conflicts: same ? data!.conflicts : [] })
      if (!same) { setSearch(''); setResult(undefined) }
    })
  }

  const retry = useRef(() => sync())
  retry.current = () => sync()
  useEffect(() => {
    const network = () => {
      setOnline(navigator.onLine)
      if (navigator.onLine && auth.isAuthenticated) retry.current()
    }
    const update = (event: StorageEvent) => {
      if (event.key === account) setRoster(cachedRoster(account))
    }
    window.addEventListener('online', network)
    window.addEventListener('offline', network)
    window.addEventListener('storage', update)
    network()
    const interval = setInterval(() => {
      if (navigator.onLine && auth.isAuthenticated && !document.hidden) retry.current()
    }, 30000)
    return () => {
      clearInterval(interval)
      window.removeEventListener('online', network)
      window.removeEventListener('offline', network)
      window.removeEventListener('storage', update)
    }
  }, [account, auth.isAuthenticated])

  function submit(input: { payload: string } | { ticketId: string }) {
    void task(async data => {
      setResult(undefined)
      if (!data || data.slot.id !== roster?.slot.id || Date.parse(data.slot.endsAt) <= Date.now()) {
        throw new Error('Download an active session before scanning.')
      }
      if (!door.trim()) throw new Error('Enter a door name.')
      const scan: Scan = { ...input, key: crypto.randomUUID(), slotId: data.slot.id,
        deviceId: deviceId(), door: door.trim(), scannedAt: new Date().toISOString() }
      if (navigator.onLine && auth.isAuthenticated) {
        try {
          // Flush any earlier admissions before checking another ticket.
          await syncPending(data, item => checkIn(base, token, item), () => save(data))
          const response = await checkIn(base, token, scan)
          remember(data, response)
          if (response.result === 'VALID' && !data.tickets.some(t => t.ticketId === response.ticketId)) {
            // Tickets issued after the last download should appear in the count immediately.
            data.tickets = await manifest(base, token, data.slot.id).catch(() => data.tickets)
          }
          save(data)
          setResult(response)
          return
        } catch (e) {
          if (!(e instanceof NetworkError)) throw e
        }
      }
      const response = await offlineScan(data, scan)
      save(data)
      setResult(response)
    })
  }

  const term = search.trim().toLowerCase()
  const matches = term && roster ? roster.tickets.filter(t =>
    t.name.toLowerCase().includes(term) || t.orderId.includes(term)).slice(0, 12) : []
  return <>
    <div className="scan-line"><Link to="/console">&lsaquo; Console</Link>
      <span className="connect" data-online={online}>{online ? 'Online' : 'Offline'} &middot; {pending} pending</span></div>
    <h1>Ticket scanner</h1>
    <label>Week starting<input type="date" value={from || report.data?.from || ''}
      disabled={busy || !canSwitch || !online} onChange={e => setFrom(e.target.value)} /></label>
    <div className="scan-line">
      <select aria-label="Session" value={selected} disabled={busy || !canSwitch || !online}
        onChange={e => setSelected(e.target.value)}>
        <option value="">Choose a session</option>
        {sessions.map(s => <option key={s.id} value={s.id}>{s.name} &middot; {time(s.startsAt, report.data!.timeZone)}</option>)}
        {roster && !sessions.some(s => s.id === roster.slot.id) && <option value={roster.slot.id}>{roster.slot.name}</option>}
      </select>
      <button type="button" disabled={busy || !online || !auth.isAuthenticated || (!choice && !roster)}
        onClick={() => sync(choice)}>{choice && roster?.slot.id !== choice.id ? 'Download' : 'Sync now'}</button>
    </div>
    {report.isSuccess && !sessions.length && !roster && <p>No upcoming sessions for this week.</p>}
    {report.error && online && <p role="alert">{report.error.message}</p>}
    {error && <p role="alert">{error}</p>}
    {!auth.isAuthenticated && <button type="button" onClick={() => auth.signinRedirect()}>Sign in again to sync</button>}
    {!roster && <p className="scan-hint">Download a session while online to scan at the door without a connection.</p>}
    {roster && <>
      <div className="scan-line scan-info"><div><h2>{roster.slot.name}</h2>
        <p>{time(roster.slot.startsAt, roster.zone)} &middot; {roster.zone}</p></div>
        <strong>{roster.tickets.filter(t => t.usedAt).length} / {roster.slot.capacity}<small>checked in</small></strong>
      </div>
      <p className="scan-hint">Last sync {time(roster.synced, roster.zone)} &middot; {roster.tickets.length} tickets</p>
      {!!roster.conflicts.length && <div role="alert"><strong>Review offline conflicts</strong>
        {roster.conflicts.map((message, i) => <p key={i}>{message}</p>)}
        <button type="button" disabled={busy} onClick={() => task(async current => {
          if (current) save({ ...current, conflicts: [] })
        })}>Mark reviewed</button>
      </div>}
      {ended ? <p role="status">Session ended. Sync any pending admissions.</p> :
        selected !== roster.slot.id ? <p role="status">Download the selected session before scanning.</p> : <>
          <label>Door<input value={door} maxLength={80} onChange={e => setDoor(e.target.value)} /></label>
          {result && <ResultCard result={result} zone={roster.zone} />}
          <ScanCamera submit={payload => submit({ payload })} disabled={busy || !door.trim()} />
          <label>Find a guest<input type="search" placeholder="Name or booking reference"
            value={search} onChange={e => setSearch(e.target.value)} /></label>
          {term && !matches.length && <p>No matching tickets in this list.</p>}
          {matches.map(t => <div className="scan-line" key={t.ticketId}>
            <span>{t.name}<small>{t.orderId.slice(0, 8)} &middot; Ticket {t.position}</small></span>
            {t.usedAt ? <small>{t.door} &middot; {time(t.usedAt, roster.zone)}</small> :
              <button type="button" disabled={busy || !door.trim()} onClick={() => submit({ ticketId: t.ticketId })}>Check in</button>}
          </div>)}
        </>}
      <button type="button" disabled={busy || !canSwitch} onClick={() => task(async current => {
        if (current?.pending.length || current?.conflicts.length) throw new Error('Sync and review this list first.')
        localStorage.removeItem(account)
        setRoster(null)
        setResult(undefined)
        setSelected('')
      })}>Remove downloaded list</button>
    </>}
  </>
}

function Access({ base }: Readonly<{ base: string }>) {
  const auth = useAuth()
  if (auth.isLoading || auth.activeNavigator) return <p>Opening scanner...</p>
  const user = auth.user
  if (!user || (!auth.isAuthenticated && navigator.onLine)) return <>
    <h1>Ticket scanner</h1>
    <button type="button" className="scan-primary" onClick={() => auth.signinRedirect()}>Sign in with Keycloak</button>
  </>
  const key = accountKey(base, user.profile.sub, user.access_token)
  return key ? <Door key={key} account={key} base={base} token={user.access_token} /> :
    <p role="alert">Your account needs a business assignment.</p>
}

export default function Scanner({ base }: Readonly<{ base: string }>) {
  const [store] = useState(() => new WebStorageStateStore({ store: sessionStorage }))
  const [shell, setShell] = useState('')
  useEffect(() => {
    const link = document.createElement('link')
    link.rel = 'manifest'
    link.href = '/scan.webmanifest'
    document.head.appendChild(link)
    const title = document.title
    document.title = 'Ticket scanner | Spotlock'
    if (import.meta.env.PROD && 'serviceWorker' in navigator) {
      navigator.serviceWorker.register('/scan-sw.js', { scope: '/scan' })
        .then(() => navigator.serviceWorker.ready)
        .then(() => setShell('Scanner saved for offline use'))
        .catch(() => setShell('Keep this tab open. Offline reload is unavailable.'))
    } else setShell('Offline reload requires a production build on HTTPS or localhost.')
    return () => { link.remove(); document.title = title }
  }, [])
  return <div className="scanner"><main>
    <AuthProvider authority={authority} client_id="spotlock-web" redirect_uri={callback} post_logout_redirect_uri={callback}
      scope="openid profile" userStore={store} onSigninCallback={() => history.replaceState(history.state, '', '/scan')}>
      <Access base={base} />
    </AuthProvider>
    <small>{shell}</small>
  </main></div>
}
