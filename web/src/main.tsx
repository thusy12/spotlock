import { lazy, Suspense, StrictMode, useState, type FormEvent } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link, Route, Routes, useNavigate, useParams } from 'react-router-dom'
import { QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { Card, CardContent } from './components/ui/card'
import { availabilityUrl, capacityLabel, freeOfferings, getJson, groupDays, offeringsUrl, validSlug } from './availability'
import type { Availability, Offering } from './availability'
import { HoldSummary, ReserveControls, useReservation, type Picker } from './reservation'
import { useAdmission, WaitingRoom } from './WaitingRoom'
import { SeatPicker } from './SeatPicker'
import { Checkout, TicketPage } from './checkout'
import { emailTicket } from './orders'
import { JoinWaitlist, OfferPanel } from './WaitlistPanel'
import { offerLink } from './waitlist'
import './index.css'

const guestOnly = import.meta.env.VITE_GUEST_ONLY === 'true'
const Scanner = lazy(() => import('./Scanner'))
const OwnerConsole = lazy(() => import('./console'))
const base = import.meta.env.VITE_GATEWAY_URL || 'http://127.0.0.1:8080'
const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 15000 } } })

function Business({ slug }: { slug: string }) {
  const [editing, setEditing] = useState(false)
  const navigate = useNavigate()
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const name = String(new FormData(event.currentTarget).get('business')).trim().toLowerCase()
    if (validSlug(name)) {
      navigate('/' + name)
      setEditing(false)
    }
  }
  return editing ? <form onSubmit={submit}>
    <input aria-label="Business slug" name="business" required pattern="[a-z0-9]+(-[a-z0-9]+)*" defaultValue={slug} />
    <button type="submit" className="action">Open</button>
  </form> : <button type="button" className="business" onClick={() => setEditing(true)} aria-label={'Change business: ' + slug}>
    {slug.replaceAll('-', ' ')} <span aria-hidden="true">⌄</span>
  </button>
}

function Problem({ error, retry }: { error: Error; retry: () => void }) {
  return <div className="notice" role="alert">
    <p>{error instanceof TypeError ? 'Could not reach Spotlock. Check your connection.' : error.message}</p>
    <button type="button" className="action" onClick={retry}>Try again</button>
  </div>
}

function Agenda({ data, picker, seated }: Readonly<{ data: Availability; picker: Picker; seated: boolean }>) {
  const groups = groupDays(data)
  const [choice, setChoice] = useState('')
  const active = groups.has(choice) ? choice : [...groups.keys()][0]
  const clock = new Intl.DateTimeFormat('en-US', { timeZone: data.timeZone, hour: 'numeric', minute: '2-digit' })
  if (!active) return <p className="notice">No sessions are scheduled in the next 30 days.</p>
  return <>
    <div className="dates" aria-label="Session dates" role="group">
      {[...groups.entries()].map(([key, slots]) => {
        const start = new Date(slots[0].startsAt)
        const label = (format: Intl.DateTimeFormatOptions) => start.toLocaleDateString('en-GB', { ...format, timeZone: data.timeZone })
        return <button type="button" key={key} aria-label={key} aria-pressed={active === key} disabled={picker.pending}
          onClick={() => { setChoice(key); picker.select(null) }}>
          {label({ weekday: 'short' })}<strong>{label({ day: 'numeric' })}</strong>{label({ month: 'short' })}
        </button>
      })}
    </div>
    <div aria-live="polite">
      <div className="day"><strong>{active}</strong><span>{data.timeZone.replaceAll('_', ' ')}</span></div>
      <ul>{groups.get(active)!.map(slot => <li key={slot.slotId}>
        <button type="button" className="slot-choice" disabled={picker.pending}
          aria-pressed={picker.selection?.slot.slotId === slot.slotId}
          onClick={() => picker.select({ slot, date: active, time: clock.format(new Date(slot.startsAt)), timeZone: data.timeZone })}>
          <span><time dateTime={slot.startsAt}>{clock.format(new Date(slot.startsAt))}</time>
            <span className="end"> – {clock.format(new Date(slot.endsAt))}</span></span>
          <span className={'badge ' + (slot.remainingCapacity === 0 ? 'full' : slot.remainingCapacity <= 3 ? 'few' : '')}>
            {slot.remainingCapacity === 0 && !seated ? 'Full / Join waitlist' : capacityLabel(slot.remainingCapacity)}
          </span>
        </button>
      </li>)}</ul>
    </div>
  </>
}

