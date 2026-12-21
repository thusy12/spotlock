import type { SlotReport } from './booking'

export type Sale = { slotId: string; currency: string; net: string; eligible: number; missed: number }
export type Refill = { slotId: string; offered: number; filled: number }
type Row = { id: string; name: string; capacity: number; sold: number; eligible: number; missed: number;
  offered: number; filled: number; amounts: Map<string, string> }

function sum(a: string, b: string) {
  const scale = Math.max(2, a.split('.')[1]?.length ?? 0, b.split('.')[1]?.length ?? 0)
  const units = (s: string) => {
    const [whole, fraction = ''] = s.split('.')
    return BigInt(whole + fraction.padEnd(scale, '0'))
  }
  const total = units(a) + units(b)
  const digits = (total < 0n ? -total : total).toString().padStart(scale + 1, '0')
  return (total < 0n ? '-' : '') + digits.slice(0, -scale) + '.' + digits.slice(-scale)
}

function rate(n: number, d: number) {
  return d ? (100 * n / d).toFixed(2) + '%' : 'N/A'
}

export function summarize(report: SlotReport, sales: Sale[], refills: Refill[]) {
  const offerings = new Map<string, Row>()
  const slots = new Map<string, Row>()
  for (const slot of report.slots) {
    const row = offerings.get(slot.offeringId) ?? { id: slot.offeringId, name: slot.name,
      sold: 0, capacity: 0, missed: 0, eligible: 0, offered: 0, filled: 0, amounts: new Map<string, string>() }
    if (slot.status !== 'CANCELLED') {
      row.sold += slot.sold
      row.capacity += slot.capacity
    }
    offerings.set(row.id, row)
    slots.set(slot.id, row)
  }
  for (const sale of sales) {
    const row = slots.get(sale.slotId)
    if (!row) continue
    row.amounts.set(sale.currency, sum(row.amounts.get(sale.currency) ?? '0', sale.net))
    row.eligible += sale.eligible
    row.missed += sale.missed
  }
  for (const refill of refills) {
    const row = slots.get(refill.slotId)
    if (!row) continue
    row.offered += refill.offered
    row.filled += refill.filled
  }
  return Array.from(offerings.values(), row => ({
    id: row.id, name: row.name, sold: row.sold, capacity: row.capacity,
    occupancy: rate(row.sold, row.capacity), noShow: rate(row.missed, row.eligible),
    refill: rate(row.filled, row.offered),
    net: Array.from(row.amounts, ([code, amount]) => code + ' ' + amount).join(' / ') || '0',
  }))
}

export function csv(report: SlotReport, rows: ReturnType<typeof summarize>) {
  const quote = (value: string | number) => {
    const text = String(value).replaceAll('"', '""')
    return '"' + (/^\s*[=+@-]/.test(text) ? "'" : '') + text + '"'
  }
  return [['From', 'To (exclusive)', 'Time zone', 'Offering ID', 'Offering', 'Sold', 'Capacity',
    'Occupancy', 'Net revenue', 'No-show rate', 'Refill rate'],
  ...rows.map(r => [report.from, report.to, report.timeZone, r.id, r.name, r.sold, r.capacity,
    r.occupancy, r.net, r.noShow, r.refill])].map(row => row.map(quote).join(',')).join('\r\n') + '\r\n'
}
