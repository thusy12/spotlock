import type { Hold } from './booking'

export type OfferLink = { id: string; token: string; path: string }
export type Offer = {
  slotId: string; offeringId: string; startsAt: string; endsAt: string; timeZone: string
  quantity: number; expiresAt: string; accepted: boolean
}

export function offerLink(path: string, hash: string): OfferLink | null {
  const params = new URLSearchParams(hash.slice(1))
  const id = params.get('offer')
  const token = params.get('token')
  const uuid = /^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i
  return id && token && uuid.test(id) && uuid.test(token) ? { id, token, path } : null
}

export async function joinWaitlist(base: string, slug: string, slotId: string, quantity: number, email: string, key: string) {
  const response = await fetch(new URL('/public/' + encodeURIComponent(slug) + '/waitlist', base), {
    method: 'POST', headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
    body: JSON.stringify({ slotId, quantity, email }), signal: AbortSignal.timeout(12000),
  })
  if (response.status === 409) throw new Error('Refresh to check availability or try a smaller group.')
  if (!response.ok) throw new Error('Could not join the waitlist. Check your details and try again.')
}

async function requestOffer(base: string, slug: string, link: OfferLink, accept: boolean) {
  const url = new URL('/public/waitlist-offers/' + encodeURIComponent(link.id) + (accept ? '/accept' : ''), base)
  url.searchParams.set('tenantSlug', slug)
  const headers = new Headers({ 'X-Offer-Token': link.token })
  if (accept) headers.set('Idempotency-Key', link.id)
  const response = await fetch(url, {
    method: accept ? 'POST' : 'GET', headers, cache: 'no-store', signal: AbortSignal.timeout(12000),
  })
  if (response.status === 410) throw new Error('This offer expired. Check the calendar for another time.')
  if (!response.ok) throw new Error('Unable to verify this offer. Check your invitation link.')
  return response.json()
}

export async function previewOffer(base: string, slug: string, link: OfferLink): Promise<Offer> {
  return requestOffer(base, slug, link, false)
}

export async function acceptOffer(base: string, slug: string, link: OfferLink): Promise<Hold> {
  return requestOffer(base, slug, link, true)
}
