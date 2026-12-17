export type Booking = {
  id: string; slotId: string; name: string; email: string; status: string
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
