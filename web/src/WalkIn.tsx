import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { getJson, offeringsUrl, type Offering } from './availability'
import type { SlotReport } from './booking'
import { attemptFor, createHold, secondsLeft, countdown, type Attempt } from './holds'
import { money } from './orders'

type Props = { report: SlotReport; account: string; base: string; token: string }

export function WalkIn({ report, account, base, token }: Readonly<Props>) {
  const [open, setOpen] = useState(false)
  const [slotId, setSlot] = useState('')
  const [tier, setTier] = useState('')
  const [attempt, setAttempt] = useState<Attempt>()
  const client = useQueryClient()
  const prices = useQuery({
    queryKey: ['walk-in', account, report.slug], enabled: open,
    queryFn: ({ signal }) => getJson<Offering[]>(offeringsUrl(base, report.slug), signal),
  })
  const slots = report.slots.filter(s => s.status === 'OPEN' && Date.parse(s.startsAt) > Date.now()
    && s.capacity > s.sold + s.held && prices.data?.some(o => o.id === s.offeringId))
  const slot = slots.find(s => s.id === slotId)
  const tiers = prices.data?.find(o => o.id === slot?.offeringId)?.priceTiers ?? []
  const reserve = useMutation({
    mutationFn: async (form: FormData) => {
      const quantity = Number(form.get('quantity'))
      const selected = tiers.find(t => t.name === tier)
      if (!selected || !slot) throw new Error('Select an available session and price.')
      const next = attemptFor({ slotId, quantity }, attempt)
      setAttempt(next)
      const hold = await createHold(base, report.slug, next)
      const customer = { name: String(form.get('name')).trim(), email: String(form.get('email')).trim() }
      return { key: next.key, expiresAt: hold.expiresAt, session: slot.name, sale: {
        booking: { holdId: hold.holdId, customer, tiers: [{ name: tier, quantity }] },
        method: form.get('method'), expectedTotal: Number((selected.price.amount * quantity).toFixed(8)),
        currency: selected.price.currency,
      } }
    },
  })
  const held = reserve.data
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    if (!held) return
    setNow(Date.now())
    const timer = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(timer)
  }, [held])
  const remaining = held ? secondsLeft(held.expiresAt, now) : 0
  const record = useMutation({
    mutationFn: async (retry: boolean) => {
      if (!held) throw new Error('Reserve a spot first.')
      if (!secondsLeft(held.expiresAt) && !retry) throw new Error('Hold expired. Check bookings before trying again.')
      const response = await fetch(new URL('/orders/walk-in', base), {
        method: 'POST', headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json',
          'Idempotency-Key': held.key }, body: JSON.stringify(held.sale),
      })
      if (!response.ok) throw new Error('Check bookings and the payment before retrying. The hold or price may have changed.')
      return response.json() as Promise<{ id: string }>
    },
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: ['orders', account] })
      void client.invalidateQueries({ queryKey: ['schedule', account] })
    },
  })
  const time = new Intl.DateTimeFormat('en-GB', { timeZone: report.timeZone, dateStyle: 'medium', timeStyle: 'short' })
  if (!open) return <button type="button" onClick={() => setOpen(true)}>Add walk-in</button>
  return <section className="cancel-panel">
    <h2>Walk-in booking</h2>
    {record.data ? <p role="status">Booking recorded. Reference {record.data.id}</p> : held ? <>
      <p>{held.sale.booking.customer.name} / {held.session} / {held.sale.booking.tiers[0].quantity} x {tier}</p>
      <p>{remaining ? 'Time to record payment ' + countdown(remaining) : 'Hold expired. Check bookings before collecting payment.'}</p>
      <strong>{money(held.sale.expectedTotal, held.sale.currency)} / {held.sale.method === 'CASH' ? 'Cash' : 'Card at venue'}</strong>
      <button type="button" disabled={record.isPending || (!remaining && !record.isError)} onClick={() => record.mutate(record.isError)}>
        {record.isError ? 'Retry same booking' : held.sale.expectedTotal ? 'Record payment received' : 'Confirm free booking'}</button>
      {record.error && <p role="alert">{record.error.message} Do not collect payment twice.</p>}
    </> : <form onSubmit={e => { e.preventDefault(); reserve.mutate(new FormData(e.currentTarget)) }}>
      <fieldset className="console-tools" disabled={reserve.isPending}>
        <select required aria-label="Walk-in session" value={slotId} onChange={e => { setSlot(e.target.value); setTier('') }}>
          <option value="">Choose session</option>
          {slots.map(s => <option key={s.id} value={s.id}>{s.name} / {time.format(new Date(s.startsAt))}</option>)}
        </select>
        <select required aria-label="Walk-in price" value={tier} onChange={e => setTier(e.target.value)}>
          <option value="">Choose price</option>
          {tiers.map(t => <option key={t.name} value={t.name}>{t.name} / {money(t.price.amount, t.price.currency)}</option>)}
        </select>
        <input required name="quantity" aria-label="Spots" type="number" min={1} defaultValue={1}
          max={slot && slot.capacity - slot.sold - slot.held} />
        <input required name="name" aria-label="Guest name" placeholder="Guest name" maxLength={200} pattern=".*[^ ].*" />
        <input required name="email" aria-label="Guest email" placeholder="Guest email" type="email" maxLength={254} />
        <select name="method" aria-label="Payment method"><option value="CASH">Cash</option>
          <option value="CARD_PRESENT">Card at venue</option></select>
        <button type="submit">Reserve spots</button>
      </fieldset>
      {prices.data && !slots.length && <p>No upcoming openings this week.</p>}
      {(reserve.error || prices.error) && <p role="alert">{(reserve.error ?? prices.error)?.message}</p>}
    </form>}
    <button type="button" disabled={record.isPending || reserve.isPending}
      onClick={() => { reserve.reset(); record.reset(); setAttempt(undefined); setOpen(false) }}>Close</button>
  </section>
}
