import test from 'node:test'
import assert from 'node:assert/strict'
import { loadSchedule, scheduleDays, shiftDate, totals } from '../src/schedule.ts'

const slot = { startsAt: '2026-12-31T18:30:00Z', capacity: 8, sold: 3, held: 1, status: 'OPEN' }
const report = { timeZone: 'Asia/Colombo', from: '2026-12-28', today: '2027-01-01', slots: [slot] }

test('today uses business midnight and a week includes empty days across years', () => {
  assert.deepEqual(scheduleDays(report, false)[0].slots, [slot])
  const week = scheduleDays(report, true)
  assert.equal(week.length, 7)
  assert.deepEqual(week[3].slots, [])
  assert.deepEqual(week[4].slots, [slot])
  assert.equal(shiftDate(report.from, 7), '2027-01-04')
})

test('occupancy weights capacity, excludes cancelled sessions and separates holds', () => {
  assert.deepEqual(totals([slot, { ...slot, capacity: 4 }, { ...slot, status: 'CANCELLED' }]),
    { sessions: 2, sold: 6, held: 2, occupancy: 50 })
  assert.equal(totals([]).occupancy, 0)
})

test('the report sends credentials in a header and handles denied access', async t => {
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url.href, 'http://localhost:8080/slots?from=2026-12-28')
    assert.equal(init.headers.Authorization, 'Bearer test')
    assert.equal(init.cache, 'no-store')
    return new Response(null, { status: 403 })
  })
  await assert.rejects(loadSchedule('http://localhost:8080', 'test', report.from), /schedule access/)
})