function Schedule({ slug, activity }: { slug: string; activity: Offering }) {
  const seated = activity.type === 'SEATED_EVENT'
  const [offer, setOffer] = useState(invitation?.path === '/' + slug + '/' + activity.id ? invitation : null)
  const query = useQuery({
    queryKey: ['availability', slug, activity.id],
    queryFn: ({ signal }) => getJson<Availability>(availabilityUrl(base, slug, activity.id, new Date()), signal),
    refetchInterval: 30000,
  })
  const sale = query.data?.saleId ?? null
  const room = useAdmission(base, sale, !!sale)
  const picker = useReservation(base, slug, activity.id, room.admission)
  const waiting = sale && !room.admission && !picker.reservation
  return <Card><CardContent>
    <div className="flex items-center justify-between gap-3">
      <h2>{activity.name}</h2>
      <button type="button" onClick={() => query.refetch()} disabled={query.isFetching} className="refresh">
        <span aria-hidden="true">↻</span> {query.isFetching ? 'Updating' : 'Refresh'}
      </button>
    </div>
    <p className="subtitle">{activity.description}</p>
    {waiting && <WaitingRoom room={room} />}
    {!waiting && offer && <OfferPanel base={base} slug={slug} picker={picker} link={offer} dismiss={() => setOffer(null)} />}
    {!waiting && !offer && (picker.reservation
      ? <>
        <HoldSummary reservation={picker.reservation} expire={picker.expire} />
        <Checkout base={base} slug={slug} activity={activity} reservation={picker.reservation} />
      </>
      : <>
        {room.admission && <p role="status" className="feedback">You're in. Reserve before {new Date(room.entry.data!.expiresAt!).toLocaleTimeString()}.</p>}
        {query.isPending && <p role="status">Loading times…</p>}
        {query.isError && <Problem error={query.error} retry={query.refetch} />}
        {query.data && <Agenda data={query.data} picker={picker} seated={seated} />}
        {seated && <SeatPicker key={picker.selection?.slot.slotId} base={base} slug={slug} picker={picker} activity={activity} />}
        {!seated && (picker.selection?.slot.remainingCapacity === 0
          ? <JoinWaitlist key={picker.selection.slot.slotId} base={base} slug={slug} picker={picker} />
          : <ReserveControls picker={picker} capacity={query.data?.slots.find(
              slot => slot.slotId === picker.selection?.slot.slotId)?.remainingCapacity ?? 0} />)}
      </>)}
  </CardContent></Card>
}

function activityLabel(type: string) {
  if (type === 'SEATED_EVENT') return 'Seated event'
  return type === 'CLASS' ? 'Class' : 'Timed entry'
}

function Studio() {
  const { slug = import.meta.env.VITE_TENANT_SLUG || 'demo-studio', id } = useParams()
  const query = useQuery({
    queryKey: ['offerings', slug],
    select: guestOnly && !import.meta.env.VITE_STRIPE_PUBLISHABLE_KEY?.startsWith('pk_test_') ? freeOfferings : undefined,
    queryFn: ({ signal }) => getJson<Offering[]>(offeringsUrl(base, slug), signal),
  })
  const active = id ? query.data?.find(item => item.id === id) : query.data?.[0]
  return <>
    <header><div className="wrap flex justify-between items-center">
      <Link to="/" className="brand"><svg aria-hidden="true" width="34" height="34" viewBox="0 0 36 36">
        <rect width="36" height="36" rx="11" fill="#0f766e"/><path d="M10 14V9h16v5M26 22v5H10v-5" stroke="white" fill="none" strokeWidth="3"/>
        <circle cx="18" cy="18" r="4" fill="#fbbf24"/></svg>Spotlock</Link>
      {!guestOnly && <Link className="console-link" to="/console">Owner console</Link>}
      <Business key={slug} slug={slug} />
    </div></header>
    <main className="wrap">
      <section className="hero">
        <div><p>Session calendar</p><h1>Find your time</h1>
          <span>Explore activities and see available spots for the next 30 days.</span></div>
        <img alt="" src="/calendar.svg"/>
      </section>
      {query.isPending ? <p role="status">Loading activities…</p> :
        query.isError ? <Problem error={query.error} retry={query.refetch} /> :
        !query.data.length ? <p className="notice">This business has no published activities yet.</p> :
        <div className="layout">
          <nav aria-label="Activities">
            <h2>Activities</h2>
            {query.data.map(item => <Link key={item.id} to={'/' + slug + '/' + item.id}
              aria-current={active?.id === item.id ? 'page' : undefined}>
              <span>{item.name}<small>{activityLabel(item.type)} · {item.durationMinutes} min</small></span>
              <span aria-hidden="true">›</span>
            </Link>)}
          </nav>
          {active ? <Schedule key={slug + active.id} activity={active} slug={slug} /> :
            <p className="notice">Activity unavailable. Choose another activity.</p>}
        </div>}
    </main>
  </>
}

const invitation = offerLink(location.pathname, location.hash)
if (invitation) history.replaceState(history.state, '', location.pathname)
const emailLink = emailTicket(location.pathname, location.hash)
if (location.pathname.startsWith('/tickets/') && (location.search || location.hash)) {
  history.replaceState(history.state, '', location.pathname)
}

createRoot(document.getElementById('root')!).render(
  <StrictMode><QueryClientProvider client={client}><BrowserRouter><Routes>
    {guestOnly ? <Route path="/console" element={<Link to="/">Return to the calendar</Link>} /> :
      <Route path="/console" element={<Suspense fallback={<p>Loading console...</p>}><OwnerConsole base={base} /></Suspense>} />}
    {!guestOnly && <Route path="/scan" element={<Suspense fallback={<p>Opening scanner...</p>}><Scanner base={base} /></Suspense>} />}
    <Route path="/tickets/:orderId" element={<TicketPage base={base} link={emailLink} />} />
    <Route path="/:slug?/:id?" element={<Studio />} />
    <Route path="*" element={<Link to="/">Return to the calendar</Link>} />
  </Routes></BrowserRouter></QueryClientProvider></StrictMode>,
)
