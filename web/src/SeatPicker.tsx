import { useEffect, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { getJson, type Offering } from './availability'
import type { Availability, SeatMap, SeatStatus } from './booking'
import type { Picker } from './reservation'
import { HoldConflict } from './holds'
import './seats.css'

type Props = { base: string; slug: string; picker: Picker; activity: Offering }
type Change = Pick<SeatStatus, 'state'> & { seatId: string; version: number }

function useSeats(base: string, slug: string, slot: string | undefined, offering: string, conflict: boolean) {
  const client = useQueryClient()
  const [map, setMap] = useState<SeatMap>()
  const [live, setLive] = useState(false)
  const [notice, setNotice] = useState('Loading seats…')
  useEffect(() => {
    if (!slot) return
    const path = '/public/' + encodeURIComponent(slug) + '/slots/' + encodeURIComponent(slot)
    const stream = new EventSource(new URL(path + '/seat-events', base))
    const abort = new AbortController()
    let current: SeatMap | undefined
    let latest = -1
    let loading = false

    function show(next: SeatMap, message: string) {
      current = next
      setMap(next)
      setNotice(message)
      setLive(stream.readyState === EventSource.OPEN)
      const count = next.seats.filter(seat => seat.state === 'AVAILABLE').length
      client.setQueryData<Availability>(['availability', slug, offering], data => data && ({
        ...data, slots: data.slots.map(item => item.slotId === slot ? { ...item, remainingCapacity: count } : item),
      }))
    }

    async function refresh() {
      if (loading || abort.signal.aborted) return
      loading = true
      try {
        const snapshot = await getJson<SeatMap>(new URL(path + '/seats', base),
          AbortSignal.any([abort.signal, AbortSignal.timeout(10000)]))
        if (abort.signal.aborted || snapshot.version < (current?.version ?? -1)) return
        if (snapshot.version < latest) {
          setLive(false)
          setNotice('Refreshing seats…')
          setTimeout(() => { void refresh() }, 250)
          return
        }
        if (stream.readyState === EventSource.OPEN) show(snapshot, 'Seat map updated')
      } catch {
        if (!abort.signal.aborted) {
          setLive(false)
          setNotice('Cannot load seats. Retrying…')
        }
      } finally {
        loading = false
      }
    }

    stream.onopen = () => { void refresh() }
    stream.onerror = () => {
      setLive(false)
      setNotice('Connection interrupted. Reconnecting…')
      if (stream.readyState === EventSource.CLOSED) setNotice('Live updates stopped. Choose the session again.')
    }
    stream.addEventListener('seat', event => {
      const change: Change = JSON.parse(event.data)
      latest = Math.max(latest, change.version)
      if (current && change.version <= current.version) return
      if (!current || change.version !== current.version + 1) {
        setLive(false)
        void refresh()
        return
      }
      const seats = current.seats.map(seat => seat.id === change.seatId ? { ...seat, state: change.state } : seat)
      show({ version: change.version, seats }, 'Seat ' + change.seatId + ' is now ' + change.state.toLowerCase())
    })
    const timer = setInterval(() => { void refresh() }, 30000)
    return () => { clearInterval(timer); abort.abort(); stream.close() }
  }, [base, slug, slot, offering, client, conflict])
  return { map, live, notice }
}

function sections(seats: SeatStatus[]) {
  const groups = new Map<string, Map<string, SeatStatus[]>>()
  for (const seat of seats) {
    const rows = groups.get(seat.section) ?? new Map<string, SeatStatus[]>()
    groups.set(seat.section, rows)
    const row = rows.get(seat.row) ?? []
    rows.set(seat.row, row)
    row.push(seat)
  }
  return groups
}

function seatLabel(seat: SeatStatus) {
  return seat.section + ', row ' + seat.row + ', seat ' + seat.number + (seat.accessible ? ', accessible' : '')
}

export function SeatPicker({ base, slug, picker, activity }: Readonly<Props>) {
  const slot = picker.selection?.slot.slotId
  const { map, live, notice } = useSeats(base, slug, slot, activity.id, picker.error instanceof HoldConflict)
  const [list, setList] = useState(false)
  const [choice, choose] = useState('')
  const selected = map?.seats.find(seat => seat.id === choice && seat.state === 'AVAILABLE')
  const price = (seat: SeatStatus) => {
    const tier = activity.priceTiers.find(t => t.name === seat.zone)
    if (!tier) return seat.zone
    const { amount, currency } = tier.price
    return seat.zone + ' · ' + (amount ? new Intl.NumberFormat('en', { style: 'currency', currency }).format(amount) : 'Free')
  }

  function button(seat: SeatStatus) {
    const available = seat.state === 'AVAILABLE'
    const state = seat.state.toLowerCase()
    const label = seatLabel(seat) + ' · ' + price(seat) + ' · ' + state
    return <button key={seat.id} className="seat" type="button" data-state={state} title={label}
      aria-label={label} aria-pressed={selected?.id === seat.id} disabled={!available || !live || picker.pending}
      onClick={() => choose(seat.id)}>
      {list ? <><span>{seatLabel(seat)}<small>{price(seat)}</small></span><strong>{state}</strong></>
        : <>{seat.number}{seat.accessible && <span aria-hidden="true"> ♿</span>}</>}
    </button>
  }

  if (!slot) return picker.expired ? <p role="status">Your hold expired. Choose a time to reserve again.</p> : null
  return <section className="seat-picker" aria-label="Choose a seat">
    <div className="seat-head">
      <h3>Choose a seat</h3>
      <div role="group" aria-label="Seat view">
        <button type="button" aria-pressed={!list} onClick={() => setList(false)}>Map</button>
        <button type="button" aria-pressed={list} onClick={() => setList(true)}>List</button>
      </div>
    </div>
    <p role="status" className={live ? 'seat-live' : ''}>{live ? 'Live · ' : ''}{notice}</p>
    {map && <>
      {list ? <ul className="seat-list">{map.seats.map(seat => <li key={seat.id}>{button(seat)}</li>)}</ul>
        : <div className="seat-chart">
          <div className="seat-stage">Stage</div>
          {[...sections(map.seats)].map(([section, rows]) => <div key={section}>
            <h4>{section}</h4>
            {[...rows].map(([row, seats]) => <div className="seat-row" key={row}>
              <strong>{row}</strong>{seats.sort((a, b) => a.number - b.number).map(button)}
            </div>)}
          </div>)}
          <div className="seat-legend"><span>Available</span><span>Held</span><span>Sold</span><span>♿ Accessible</span></div>
        </div>}
      <div className="seat-foot">
        {selected ? <div><strong>{seatLabel(selected)}</strong><small>{price(selected)}</small></div>
          : <span>{choice ? 'Seat unavailable. Choose another.' : 'Select one available seat.'}</span>}
        <button className="action" type="button" disabled={!selected || !live || picker.pending}
          onClick={() => picker.reserve(selected)}>{picker.pending ? 'Reserving…' : 'Reserve seat'}</button>
      </div>
    </>}
    {picker.error && <p role="alert">{picker.error.message}</p>}
  </section>
}
