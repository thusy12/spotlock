import type { ReportSlot } from './booking'

export type Ticket = {
  ticketId: string; orderId: string; name: string; position: number; digest: string
  usedAt: string | null; door: string | null
}
export type Scan = {
  key: string; deviceId: string; slotId: string; door: string; scannedAt: string
  ticketId?: string; payload?: string
}
export type Result = {
  result: 'VALID' | 'ALREADY_USED' | 'WRONG_EVENT' | 'INVALID'
  ticketId?: string; name?: string; orderId?: string; position?: number; usedAt?: string | null; door?: string | null
  provisional?: boolean
}
export type Roster = {
  slot: ReportSlot; zone: string; tickets: Ticket[]; synced: string; pending: Scan[]; conflicts: string[]
}

export async function fingerprint(payload: string) {
  const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(payload))
  return Array.from(new Uint8Array(bytes), byte => byte.toString(16).padStart(2, '0')).join('')
}

export async function matchTicket(roster: Roster, scan: Scan) {
  if (scan.slotId !== roster.slot.id) return undefined
  if (scan.ticketId) return roster.tickets.find(t => t.ticketId === scan.ticketId)
  const digest = await fingerprint(scan.payload ?? '')
  return roster.tickets.find(t => t.digest === digest)
}

export async function offlineScan(roster: Roster, scan: Scan): Promise<Result> {
  const ticket = await matchTicket(roster, scan)
  if (!ticket || Date.parse(roster.slot.endsAt) <= Date.now()) return { result: 'INVALID' }
  if (ticket.usedAt) return { ...ticket, result: 'ALREADY_USED' }
  ticket.usedAt = scan.scannedAt
  ticket.door = scan.door
  // Only a verified manifest match is queued. Never persist a scanned QR.
  const { key, slotId, deviceId, door, scannedAt } = scan
  roster.pending.push({ key, slotId, deviceId, door, scannedAt, ticketId: ticket.ticketId })
  return { ...ticket, result: 'VALID', provisional: true }
}

export function remember(roster: Roster, result: Result) {
  const ticket = roster.tickets.find(t => t.ticketId === result.ticketId)
  if (ticket && result.usedAt) {
    ticket.usedAt = result.usedAt
    ticket.door = result.door ?? null
  }
}

export async function syncPending(roster: Roster, send: (scan: Scan) => Promise<Result>, save: () => void) {
  while (roster.pending.length) {
    const scan = roster.pending[0]
    const result = await send(scan)
    if (result.result !== 'VALID') {
      const ticket = roster.tickets.find(t => t.ticketId === scan.ticketId)
      const who = ticket ? ticket.name + ' / ' + ticket.orderId.slice(0, 8) + ' #' + ticket.position : scan.ticketId
      const reason = result.result === 'ALREADY_USED'
        ? 'Already used at ' + result.door + ' on ' + new Date(result.usedAt!).toLocaleString('en-GB', { timeZone: roster.zone })
        : 'Ticket no longer valid'
      roster.conflicts.push(who + ' / ' + reason)
    }
    remember(roster, result)
    roster.pending.shift()
    save()
  }
}

export class NetworkError extends Error {}

async function request<T>(url: URL, token: string, init: RequestInit = {}): Promise<T> {
  const response = await fetch(url, {
    ...init, cache: 'no-store', signal: AbortSignal.timeout(8000),
    headers: { Authorization: 'Bearer ' + token, ...init.headers },
  }).catch(() => { throw new NetworkError('Connection interrupted. Saved scans will retry.') })
  if (response.status === 401) throw new Error('Sign in again to sync this device.')
  if (response.status === 403) throw new Error('This account cannot check in tickets.')
  if (!response.ok) throw new Error('Server could not confirm this request. Try again.')
  return response.json()
}

export function manifest(base: string, token: string, slotId: string) {
  const url = new URL('/check-ins/manifest', base)
  url.searchParams.set('slotId', slotId)
  return request<Ticket[]>(url, token)
}

export function checkIn(base: string, token: string, scan: Scan) {
  const { key, ...body } = scan
  return request<Result>(new URL('/check-ins', base), token, {
    method: 'POST', headers: { 'Idempotency-Key': key, 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
}

export function cachedRoster(key: string): Roster | null {
  const value = localStorage.getItem(key)
  if (!value) return null
  const roster: Roster = JSON.parse(value)
  if (Date.parse(roster.slot.endsAt) <= Date.now() && !roster.pending.length && !roster.conflicts.length) {
    localStorage.removeItem(key)
    return null
  }
  return roster
}
