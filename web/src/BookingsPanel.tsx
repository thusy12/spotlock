import { useState } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import type { SlotReport } from './booking'
import { loadBookings, resend } from './bookings'
import { money } from './orders'

type Props = { report: SlotReport; base: string; token: string; account: string }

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
  const names = new Map(report.slots.map(slot => [slot.id, slot.name]))
  const clock = new Intl.DateTimeFormat('en-GB', { timeZone, dateStyle: 'medium', timeStyle: 'short' })
  const matches = query.data?.filter(row =>
    [row.name, row.email, names.get(row.slotId), row.id].join(' ').toLowerCase().includes(search.trim().toLowerCase()))
  return <section className="booking-panel">
    <h1>Bookings</h1>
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
        <small>{row.id}</small></div>
      <div><strong>{row.name}</strong><p>{row.email}</p><small>{row.status.replace('_', ' ')}</small></div>
      <div className="console-tools">
        <button type="button" disabled={send.isPending || !row.resendable}
          onClick={() => send.mutate(row.id)}>Resend confirmation</button>
        <button type="button" disabled>Cancel (coming soon)</button>
      </div>
    </article>)}
  </section>
}
