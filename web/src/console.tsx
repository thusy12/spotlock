import { useState } from 'react'
import { Link } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import { AuthProvider, useAuth } from 'react-oidc-context'
import { WebStorageStateStore } from 'oidc-client-ts'
import type { ReportSlot, SlotReport } from './booking'
import { loadSchedule, scheduleDays, shiftDate, totals } from './schedule'
import { BookingsPanel } from './BookingsPanel'
import './console.css'

const callback = location.origin + '/console'
const dateLabel = new Intl.DateTimeFormat('en-GB', { weekday: 'short', month: 'short', day: 'numeric', timeZone: 'UTC' })
const label = (date: string) => dateLabel.format(new Date(date + 'T00:00:00Z'))

function Session({ slot, clock }: Readonly<{ slot: ReportSlot; clock: Intl.DateTimeFormat }>) {
  const cancelled = slot.status === 'CANCELLED'
  return <article className="session" data-type={slot.type} data-slot={slot.id}>
    <time dateTime={slot.startsAt}>{clock.format(new Date(slot.startsAt))} ? {clock.format(new Date(slot.endsAt))}</time>
    <h3>{slot.name}</h3>
    <small>{slot.type === 'CLASS' ? 'Class' : 'Timed entry'}</small>
    {cancelled ? <p>Cancelled</p> : <>
      <progress aria-label="Booked spots" value={slot.sold} max={slot.capacity} />
      <p>{slot.sold} / {slot.capacity} booked ? {slot.held} held</p>
    </>}
  </article>
}

function Calendar({ report, week }: Readonly<{ report: SlotReport; week: boolean }>) {
  const days = scheduleDays(report, week)
  const stats = totals(days.flatMap(day => day.slots))
  const clock = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: report.timeZone })
  return <>
    <div className="console-summary">
      <p>{report.business} ? {report.timeZone}</p>
      <h1>{week ? label(report.from) + ' ? ' + label(shiftDate(report.to, -1)) : label(report.today)}</h1>
      <dl>{Object.entries({ Sessions: stats.sessions, 'Spots booked': stats.sold, 'On hold': stats.held,
        Occupancy: stats.occupancy + '%' }).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl>
    </div>
    <div className={week ? 'week-grid' : 'today-grid'}>
      {days.map(day => <section key={day.date} data-day={day.date}>
        <h2>{week ? label(day.date) : 'Today?s sessions'}</h2>
        {!day.slots.length && <p>No sessions</p>}
        {day.slots.map(slot => <Session key={slot.id} slot={slot} clock={clock} />)}
      </section>)}
    </div>
  </>
}

function Dashboard({ base }: Readonly<{ base: string }>) {
  const auth = useAuth()
  const [manage, setManage] = useState(false)
  const [week, setWeek] = useState(false)
  const [from, setFrom] = useState('')
  const user = auth.user
  const report = useQuery({
    queryKey: ['schedule', user?.profile.sub, user?.session_state, from],
    enabled: Boolean(auth.isAuthenticated && user),
    queryFn: ({ signal }) => loadSchedule(base, user!.access_token, from, signal),
    refetchInterval: 60000, staleTime: 0, gcTime: 0,
  })
  if (auth.isLoading || auth.activeNavigator) return <p role="status">Connecting to Keycloak?</p>
  if (!auth.isAuthenticated) return <section className="console-summary">
    <p>Owner console</p><h1>Your studio schedule</h1>
    {auth.error && <p role="alert">Sign-in failed. Please try again.</p>}
    <button className="action" type="button" onClick={() => auth.signinRedirect()}>Sign in with Keycloak</button>
  </section>
  return <>
    <div className="console-tools">
      <button type="button" aria-pressed={!week && !manage} onClick={() => { setManage(false); setWeek(false); setFrom('') }}>Today</button>
      <button type="button" aria-pressed={week && !manage} onClick={() => { setManage(false); setWeek(true) }}>Week</button>
      <button type="button" aria-pressed={manage} onClick={() => { setWeek(true); setManage(true) }}>Bookings</button>
      {week && report.data && <>
        <button type="button" onClick={() => setFrom(shiftDate(report.data.from, -7))}>Previous week</button>
        <button type="button" onClick={() => setFrom(shiftDate(report.data.from, 7))}>Next week</button>
      </>}
      {(!manage || report.error) && <button type="button" onClick={() => report.refetch()} disabled={report.isFetching}>Refresh</button>}
      <Link className="console-link" to="/scan">Scan tickets</Link>
      <button type="button" onClick={() => auth.signoutRedirect()}>Sign out</button>
    </div>
    {report.isPending && <p role="status">Loading schedule?</p>}
    {report.error && <p role="alert">{report.error.message}</p>}
    {manage && report.data && !report.error && user && <BookingsPanel report={report.data}
      base={base} token={user.access_token} account={user.profile.sub} />}
    {!manage && report.data && !report.error && <Calendar report={report.data} week={week} />}
  </>
}

export default function OwnerConsole({ base }: Readonly<{ base: string }>) {
  const [store] = useState(() => new WebStorageStateStore({ store: sessionStorage }))
  return <main className="console">
    <Link className="brand" to="/">Spotlock</Link>
    <AuthProvider authority={import.meta.env.VITE_OIDC_AUTHORITY || 'http://localhost:8081/realms/spotlock'}
      client_id="spotlock-web" redirect_uri={callback} post_logout_redirect_uri={callback}
      scope="openid profile" userStore={store} onSigninCallback={() => history.replaceState(history.state, '', '/console')}>
      <Dashboard base={base} />
    </AuthProvider>
  </main>
}
