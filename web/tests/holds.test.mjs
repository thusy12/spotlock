import test from 'node:test'
import assert from 'node:assert/strict'
import { attemptFor, countdown, createHold, HoldConflict, secondsLeft } from '../src/holds.ts'

const input = { slotId: 'a', quantity: 2 }
const expiresAt = '2026-12-17T11:00:00Z'
const hold = { ...input, holdId: 'hold-a', expiresAt }
const base = 'http://localhost:8080'

test('timer follows the server deadline, including short holds and background tabs', () => {
  const end = Date.parse(expiresAt)
  assert.equal(countdown(secondsLeft(expiresAt, end - 480200)), '08:00')
  assert.equal(countdown(secondsLeft(expiresAt, end - 480000)), '08:00')
  assert.equal(countdown(secondsLeft(expiresAt, end - 60100)), '01:01')
  assert.equal(secondsLeft(expiresAt, end - 1), 1)
  assert.equal(secondsLeft(expiresAt, end), 0)
  assert.equal(countdown(secondsLeft(expiresAt, end + 5000)), '00:00')
})
test('a retry keeps its key while changed quantities and sessions get new keys', () => {
  const previous = attemptFor(input)
  assert.equal(attemptFor(input, previous).key, previous.key)
  assert.notEqual(attemptFor({ ...input, quantity: 1 }, previous).key, previous.key)
  assert.notEqual(attemptFor({ ...input, slotId: 'b' }, previous).key, previous.key)
})
test('POST sends only slot and quantity and retries a lost response without duplicating the hold', async t => {
  const attempt = attemptFor(input)
  const requests = []
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    requests.push(init.headers['Idempotency-Key'])
    assert.equal(url.pathname, '/public/demo-studio/holds')
    assert.equal(init.method, 'POST')
    assert.deepEqual(JSON.parse(init.body), input)
    if (requests.length === 1) throw new TypeError('network')
    return Response.json(hold, { status: 201 })
  })
  await assert.rejects(createHold(base, 'demo-studio', attempt), /network/)
  assert.deepEqual(await createHold(base, 'demo-studio', attemptFor(input, attempt)), hold)
  assert.deepEqual(requests, [attempt.key, attempt.key])
})
test('capacity conflict requires reselection and malformed confirmations are never displayed', async t => {
  const responses = [new Response(null, { status: 409 }), Response.json({ ...hold, slotId: 'other' })]
  t.mock.method(globalThis, 'fetch', async () => responses.shift())
  await assert.rejects(createHold(base, 'demo-studio', attemptFor(input)), HoldConflict)
  await assert.rejects(createHold(base, 'demo-studio', attemptFor(input)), /Unexpected/)
})

test('seat retries use a stable key and never send a quantity', async t => {
  const choice = { slotId: 'show', seatIds: ['F-A1'] }
  const attempt = attemptFor(choice)
  assert.equal(attemptFor(choice, attempt).key, attempt.key)
  assert.notEqual(attemptFor({ ...choice, seatIds: ['F-A2'] }, attempt).key, attempt.key)
  t.mock.method(globalThis, 'fetch', async (_url, init) => {
    assert.deepEqual(JSON.parse(init.body), choice)
    return Response.json({ ...hold, ...choice, quantity: 1 }, { status: 201 })
  })
  assert.deepEqual((await createHold(base, 'demo-hall', attempt)).seatIds, choice.seatIds)
})
