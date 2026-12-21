import type { Hold, HoldInput } from './booking'

export type Attempt = HoldInput & { key: string }

export function attemptFor(input: HoldInput, previous?: Attempt): Attempt {
  if (previous?.slotId === input.slotId && previous.quantity === input.quantity
    && previous.seatIds?.[0] === input.seatIds?.[0]) return previous
  return { ...input, key: crypto.randomUUID() }
}

export function secondsLeft(expiresAt: string, now = Date.now()) {
  const remaining = Date.parse(expiresAt) - now
  // A small difference between the browser and database clocks can otherwise show 08:01.
  return remaining > 0 ? Math.min(8 * 60, Math.ceil(remaining / 1000)) : 0
}

export function countdown(seconds: number) {
  return [Math.floor(seconds / 60), seconds % 60].map(n => String(n).padStart(2, '0')).join(':')
}

export class HoldConflict extends Error {}

export async function createHold(base: string, slug: string, attempt: Attempt, admission?: { sale: string; token: string }): Promise<Hold> {
  const { slotId, quantity, seatIds, key } = attempt
  const sale = admission ? '/sales/' + encodeURIComponent(admission.sale) : ''
  const response = await fetch(new URL('/public/' + encodeURIComponent(slug) + sale + '/holds', base), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key,
      ...(admission ? { 'X-Admission-Token': admission.token } : {}) },
    body: JSON.stringify({ slotId, quantity, seatIds }),
    signal: AbortSignal.timeout(12000),
  })
  if (response.status === 403) throw new Error('Check your waiting-room pass and refresh this page.')
  if (response.status === 409 || response.status === 404) {
    throw new HoldConflict(seatIds ? 'That seat is unavailable. Choose another seat.' : 'That quantity is unavailable. Try fewer spots or another time.')
  }
  if (response.status === 429) throw new Error('Too many requests. Wait a minute before retrying.')
  if (!response.ok) throw new Error('Could not confirm your hold. Retry the same request.')
  const hold: Hold = await response.json()
  if (!hold.holdId || hold.slotId !== slotId || hold.quantity !== (quantity ?? 1)
    || (seatIds && hold.seatIds?.[0] !== seatIds[0]) || !Number.isFinite(Date.parse(hold.expiresAt))) {
    throw new Error('Unexpected reservation response. Retry the same request.')
  }
  return hold
}
