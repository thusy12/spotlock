import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import type { SlotReport } from './booking'

type Props = { base: string; token: string; account: string; report: SlotReport }
type Group = { id: string; position: number; quantity: number; attendance: number | null }
type Session = { id: string; start: string; end: string; capacity: number }
type Preview = { waiting: number; session: Session | null; ranking: { id: string; groups: Group[] } | null }

// This controls visibility only. The booking service verifies the JWT and role on both routes.
function manager(token: string) {
  try {
    const claims = JSON.parse(atob(token.split('.')[1].replaceAll('-', '+').replaceAll('_', '/')))
    return claims.realm_access?.roles?.some((role: string) => role === 'OWNER' || role === 'MANAGER')
  } catch {
    return false
  }
}

async function preview(base: string, token: string, slot: string): Promise<Preview> {
  const url = new URL('/suggestions', base)
  url.searchParams.set('slotId', slot)
  const response = await fetch(url, { signal: AbortSignal.timeout(12000), cache: 'no-store', headers: { Authorization: 'Bearer ' + token } })
  if (!response.ok) throw new Error('Unable to review suggestions. Refresh the schedule and try again.')
  return response.json()
}

export function Suggestions({ base, token, account, report }: Readonly<Props>) {
  const [slot, setSlot] = useState('')
  const client = useQueryClient()
  const review = useMutation({ mutationFn: () => preview(base, token, slot), retry: false, gcTime: 0 })
  const apply = useMutation({
    retry: false, gcTime: 0,
    mutationFn: async (id: string) => {
      const response = await fetch(new URL('/suggestions/' + encodeURIComponent(id) + '/apply', base), {
        method: 'POST', signal: AbortSignal.timeout(12000), headers: { Authorization: 'Bearer ' + token, 'Idempotency-Key': id },
      })
      if (response.status === 409) throw new Error('The suggestion expired or the session changed. Review again.')
      if (!response.ok) throw new Error('Unable to confirm the change. Refresh before trying again.')
      return id
    },
    onSuccess: () => client.invalidateQueries({ queryKey: ['schedule', account] }),
  })
  if (!manager(token)) return null
  const upcoming = report.slots.filter(s => s.status === 'OPEN' && Date.parse(s.startsAt) > Date.now())
  const time = new Intl.DateTimeFormat('en-GB', { timeZone: report.timeZone, dateStyle: 'medium', timeStyle: 'short' })
  const busy = review.isPending || apply.isPending
  const result = review.data
  const session = result?.session
  const ranking = result?.ranking
  const estimated = ranking?.groups.every(g => g.attendance != null)
  const changed = ranking?.groups.some((g, i) => g.position !== i + 1)
  return <details className="suggestions">
    <summary>Schedule and waitlist suggestions</summary>
    <p>Review a session before applying a change. Existing bookings stay in place.</p>
    <div className="console-tools">
      <select aria-label="Session for suggestions" disabled={busy} value={slot}
        onChange={event => { setSlot(event.target.value); review.reset(); apply.reset() }}>
        <option value="">Choose a session</option>
        {upcoming.map(s => <option key={s.id} value={s.id}>{s.name} / {time.format(new Date(s.startsAt))}</option>)}
      </select>
      <button type="button" disabled={!slot || busy} onClick={() => { apply.reset(); review.mutate() }}>
        {review.isPending ? 'Checking demand...' : 'Review suggestions'}
      </button>
    </div>
    {review.error && <p role="alert">{review.error.message}</p>}
    {apply.error && <p role="alert">{apply.error.message}</p>}
    {apply.isSuccess && <p role="status">{apply.data === session?.id
      ? 'Extra session added. No guests were moved.' : 'Waitlist order updated for future openings.'}</p>}
    {result && !apply.isSuccess && <div className="suggestion-list">
      {!session && !ranking && <p>No changes suggested. Guests are waiting for {result.waiting} spots.</p>}
      {session && <section>
        <h2>Offer an extra session</h2>
        <p>Sold out at least a day ahead. Guests are waiting for {result.waiting} spots.</p>
        <strong>{time.format(new Date(session.start))} to {time.format(new Date(session.end))}</strong>
        <p>{session.capacity} spots / {report.timeZone}. Check staffing before publishing.</p>
        <button type="button" disabled={busy} onClick={() => apply.mutate(session.id)}>Apply extra session</button>
      </section>}
      {ranking && <section>
        <h2>Suggested invitation order</h2>
        <p>{estimated ? 'Estimated attendance by group size, assuming a four-minute checkout. Smaller groups break ties.'
          : 'Estimates unavailable. Smaller groups fit more openings. Ties keep the current order.'}</p>
        <ol>{ranking.groups.map(g => <li key={g.id}>
          Current #{g.position} / {g.quantity} {g.quantity === 1 ? 'spot' : 'spots'}
          {g.attendance != null && ' / ' + Math.round(g.attendance * 100) + '% estimated attendance'}
        </li>)}</ol>
        {changed ? <>
          <p>Only future openings use this order. Groups must fit. No invitations are sent now.</p>
          <button type="button" disabled={busy} onClick={() => apply.mutate(ranking.id)}>Apply waitlist order</button>
        </> : <p>The current order already matches.</p>}
      </section>}
    </div>}
  </details>
}
