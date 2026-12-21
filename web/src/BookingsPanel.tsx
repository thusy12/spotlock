import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { SlotReport } from './booking'
import { NoShowRisk } from './NoShowRisk'
import { BusinessReports } from './BusinessReports'
import { Suggestions } from './Suggestions'
import { WalkIn } from './WalkIn'
import { remind, loadBookings, resend, staffCancellation, type RefundChoice, type Booking } from './bookings'
import { money } from './orders'

type Props = { report: SlotReport; base: string; token: string; account: string }

function CancelBooking({ row, base, token, account }: Readonly<Omit<Props, 'report'> & { row: Booking }>) {
  const [choice, setChoice] = useState<RefundChoice | null>(null)
  const client = useQueryClient()
  const preview = useQuery({
    queryKey: ['staff-cancellation', account, row.id, choice],
    queryFn: () => staffCancellation(base, token, row.id, choice!),
    enabled: choice !== null, retry: false, gcTime: 0, refetchOnWindowFocus: false,
  })
  const cancel = useMutation({
    mutationFn: (amount: number) => staffCancellation(base, token, row.id, choice!, amount),
    retry: false,
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: ['orders', account] })
      void client.invalidateQueries({ queryKey: ['schedule', account] })
    },
  })
  if (!choice) return <button type="button" onClick={() => setChoice('POLICY')}>Cancel booking</button>
  if (cancel.isSuccess || preview.data?.cancelled) return <p role="status">Booking cancelled.</p>
  const quote = preview.data
  const error = cancel.error ?? preview.error
  return <div className="cancel-review">
    <strong>Cancel all {row.quantity} spots?</strong>
    {row.total > 0 && <select aria-label="Refund amount" value={choice} disabled={cancel.isPending}
      onChange={e => { cancel.reset(); setChoice(e.target.value as RefundChoice) }}>
      <option value="POLICY">Apply cancellation policy</option>
      <option value="FULL">Full refund</option>
    </select>}
    {preview.isPending && <p role="status">Checking refund...</p>}
    {error && <p role="alert">{error.message}</p>}
    {quote && !error && <>
      {row.offlineMethod && quote.refund > 0 && <p>Refund this payment manually at the venue.</p>}
      <p>Refund {money(quote.refund, quote.currency)}. All tickets will be invalidated.</p>
      <button type="button" disabled={cancel.isPending || preview.isFetching}
        onClick={() => cancel.mutate(quote.refund)}>Confirm cancellation</button>
    </>}
    <button type="button" disabled={cancel.isPending}
      onClick={() => { cancel.reset(); setChoice(null) }}>Keep booking</button>
  </div>
}

export function BookingsPanel({ report, base, token, account }: Readonly<Props>) {
  const [filter, setFilter] = useState('')
  const [search, setSearch] = useState('')
  const { from, timeZone } = report
  const query = useQuery({
    queryKey: ['orders', account, from, timeZone, filter],
    queryFn: ({ signal }) => loadBookings(base, token, from, timeZone, filter, signal),
    gcTime: 0, staleTime: 0, refetchInterval: 30000,
  })
  const send = useMutation({
    mutationFn: (id: string) => resend(base, token, id),
    onSuccess: () => query.refetch(),
  })
  const reminder = useMutation({
    mutationFn: (id: string) => remind(base, token, id),
    onSuccess: () => query.refetch(),
  })
  const names = new Map(report.slots.map(slot => [slot.id, slot.name]))
  const clock = new Intl.DateTimeFormat('en-GB', { timeZone, dateStyle: 'medium', timeStyle: 'short' })
  const matches = query.data?.filter(row =>
    [row.name, row.email, names.get(row.slotId), row.id].join(' ').toLowerCase().includes(search.trim().toLowerCase()))
  return <section className="booking-panel">
    <h1>Bookings</h1>
    <BusinessReports key={account + report.slug} report={report} base={base} token={token} account={account} />
    <Suggestions key={account + report.slug + from} report={report} base={base} token={token} account={account} />
    <WalkIn key={account + from} report={report} base={base} token={token} account={account} />
    {reminder.error && <p role="alert">{reminder.error.message}</p>}
    <p>Week starting {from} ({timeZone})</p>
    <div className="console-tools">
      <input type="search" aria-label="Search bookings" placeholder="Guest, class or order ID" value={search}
        onChange={e => setSearch(e.target.value)} />
      <select aria-label="Booking status" value={filter} onChange={e => setFilter(e.target.value)}>
        <option value="">All statuses</option>
        {['CONFIRMED', 'PENDING_PAYMENT', 'FAILED', 'EXPIRED', 'CANCELLED', 'REFUNDED'].map(status =>
          <option key={status} value={status}>{status.replace('_', ' ')}</option>)}
      </select>
      <button type="button" disabled={query.isFetching} onClick={() => query.refetch()}>Refresh bookings</button>
    </div>
    {query.isPending && <p role="status">Loading bookings...</p>}
    {query.error && <p role="alert">{query.error.message}</p>}
    {send.error && <p role="alert">{send.error.message}</p>}
    {send.isSuccess && <p role="status">Confirmation queued for the original email address.</p>}
    {matches?.length === 0 && <p>No matching bookings this week.</p>}
    {matches?.map(row => <article className="session" key={row.id}>
      <div><h2>{names.get(row.slotId) ?? 'Session'}</h2>
        <p>{clock.format(new Date(row.startsAt))} / {row.quantity} spots / {money(row.total, row.currency)}</p>
        {row.offlineMethod && <p>Walk-in / {row.offlineMethod === 'CASH' ? 'Cash' : 'Card at venue'}</p>}
        {row.offlineMethod && !!row.cancellationRefund && <strong>Manual refund amount {money(row.cancellationRefund, row.currency)}</strong>}
        <small>{row.id}</small></div>
      <div><strong>{row.name}</strong><p>{row.email}</p><small>{row.status.replace('_', ' ')}</small></div>
      <div className="console-tools">
        {row.status === 'CONFIRMED' && (row.attending ? <strong>Attending</strong>
          : row.reminded ? <span>Reminder requested</span>
          : row.resendable && Date.parse(row.startsAt) > Date.now() &&
            <button type="button" disabled={reminder.isPending} onClick={() => reminder.mutate(row.id)}>Send reminder</button>)}
        <button type="button" disabled={send.isPending || !row.resendable}
          onClick={() => send.mutate(row.id)}>Resend confirmation</button>
        {row.status === 'CONFIRMED' && <CancelBooking row={row} base={base} token={token} account={account} />}
      </div>
      {row.status === 'CONFIRMED' && Date.parse(row.startsAt) > Date.now() &&
        <NoShowRisk key={account + row.id} base={base} token={token} row={row} />}
    </article>)}
  </section>
}
