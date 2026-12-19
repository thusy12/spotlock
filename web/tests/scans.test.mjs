import test from 'node:test'
import assert from 'node:assert/strict'
import { cachedRoster, checkIn, fingerprint, manifest, offlineScan, syncPending } from '../src/scans.ts'

const payload = 'test-payload'
const ticketId = crypto.randomUUID()
const slotId = crypto.randomUUID()
const scan = {
  key: crypto.randomUUID(), deviceId: crypto.randomUUID(), door: 'East',
  slotId, scannedAt: new Date().toISOString(), payload,
}
async function fixture() {
  return {
    slot: { id: slotId, endsAt: new Date(Date.now() + 3600000).toISOString() },
    zone: 'Asia/Colombo', pending: [], conflicts: [],
    tickets: [{ ticketId, name: 'Sam', orderId: crypto.randomUUID(), position: 2, digest: await fingerprint(payload) }],
  }
}

test('offline QR match queues one admission without storing the ticket payload', async () => {
  const data = await fixture()
  assert.equal((await offlineScan(data, scan)).result, 'VALID')
  const reloaded = JSON.parse(JSON.stringify(data))
  const duplicate = await offlineScan(reloaded, { ...scan, door: 'West', key: crypto.randomUUID() })
  assert.equal(duplicate.result, 'ALREADY_USED')
  assert.equal(duplicate.door, 'East')
  assert.equal(duplicate.usedAt, scan.scannedAt)
  assert.equal(reloaded.pending.length, 1)
  assert.equal(reloaded.pending[0].ticketId, ticketId)
  assert.equal(reloaded.pending[0].key, scan.key)
  assert.ok(!JSON.stringify(reloaded).includes(payload))
})

test('another session, a changed QR or a closed session cannot be admitted offline', async () => {
  const data = await fixture()
  assert.equal((await offlineScan(data, { ...scan, slotId: crypto.randomUUID() })).result, 'INVALID')
  assert.equal((await offlineScan(data, { ...scan, payload: payload + 'x' })).result, 'INVALID')
  data.slot.endsAt = new Date(0).toISOString()
  assert.equal((await offlineScan(data, scan)).result, 'INVALID')
  assert.equal(data.pending.length, 0)
})

test('a failed sync keeps the original key and a second door conflict does not overwrite the winner', async () => {
  const data = await fixture()
  await offlineScan(data, scan)
  await assert.rejects(syncPending(data, async () => { throw new Error('Offline') }, () => assert.fail()), /Offline/)
  assert.equal(data.pending.length, 1)
  let saves = 0
  await syncPending(data, async request => {
    assert.equal(request.key, scan.key)
    return { result: 'ALREADY_USED', door: 'North', usedAt: scan.scannedAt, ticketId }
  }, () => saves++)
  assert.equal(data.tickets[0].door, 'North')
  assert.match(data.conflicts[0], /Sam.*North/)
  assert.equal(saves, 1)
  assert.equal(data.pending.length, 0)
})

test('expired rosters retain unsent scans and clear after sync', async t => {
  const data = await fixture()
  await offlineScan(data, scan)
  data.slot.endsAt = new Date(0).toISOString()
  const storage = new Map([['account', JSON.stringify(data)]])
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'localStorage')
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: {
    getItem: key => storage.get(key), removeItem: key => storage.delete(key),
  } })
  t.after(() => {
    if (previous) Object.defineProperty(globalThis, 'localStorage', previous)
    else delete globalThis.localStorage
  })
  assert.equal(cachedRoster('account').pending.length, 1)
  await syncPending(data, async () => ({ ticketId, result: 'VALID', usedAt: scan.scannedAt, door: 'East' }),
    () => storage.set('account', JSON.stringify(data)))
  assert.equal(cachedRoster('account'), null)
  assert.equal(storage.size, 0)
})

test('staff credentials stay in headers and retries reuse the scan ID', async t => {
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(init.headers.Authorization, 'Bearer staff')
    assert.equal(init.cache, 'no-store')
    if (init.method === 'POST') {
      assert.equal(url.pathname, '/check-ins')
      assert.equal(init.headers['Idempotency-Key'], scan.key)
      const body = JSON.parse(init.body)
      assert.equal(body.payload, payload)
      assert.equal(body.key, undefined)
      return Response.json({ result: 'VALID' })
    }
    assert.equal(url.pathname, '/check-ins/manifest')
    assert.equal(url.search, '?slotId=' + slotId)
    return Response.json([])
  })
  assert.deepEqual(await manifest('http://localhost', 'staff', slotId), [])
  assert.equal((await checkIn('http://localhost', 'staff', scan)).result, 'VALID')
})
