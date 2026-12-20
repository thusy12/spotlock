export function emailTicket(path: string, hash: string) {
  const id = /^\/tickets\/([a-f0-9-]{36})$/.exec(path)?.[1]
  const token = new URLSearchParams(hash.slice(1)).get('ticket')
  if (!id || !token || token.length > 512) return null
  const parts = token.split('.')
  if (parts.length !== 5 || parts[0] !== 'guest1' || parts[2] !== id) return null
  return { id, token }
}

export type Customer = { name: string; email: string; phone: string | null }
export type Order = { id: string; status: string; currency: string; total: number; clientSecret?: string }
export async function attend(base: string, id: string, token: string) {
  const response = await fetch(new URL('/public/orders/' + encodeURIComponent(id) + '/attendance', base), {
    method: 'POST', headers: { 'X-Order-Token': token, 'Idempotency-Key': crypto.randomUUID() },
  })
  if (!response.ok) throw new Error('Could not confirm attendance. Refresh your tickets to check the booking.')
}

export type Receipt = Omit<Order, 'clientSecret'> & {
  holdExpiresAt: string
  offlineMethod?: string | null
  attending?: boolean
  awaitingReply?: boolean
  tickets: { position: number; qrPayload: string }[]
}

export function selections(names: string[]) {
  const counts = new Map<string, number>()
  for (const name of names) counts.set(name, (counts.get(name) ?? 0) + 1)
  return [...counts].map(([name, quantity]) => ({ name, quantity }))
}

export function money(amount: number, currency: string) {
  return new Intl.NumberFormat('en-GB', { style: 'currency', currency }).format(amount)
}

export async function checkout(base: string, holdId: string, customer: Customer, names: string[]) {
  const response = await fetch(new URL('/public/orders', base), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': holdId },
    body: JSON.stringify({ holdId, customer, tiers: selections(names) }),
    signal: AbortSignal.timeout(16000),
  })
  if (response.status === 404) throw new Error('This hold has ended. Choose a new time.')
  if (response.status === 409) throw new Error('Check your booking limit or retry with the original guest details.')
  if (response.status === 400) throw new Error('Check your email, name and ticket choices.')
  if (!response.ok) throw new Error('Checkout is unavailable. Retry with the same details before your hold expires.')
  const token = response.headers.get('X-Order-Token')
  if (!token) throw new Error('Missing order access. Retry with the same details.')
  const order: Order = await response.json()
  return { order, token }
}

export async function receipt(base: string, id: string, token: string, signal: AbortSignal, fromEmail = false): Promise<Receipt> {
  const response = await fetch(new URL('/public/orders/' + encodeURIComponent(id), base), {
    headers: { 'X-Order-Token': token }, cache: 'no-store', signal,
  })
  if (response.status === 404) throw new Error('Order access is invalid or expired.')
  if (!response.ok) throw new Error('Could not check the order. Please try again.')
  const data: Receipt = await response.json()
  const verified = response.headers.get('X-Order-Token')
  if (fromEmail && verified && data.id === id) {
    try {
      sessionStorage.setItem('spotlock.email:' + data.id, verified)
    } catch {
      // Still display the receipt when storage is blocked.
    }
  }
  return data
}

export type Cancellation = {
  refund: number; currency: string; cancelled: boolean; refunded: boolean
  policy: { freeUntilHoursBefore: number; partialRefundPercent: number; partialUntilHoursBefore: number } | null
}

export async function cancellation(base: string, id: string, token: string, expectedRefund?: number): Promise<Cancellation> {
  const preview = expectedRefund === undefined
  const response = await fetch(new URL('/public/orders/' + encodeURIComponent(id) + '/cancel', base), {
    method: preview ? 'GET' : 'POST', cache: 'no-store', signal: AbortSignal.timeout(12000),
    headers: {
      'X-Order-Token': token,
      ...(!preview && { 'Content-Type': 'application/json', 'Idempotency-Key': 'cancel-' + id }),
    },
    body: preview ? undefined : JSON.stringify({ expectedRefund }),
  })
  if (response.status === 404) throw new Error('Order access is invalid or expired.')
  if (response.status === 409) throw new Error(preview ? 'This booking cannot be cancelled online.'
    : 'The refund or booking changed. Review your booking again.')
  if (!response.ok) throw new Error('Could not verify cancellation. Refresh the order before retrying.')
  return response.json()
}

export function ticketState(data: Receipt, now: number) {
  if (data.status === 'CONFIRMED') return data.tickets.length ? 'ready' : 'issuing'
  if (data.status === 'PENDING_PAYMENT') return Date.parse(data.holdExpiresAt) > now ? 'waiting' : 'expired'
  if (data.status === 'CANCELLED') return 'cancelled'
  if (data.status === 'REFUNDED') return 'refunded'
  if (data.status === 'EXPIRED') return 'expired'
  return 'failed'
}
