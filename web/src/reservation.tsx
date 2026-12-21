import { useEffect, useRef, useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import type { AvailableSlot, Hold, SeatStatus } from './booking'
import { attemptFor, countdown, createHold, HoldConflict, secondsLeft } from './holds'
import type { Attempt } from './holds'

type Selection = { slot: AvailableSlot; date: string; time: string; timeZone: string; seat?: SeatStatus }
export type Reservation = { hold: Hold; selection: Selection }

function restore(key: string): Reservation | null {
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) || 'null')
    return saved?.selection?.slot?.slotId && saved.selection.slot.slotId === saved.hold?.slotId
      && secondsLeft(saved.hold.expiresAt) ? saved : null
  } catch {
    return null
  }
}

function save(key: string, reservation: Reservation | null) {
  try {
    if (reservation) sessionStorage.setItem(key, JSON.stringify(reservation))
    else sessionStorage.removeItem(key)
  } catch {
    // Storage can be disabled. The in-memory timer still works in the current view.
  }
}

export function forgetHold(base: string, slug: string, offering: string, holdId: string) {
  const key = ['spotlock.hold', base, slug, offering].join(':')
  if (restore(key)?.hold.holdId === holdId) save(key, null)
}

export function useReservation(base: string, slug: string, offering: string, admission?: import('./WaitingRoom').Admission) {
  const client = useQueryClient()
  const storageKey = ['spotlock.hold', base, slug, offering].join(':')
  const [reservation, setReservation] = useState(() => restore(storageKey))
  const [expired, setExpired] = useState(false)
  const [selection, setSelection] = useState<Selection | null>(null)
  const [quantity, setQuantity] = useState(1)
  const previous = useRef<Attempt | undefined>(undefined)
  const refresh = () => client.invalidateQueries({ queryKey: ['availability', slug, offering] })

  function startHold(hold: Hold, choice: Selection) {
    const saved = { hold, selection: choice }
    save(storageKey, saved)
    setReservation(saved)
    setSelection(null)
    previous.current = undefined
    void refresh()
  }

  const mutation = useMutation({
    mutationFn: ({ attempt }: { attempt: Attempt; choice: Selection }) => createHold(base, slug, attempt, admission),
    retry: false,
    onSuccess(hold, { choice }) {
      startHold(hold, choice)
    },
    onError(error) {
      if (error instanceof HoldConflict) {
        if (!previous.current?.seatIds) setSelection(null)
        previous.current = undefined
        void refresh()
      }
    },
  })

  function select(choice: Selection | null) {
    if (mutation.isPending) return
    setSelection(choice)
    setQuantity(1)
    setExpired(false)
    mutation.reset()
  }

  function reserve(seat?: SeatStatus) {
    if (!selection || mutation.isPending || reservation) return
    const slotId = selection.slot.slotId
    const attempt = attemptFor(seat ? { slotId, seatIds: [seat.id] } : { slotId, quantity }, previous.current)
    previous.current = attempt
    mutation.mutate({ attempt, choice: { ...selection, seat } })
  }

  function expire() {
    save(storageKey, null)
    setReservation(null)
    setExpired(true)
    void refresh()
  }

  return { reservation, startHold, expired, selection, select, quantity, setQuantity, reserve, expire,
    pending: mutation.isPending, error: mutation.error }
}

export type Picker = ReturnType<typeof useReservation>

export function HoldSummary({ reservation, expire }: Readonly<{ reservation: Reservation; expire: () => void }>) {
  const { hold, selection } = reservation
  const [remaining, setRemaining] = useState(() => secondsLeft(hold.expiresAt))
  useEffect(() => {
    const tick = () => setRemaining(secondsLeft(hold.expiresAt))
    const interval = setInterval(tick, 1000)
    document.addEventListener('visibilitychange', tick)
    return () => {
      clearInterval(interval)
      document.removeEventListener('visibilitychange', tick)
    }
  }, [hold.expiresAt])
  useEffect(() => {
    if (remaining === 0) expire()
  }, [remaining, expire])

  return <section className="hold-summary" aria-label="Temporary reservation">
    <div>
      <p className="hold-title" role="status">{hold.quantity} {hold.quantity === 1 ? 'spot' : 'spots'} held</p>
      {selection.seat && <strong>{selection.seat.section} · Row {selection.seat.row} · Seat {selection.seat.number}</strong>}
      <p>{selection.date} · {selection.time}</p>
      <small>{selection.timeZone.replaceAll('_', ' ')}</small>
    </div>
    <div className="timer-box">
      <small>Time remaining</small>
      <strong role="timer" className={remaining <= 60 ? 'urgent' : ''}>{countdown(remaining)}</strong>
    </div>
    <p className="hold-note">Complete checkout before the timer ends to keep your spots.</p>
  </section>
}

export function ReserveControls({ picker, capacity }: Readonly<{ picker: Picker; capacity: number }>) {
  const { quantity, setQuantity, pending, selection, error } = picker
  const label = quantity === 1 ? 'Reserve 1 spot' : 'Reserve ' + quantity + ' spots'
  return <>
    {picker.expired && <p className="feedback" role="status">Your hold expired. Choose a time to reserve again.</p>}
    {error && <p className="feedback" role="alert">{error instanceof TypeError || error.name === 'TimeoutError'
      ? 'Connection interrupted. Retry to check this reservation.' : error.message}</p>}
    {selection && <section className="reserve-panel" aria-label="Reserve spots">
      <div><strong>{selection.date} · {selection.time}</strong>
        <small>Temporary hold for up to 8 minutes</small></div>
      <div className="reserve-row">
        <div className="stepper">
          <button type="button" aria-label="Remove a spot" disabled={pending || quantity <= 1}
            onClick={() => setQuantity(quantity - 1)}>−</button>
          <output aria-label="Spots">{quantity}</output>
          <button type="button" aria-label="Add a spot" disabled={pending || quantity >= capacity}
            onClick={() => setQuantity(quantity + 1)}>+</button>
        </div>
        <button type="button" className="action" disabled={pending || (!error && quantity > capacity)}
          onClick={() => picker.reserve()}>
          {pending ? 'Reserving…' : label}
        </button>
      </div>
      {quantity > capacity && !error && <p role="alert">Availability changed. Choose fewer spots or another time.</p>}
    </section>}
  </>
}
