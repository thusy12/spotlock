import type { Cancellation } from './orders'

export type Booking = {
  id: string; slotId: string; name: string; email: string; status: string
  reminded: boolean; attending: boolean; offlineMethod: string | null; cancellationRefund: number | null
  total: number; currency: string; startsAt: string; quantity: number; resendable: boolean
}

export async function loadBookings(base: string, token: string, from: string, zone: string,
  status: string, signal: AbortSignal): Promise<Booking[]> {
  const url = new URL('/orders', base)
  url.search = new URLSearchParams({ from, zone }).toString()
  if (status) url.searchParams.set('status', status)
  const response = await fetch(url, { signal, cache: 'no-store', headers: { Authorization: 'Bearer ' + token } })
  if (!response.ok) throw new Error('Unable to load bookings. Refresh to try again.')
  return response.json()
}

export async function resend(base: string, token: string, id: string) {
  const response = await fetch(new URL('/orders/' + encodeURIComponent(id) + '/resend', base), {
    method: 'POST', headers: { Authorization: 'Bearer ' + token },
  })
  if (response.status !== 202) throw new Error('Confirmation could not be queued. Refresh to check availability.')
}

export async function remind(base: string, token: string, id: string) {
  const response = await fetch(new URL('/orders/' + encodeURIComponent(id) + '/remind', base), {
    method: 'POST', headers: { Authorization: 'Bearer ' + token, 'Idempotency-Key': crypto.randomUUID() },
  })
  if (response.status !== 202) throw new Error('Unable to send reminder. Check the booking status.')
}

export type RefundChoice = 'POLICY' | 'FULL'

export async function staffCancellation(base: string, token: string, id: string, choice: RefundChoice,
  expectedRefund?: number): Promise<Cancellation> {
  const url = new URL('/orders/' + encodeURIComponent(id) + '/cancel', base)
  url.searchParams.set('choice', choice)
  const headers = new Headers({ Authorization: 'Bearer ' + token })
  const preview = expectedRefund === undefined
  if (!preview) {
    headers.set('Content-Type', 'application/json')
    headers.set('Idempotency-Key', crypto.randomUUID())
  }
  const response = await fetch(url, {
    method: preview ? 'GET' : 'POST', headers, cache: 'no-store',
    body: preview ? undefined : JSON.stringify({ expectedRefund }),
  })
  if (response.status === 403) throw new Error('Only managers and owners can cancel bookings.')
  if (response.status === 409) throw new Error('Booking or refund changed. Review the booking again.')
  if (!response.ok) throw new Error('Could not verify cancellation. Refresh bookings before retrying.')
  return response.json()
}
