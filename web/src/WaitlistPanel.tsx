import { useEffect, useState, type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import type { Picker } from './reservation'
import { secondsLeft } from './holds'
import { acceptOffer, joinWaitlist, previewOffer, type Offer, type OfferLink } from './waitlist'

type Props = { base: string; slug: string; picker: Picker }

export function JoinWaitlist({ base, slug, picker }: Readonly<Props>) {
  const [request, setRequest] = useState({ input: '', key: '' })
  const join = useMutation({
    mutationFn: ({ slot, quantity, email, key }: { slot: string; quantity: number; email: string; key: string }) =>
      joinWaitlist(base, slug, slot, quantity, email, key),
    retry: false,
  })
  const selection = picker.selection
  if (!selection) return null
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!selection || join.isPending) return
    const data = new FormData(event.currentTarget)
    const email = String(data.get('email')).trim()
    const quantity = Number(data.get('quantity'))
    const input = JSON.stringify([email, quantity])
    const key = input === request.input ? request.key : crypto.randomUUID()
    setRequest({ input, key })
    join.mutate({ slot: selection.slot.slotId, quantity, email, key })
  }
  return <section className="reserve-panel">
    <strong>{selection.date} / {selection.time}</strong>
    {join.isSuccess ? <p role="status">You?re on the waitlist. This isn?t a confirmed booking.</p> :
      <form className="waitlist-form" onSubmit={submit}>
        <p>Join the waitlist for your whole group. Offers last up to two hours.</p>
        <label>Email address<input type="email" name="email" autoComplete="email" required maxLength={254} /></label>
        <label>Spots<input type="number" name="quantity" required min={1} defaultValue={1} /></label>
        {join.error && <p role="alert">{join.error.message}</p>}
        <button type="submit" disabled={join.isPending} className="action">Join waitlist</button>
      </form>}
  </section>
}

function OfferAction({ offer, pending, accept }: Readonly<{ offer: Offer; pending: boolean; accept: () => void }>) {
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(timer)
  }, [])
  const remaining = Math.max(0, Math.ceil((Date.parse(offer.expiresAt) - now) / 1000))
  if (!remaining && !offer.accepted) return <p role="status">Offer expired. Check the calendar for another time.</p>
  const minutes = Math.floor(remaining / 60) % 60
  const clock = [Math.floor(remaining / 3600), minutes, remaining % 60].map(v => String(v).padStart(2, '0')).join(':')
  return <>
    {!offer.accepted && <p role="timer">Time left to accept {clock}</p>}
    <button type="button" className="action" disabled={pending} onClick={accept}>
      {offer.accepted ? 'Resume checkout' : 'Accept and continue to checkout'}
    </button>
  </>
}

export function OfferPanel({ base, slug, link, picker, dismiss }: Readonly<Props & {
  link: OfferLink; dismiss: () => void
}>) {
  const preview = useQuery({
    queryKey: ['offer', slug, link.id], queryFn: () => previewOffer(base, slug, link),
    retry: false, gcTime: 0, refetchOnWindowFocus: false,
  })
  const accept = useMutation({
    mutationFn: async (offer: Offer) => {
      const hold = await acceptOffer(base, slug, link)
      if (hold.slotId !== offer.slotId || !secondsLeft(hold.expiresAt)) throw new Error('This hold has expired.')
      return { hold, offer }
    },
    retry: false,
    onSuccess({ hold, offer }) {
      picker.startHold(hold, {
        slot: { ...offer, remainingCapacity: 0 }, timeZone: offer.timeZone,
        date: new Date(offer.startsAt).toLocaleDateString('en-GB', { timeZone: offer.timeZone }),
        time: new Date(offer.startsAt).toLocaleTimeString('en-GB', { timeZone: offer.timeZone, timeStyle: 'short' }),
      })
      dismiss()
    },
  })
  const offer = preview.data
  return <section className="reserve-panel">
    <h2>Waitlist offer</h2>
    {preview.isPending && <p role="status">Checking offer...</p>}
    {preview.error && <p role="alert">{preview.error.message}</p>}
    {offer && link.path !== '/' + slug + '/' + offer.offeringId && <p role="alert">Check your invitation link.</p>}
    {offer && link.path === '/' + slug + '/' + offer.offeringId && <>
      <p>{offer.quantity} {offer.quantity === 1 ? 'spot' : 'spots'} on {new Date(offer.startsAt).toLocaleString('en-GB',
        { timeZone: offer.timeZone, dateStyle: 'medium', timeStyle: 'short' })} ({offer.timeZone})</p>
      <OfferAction offer={offer} pending={accept.isPending} accept={() => accept.mutate(offer)} />
    </>}
    {accept.error && <p role="alert">{accept.error.message}</p>}
    <button type="button" className="refresh" disabled={accept.isPending} onClick={dismiss}>Back to calendar</button>
  </section>
}
