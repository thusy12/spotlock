import { useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Elements, PaymentElement, useElements, useStripe } from '@stripe/react-stripe-js'
import { loadStripe } from '@stripe/stripe-js/pure'
import { QRCodeSVG } from 'qrcode.react'
import type { Offering } from './availability'
import { forgetHold, type Reservation } from './reservation'
import { attend, cancellation, checkout, money, receipt, ticketState, type Customer, type Receipt } from './orders'

const key = import.meta.env.VITE_STRIPE_PUBLISHABLE_KEY?.trim()
const configured = key?.startsWith('pk_test_')
const accessKey = (id: string) => 'spotlock.receipt:' + id

function CardPayment({ total, done, returnUrl }: Readonly<{ total: string; done: () => void; returnUrl: string }>) {
  const stripe = useStripe()
  const elements = useElements()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function pay(event: FormEvent) {
    event.preventDefault()
    if (!stripe || !elements || busy) return
    setBusy(true)
    setError('')
    try {
      const result = await stripe.confirmPayment({
        elements, confirmParams: { return_url: returnUrl }, redirect: 'if_required',
      })
      if (result.error) {
        setError(result.error.message || 'Card payment failed.')
        setBusy(false)
      } else {
        done()
      }
    } catch {
      setError('Connection interrupted. Check your order before trying again.')
      setBusy(false)
    }
  }
  return <form className="checkout" onSubmit={pay}>
    <h2>Test payment</h2>
    <p>Use a Stripe test card only. No real money will be charged.</p>
    <PaymentElement onLoadError={() => setError('Payment form unavailable. Check your Stripe test settings.')} />
    {error && <p role="alert" className="feedback">{error}</p>}
    <button type="submit" className="action" disabled={!stripe || !elements || busy}>
      {busy ? 'Processing…' : 'Pay ' + total}
    </button>
    <button type="button" disabled={busy} onClick={done}>Check order status</button>
  </form>
}

type Props = { base: string; slug: string; activity: Offering; reservation: Reservation }

export function Checkout({ base, slug, activity, reservation }: Readonly<Props>) {
  const { hold, selection } = reservation
  const tiers = selection.seat ? activity.priceTiers.filter(tier => tier.name === selection.seat?.zone) : activity.priceTiers
  const [choices, setChoices] = useState<number[]>(() => Array(hold.quantity).fill(0))
  const [stripe] = useState(() => configured ? loadStripe(key) : null)
  const navigate = useNavigate()
  const selected = choices.map(i => tiers[i])
  const order = useMutation({
    retry: false,
    mutationFn: async (guest: Customer) => {
      try {
        sessionStorage.setItem('spotlock.storageCheck', '1')
        sessionStorage.removeItem('spotlock.storageCheck')
      } catch {
        throw new Error('Enable browser storage to access your ticket before booking.')
      }
      const created = await checkout(base, hold.holdId, guest, selected.map(tier => tier.name))
      const details = { holdId: hold.holdId, token: created.token, activity: activity.name, date: selection.date,
        time: selection.time, zone: selection.timeZone, slug, offering: activity.id }
      sessionStorage.setItem(accessKey(created.order.id), JSON.stringify(details))
      return created.order
    },
    onSuccess(created) {
      if (created.status === 'CONFIRMED') navigate('/tickets/' + created.id, { replace: true })
    },
  })

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (order.isPending) return
    const fields = new FormData(event.currentTarget)
    const read = (name: string) => String(fields.get(name) ?? '').trim()
    order.mutate({ name: read('name'), email: read('email'), phone: read('phone') || null })
  }

  if (order.data) {
    const { id, total, currency, clientSecret } = order.data
    if (!stripe || !clientSecret) return <Link to={'/tickets/' + id}>Check order status</Link>
    const path = '/tickets/' + id
    return <Elements stripe={stripe} options={{ clientSecret }}>
      <CardPayment total={money(total, currency)} returnUrl={new URL(path, location.origin).href}
        done={() => navigate(path, { replace: true })} />
    </Elements>
  }

  if (!tiers.length || selected.some(tier => !tier)) return <p role="alert">No ticket prices available.</p>
  const currency = selected[0].price.currency
  const mixed = selected.some(tier => tier.price.currency !== currency)
  const amount = selected.reduce((sum, tier) => sum + tier.price.amount, 0)
  return <form className="checkout" onSubmit={submit}>
    <h2>Guest checkout</h2>
    <label>Full name<input name="name" required autoComplete="name" maxLength={200} pattern=".*\S.*" /></label>
    <label>Email address<input name="email" type="email" required autoComplete="email" maxLength={254} /></label>
    <label>Phone (optional)<input name="phone" type="tel" autoComplete="tel" maxLength={50} /></label>
    {choices.map((value, index) => <label key={hold.holdId + '-' + (index + 1)}>Ticket {index + 1}
      <select value={value} onChange={event => setChoices(choices.map((v, i) => i === index ? Number(event.target.value) : v))}>
        {tiers.map((tier, i) => <option key={tier.name} value={i}>{tier.name} · {money(tier.price.amount, tier.price.currency)}</option>)}
      </select>
    </label>)}
    {mixed ? <p role="alert">Choose tickets in the same currency.</p> : <strong>Total · {money(amount, currency)}</strong>}
    {amount > 0 && !configured && <p className="feedback">Card payments need Stripe test configuration. Free tickets are available without Stripe.</p>}
    {order.error && <p className="feedback" role="alert">{order.error.message}</p>}
    <button className="action" type="submit" disabled={order.isPending || mixed || (amount > 0 && !configured)}>
      {amount > 0 ? 'Continue to test payment' : 'Confirm free booking'}
    </button>
  </form>
}

