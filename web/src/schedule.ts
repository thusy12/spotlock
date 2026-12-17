import type { ReportSlot, SlotReport } from './booking'

export function shiftDate(day: string, delta: number) {
  const date = new Date(day + 'T00:00:00Z')
  date.setUTCDate(date.getUTCDate() + delta)
  return date.toISOString().slice(0, 10)
}

export function scheduleDays(report: SlotReport, week: boolean) {
  const format = new Intl.DateTimeFormat('sv-SE', { timeZone: report.timeZone, year: 'numeric', month: '2-digit', day: '2-digit' })
  const dates = Array.from({ length: week ? 7 : 1 }, (_, i) => week ? shiftDate(report.from, i) : report.today)
  return dates.map(date => ({ date, slots: report.slots.filter(slot => format.format(new Date(slot.startsAt)) === date) }))
}

export function totals(slots: ReportSlot[]) {
  const open = slots.filter(slot => slot.status !== 'CANCELLED')
  const sum = (key: 'sold' | 'held' | 'capacity') => open.reduce((n, slot) => n + slot[key], 0)
  const capacity = sum('capacity')
  const sold = sum('sold')
  return { sessions: open.length, sold, held: sum('held'), occupancy: capacity ? Math.round(100 * sold / capacity) : 0 }
}

export async function loadSchedule(base: string, token: string, from: string, signal: AbortSignal): Promise<SlotReport> {
  const url = new URL('/slots', base)
  if (from) url.searchParams.set('from', from)
  const response = await fetch(url, { signal, cache: 'no-store', headers: { Authorization: 'Bearer ' + token } })
  if (response.status === 403) throw new Error('Your account does not have schedule access.')
  if (response.status === 404) throw new Error('No business is linked to this account.')
  if (response.status === 401) throw new Error('Your session expired. Sign out and sign in again.')
  if (!response.ok) throw new Error('Unable to load the schedule. Please try again.')
  return response.json()
}
