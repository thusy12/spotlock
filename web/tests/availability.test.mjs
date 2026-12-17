import test from 'node:test'
import assert from 'node:assert/strict'
import { freeOfferings, availabilityUrl, capacityLabel, groupDays, offeringsUrl, getJson } from '../src/availability.ts'

test('free guest demo excludes paid, mixed and missing price tiers', () => {
  const tour = { priceTiers: [{ price: { amount: 0 } }] }
  const paid = { priceTiers: [{ price: { amount: 100 } }] }
  const mixed = { priceTiers: [...tour.priceTiers, ...paid.priceTiers] }
  assert.deepEqual(freeOfferings([tour, paid, mixed, { priceTiers: [] }]), [tour])
})

const gateway = 'http://localhost:8080'
test('tenant URL uses the gateway and rejects path traversal', () => {
  assert.equal(offeringsUrl(gateway, 'demo-studio').pathname, '/public/demo-studio/offerings')
  assert.throws(() => offeringsUrl(gateway, '../tenant'))
})
test('availability uses a half-open 30-day window across year boundaries', () => {
  const url = availabilityUrl(gateway, 'studio', 'abc', new Date('2026-12-15T00:00Z'))
  assert.equal(url.pathname, '/public/studio/offerings/abc/availability')
  assert.equal(url.searchParams.get('from'), '2026-12-15T00:00:00.000Z')
  assert.equal(url.searchParams.get('to'), '2027-01-14T00:00:00.000Z')
})
test('dates use venue midnight even when both slots have the same UTC date', () => {
  const slots = ['18:00', '18:30'].map(time => ({ startsAt: '2026-12-15T' + time + ':00Z' }))
  const days = groupDays({ timeZone: 'Asia/Colombo', slots })
  assert.deepEqual([...days.values()], [[slots[0]], [slots[1]]])
  assert.equal(groupDays({ timeZone: 'UTC', slots: [] }).size, 0)
})
test('capacity labels distinguish full and last spot', () => {
  assert.deepEqual([0, 1, 6].map(capacityLabel), ['Full', '1 spot left', '6 spots left'])
})
test('missing business and rate limits do not look like empty calendars', async t => {
  const signal = new AbortController().signal
  for (const [status, message] of [[404, /business/], [429, /minute/], [503, /unavailable/]]) {
    t.mock.method(globalThis, 'fetch', async () => new Response(null, { status }))
    await assert.rejects(getJson(gateway, signal), message)
    t.mock.restoreAll()
  }
})
