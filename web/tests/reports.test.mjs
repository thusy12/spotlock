import { test } from 'node:test'
import assert from 'node:assert/strict'
import { summarize, csv } from '../src/reports.ts'

const slot = { offeringId: 'o', name: '=SUM(1,2)"', id: '1', capacity: 10, sold: 7 }
const report = { from: '2026-12-21', to: '2026-12-28', timeZone: 'UTC',
  slots: [slot, { ...slot, id: '2', capacity: 30, sold: 3 }, { ...slot, id: '3', status: 'CANCELLED' }] }

test('weighted rates, exact currency totals and safe CSV', () => {
  const rows = summarize(report, [
    { slotId: '1', currency: 'EUR', net: '9007199254740993.01', missed: 1, eligible: 3 },
    { slotId: '2', currency: 'EUR', net: '0.09', missed: 0, eligible: 1 },
    { slotId: '2', currency: 'USD', net: '20', missed: 0, eligible: 0 },
  ], [{ slotId: '2', offered: 5, filled: 2 }])
  assert.equal(rows.length, 1)
  assert.equal(rows[0].occupancy, '25.00%')
  assert.equal(rows[0].noShow, '25.00%')
  assert.equal(rows[0].refill, '40.00%')
  assert.equal(rows[0].net, 'EUR 9007199254740993.10 / USD 20.00')
  assert.ok(csv(report, rows).includes(`"'=SUM(1,2)"""`))
})

test('no eligible tickets or offers is distinct from a zero rate', () => {
  const [row] = summarize(report, [], [])
  assert.equal(row.noShow, 'N/A')
  assert.equal(row.refill, 'N/A')
})