const messages = {
  waiting: 'Waiting for payment confirmation',
  issuing: 'Preparing your tickets',
  ready: 'Your tickets are ready',
  expired: 'This hold has expired',
  refunded: 'Payment refunded',
  cancelled: 'Booking cancelled',
  failed: 'Booking not completed',
}

type Details = { emailLink: true; token: string } | { holdId: string; token: string; activity: string; date: string; time: string; zone: string; slug: string; offering: string }

function TicketList({ data, details }: Readonly<{ data: Receipt; details: Details }>) {
  const state = ticketState(data, Date.now())
  return <>
    <h2 role="status">{messages[state]}</h2>
    {'activity' in details && <p>{details.activity} · {details.date} · {details.time} ({details.zone})</p>}
    <p>Order {data.id}</p>
    <p>Total {money(data.total, data.currency)}</p>
    {state === 'ready' && data.tickets.map(ticket => <section key={ticket.position} className="ticket">
      <strong>Ticket {ticket.position} of {data.tickets.length}</strong>
      <QRCodeSVG value={ticket.qrPayload} size={220} marginSize={4} title={'Ticket ' + ticket.position} />
    </section>)}
    {state === 'ready' && <p>Save your tickets now. This tab can access them for 24 hours.</p>}
    {state === 'waiting' && 'slug' in details && <Link to={'/' + details.slug + '/' + details.offering}>Return to checkout</Link>}
  </>
}

function readDetails(orderId: string): Details | null {
  try {
    const token = sessionStorage.getItem('spotlock.email:' + orderId)
    return token ? { emailLink: true, token } : JSON.parse(sessionStorage.getItem(accessKey(orderId)) || 'null')
  } catch {
    return null
  }
}

type CancellationProps = { base: string; order: Receipt; token: string }

