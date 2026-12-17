import type { PublishedOffering, Availability, AvailableSlot as Slot } from './booking'

export type Offering = PublishedOffering
export type { Availability }

export function freeOfferings(items: Offering[]) {
  return items.filter(item => item.priceTiers.length > 0 && item.priceTiers.every(tier => tier.price.amount === 0))
}

export function validSlug(value: string) {
  return /^[a-z0-9]+(-[a-z0-9]+)*$/.test(value)
}

export function offeringsUrl(base: string, slug: string) {
  if (!validSlug(slug)) throw new Error('Enter a valid business address.')
  return new URL('/public/' + slug + '/offerings', base)
}

export function availabilityUrl(base: string, slug: string, id: string, now: Date) {
  const url = offeringsUrl(base, slug)
  url.pathname += '/' + encodeURIComponent(id) + '/availability'
  url.searchParams.set('from', now.toISOString())
  url.searchParams.set('to', new Date(now.getTime() + 30 * 86400000).toISOString())
  return url
}

export async function getJson<T>(url: URL, signal: AbortSignal): Promise<T> {
  const response = await fetch(url, { signal, cache: 'no-store' })
  if (response.status === 404) throw new Error('Check the business address or choose another activity.')
  if (response.status === 429) throw new Error('Too many requests. Please wait a minute.')
  if (!response.ok) throw new Error('The booking service is unavailable.')
  return response.json()
}

export function groupDays({ slots, timeZone }: Availability) {
  const date = new Intl.DateTimeFormat('en-GB', { timeZone, weekday: 'short', day: 'numeric', month: 'short' })
  const groups = new Map<string, Slot[]>()
  for (const slot of slots) {
    const key = date.format(new Date(slot.startsAt))
    if (!groups.has(key)) groups.set(key, [])
    groups.get(key)!.push(slot)
  }
  return groups
}

export function capacityLabel(count: number) {
  if (count <= 0) return 'Full'
  return count === 1 ? '1 spot left' : count + ' spots left'
}