function CancelBooking({ base, order, token }: Readonly<CancellationProps>) {
  const client = useQueryClient()
  const [review, setReview] = useState(Boolean(order.awaitingReply))
  const attendance = useMutation({
    mutationFn: () => attend(base, order.id, token),
    onSuccess: () => {
      setReview(false)
      void client.invalidateQueries({ queryKey: ['receipt', order.id] })
    },
  })
  const cancelled = order.status === 'CANCELLED'
  const key = ['cancellation', order.id]
  const preview = useQuery({
    queryKey: key, enabled: review || cancelled, gcTime: 0, staleTime: 0,
    queryFn: async () => {
      const result = await cancellation(base, order.id, token)
      if (result.cancelled && !cancelled) {
        await client.invalidateQueries({ queryKey: ['receipt', order.id] })
      }
      return result
    },
    refetchInterval: state => state.state.data?.cancelled && !state.state.data.refunded
      && !order.offlineMethod && state.state.data.refund > 0 ? 15000 : false,
  })
  const confirm = useMutation({
    mutationFn: (amount: number) => cancellation(base, order.id, token, amount),
    onSuccess: async result => {
      await client.cancelQueries({ queryKey: ['receipt', order.id] })
      client.setQueryData(key, result)
      client.setQueryData(['receipt', order.id], { ...order, status: 'CANCELLED', tickets: [] })
      void client.invalidateQueries({ queryKey: ['availability'] })
    },
  })
  if (!review && !cancelled) return <>
    {(order.attending || attendance.isSuccess) && <p role="status">Attendance confirmed.</p>}
    <button type="button" className="review-cancel"
    onClick={() => setReview(true)}>Review cancellation</button></>
  const quote = preview.data
  if (quote?.cancelled) {
    const label = order.offlineMethod ? 'Contact the venue for your refund of' : quote.refunded ? 'Refund processed' : 'Refund pending'
    return <p role="status">{quote.refund === 0 ? 'No refund is due.' : label + ' ' + money(quote.refund, quote.currency)}</p>
  }
  return <section className="cancel-panel">
    {preview.isPending && <p role="status">Checking refund...</p>}
    {preview.error && <p role="alert">{preview.error.message}</p>}
    {confirm.error && <p role="alert">{confirm.error.message}</p>}
    {quote && !cancelled && !confirm.error && <>
      <h2>{order.awaitingReply ? 'Can you still attend?' : 'Cancel the entire booking?'}</h2>
      {order.offlineMethod && quote.refund > 0 && <p>Contact the venue for your in-person refund.</p>}
      <p>All tickets will become invalid. This cannot be undone.</p>
      {quote.policy && <p>Full refund at least {quote.policy.freeUntilHoursBefore} hours before the session,
        then {quote.policy.partialRefundPercent}% until {quote.policy.partialUntilHoursBefore} hours before it starts.
        No refund after that.</p>}
      <strong>Refund under the cancellation policy {money(quote.refund, quote.currency)}</strong>
      <button className="confirm-cancel" type="button" disabled={confirm.isPending || attendance.isPending || preview.isFetching || preview.isError}
        onClick={() => confirm.mutate(quote.refund)}>{order.awaitingReply ? 'Release all spots' : 'Confirm cancellation'}</button>
    </>}
    {attendance.error && <p role="alert">{attendance.error.message}</p>}
    {!cancelled && order.awaitingReply && <button type="button" disabled={confirm.isPending || attendance.isPending}
      onClick={() => attendance.mutate()}>Confirm attendance</button>}
    {!cancelled && !order.awaitingReply && <button type="button" disabled={confirm.isPending}
      onClick={() => { setReview(false); confirm.reset() }}>Keep booking</button>}
  </section>
}

type TicketPageProps = { base: string; link: { id: string; token: string } | null }

export function TicketPage({ base, link }: Readonly<TicketPageProps>) {
  const { orderId = '' } = useParams()
  const details: Details | null = link?.id === orderId ? { emailLink: true, token: link.token } : readDetails(orderId)
  const query = useQuery({
    queryKey: ['receipt', orderId], enabled: Boolean(details?.token),
    queryFn: async ({ signal }) => {
      if (!details) throw new Error('Missing order access.')
      const data = await receipt(base, orderId, details.token, signal, link?.id === orderId)
      if ('holdId' in details && data.status !== 'PENDING_PAYMENT') forgetHold(base, details.slug, details.offering, details.holdId)
      return data
    },
    refetchInterval: query => {
      const data = query.state.data
      if (!data || query.state.error) return false
      return ['waiting', 'issuing'].includes(ticketState(data, Date.now())) ? 2000 : false
    },
  })
  return <main className="wrap receipt">
    <Link to="/" className="brand">Spotlock</Link>
    {!details && <p>Open your ticket in the checkout tab or reopen the email link with browser storage enabled.</p>}
    {details && query.isPending && <p role="status">Checking your order…</p>}
    {details && query.data && <TicketList details={details} data={query.data} />}
    {details && query.data && (query.data.status === 'CANCELLED' || ticketState(query.data, Date.now()) === 'ready') &&
      <CancelBooking key={orderId} base={base} order={query.data} token={details.token} />}
    {query.isError && <p role="alert">{query.error.message}</p>}
    {details && <button type="button" className="action" onClick={() => query.refetch()}>Refresh order</button>}
    <Link to={details && 'slug' in details ? '/' + details.slug : '/'}>Back to activities</Link>
  </main>
}
