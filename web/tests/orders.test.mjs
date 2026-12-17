import test from 'node:test'
import assert from 'node:assert/strict'
import { cancellation, emailTicket, checkout, receipt, selections, ticketState } from '../src/orders.ts'

test('accept an email fragment only for the linked receipt', () => {
  const id = '11111111-2222-3333-4444-555555555555'
  const token = 'guest1.tenant.' + id + '.123.signature'
  const hash = '#ticket=' + token
  assert.deepEqual(emailTicket('/tickets/' + id, hash), { id, token })
  assert.equal(emailTicket('/tickets/' + id.replace('1', '2'), hash), null)
  assert.equal(emailTicket('/tickets/' + id, ''), null)
  assert.equal(emailTicket('/demo-studio', hash), null)
})

test('a rejected email link cannot overwrite a saved ticket', async t => {
  const storage = { setItem: t.mock.fn() }
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'sessionStorage')
  Object.defineProperty(globalThis, 'sessionStorage', { value: storage, configurable: true })
  t.after(() => {
    if (previous) Object.defineProperty(globalThis, 'sessionStorage', previous)
    else delete globalThis.sessionStorage
  })
  const responses = [new Response(null, { status: 404 }), Response.json({ id: 'order' },
    { headers: { 'X-Order-Token': 'server-verified' } })]
  t.mock.method(globalThis, 'fetch', async () => responses.shift())
  await assert.rejects(receipt(base, 'order', 'forged', undefined, true), /invalid or expired/)
  assert.equal(storage.setItem.mock.callCount(), 0)
  await receipt(base, 'order', 'valid', undefined, true)
  assert.deepEqual(storage.setItem.mock.calls[0].arguments, ['spotlock.email:order', 'server-verified'])
})

const base = 'http://localhost:8080'

test('preview is read-only and a zero refund still requires an explicit POST', async t => {
  const request = t.mock.method(globalThis, 'fetch', async () => Response.json({ refund: 0, currency: 'LKR' }))
  await cancellation(base, 'order', 'signed')
  await cancellation(base, 'order', 'signed', 0)
  const [preview, confirm] = request.mock.calls.map(call => call.arguments)
  assert.equal(preview[0].href, base + '/public/orders/order/cancel')
  assert.equal(preview[1].method, 'GET')
  assert.equal(preview[1].body, undefined)
  assert.equal(confirm[1].method, 'POST')
  assert.equal(confirm[1].headers['X-Order-Token'], 'signed')
  assert.equal(confirm[1].headers['Idempotency-Key'], 'cancel-order')
  assert.deepEqual(JSON.parse(confirm[1].body), { expectedRefund: 0 })
  assert.equal(ticketState({ status: 'CANCELLED', tickets: [{}] }, Date.now()), 'cancelled')
})

test('a changed refund requires another review', async t => {
  t.mock.method(globalThis, 'fetch', async () => new Response(null, { status: 409 }))
  await assert.rejects(cancellation(base, 'order', 'signed', 4500), /Review/)
})
const guest = { name: 'Ada', email: 'ada@example.com', phone: null }
test('combine ticket tiers while preserving the held quantity', () => {
  assert.deepEqual(selections(['Adult', 'Child', 'Adult']), [
    { name: 'Adult', quantity: 2 }, { name: 'Child', quantity: 1 },
  ])
})

test('checkout leaves amounts to the server and uses a header for guest access', async t => {
  const order = { id: 'order', status: 'CONFIRMED', total: 0, currency: 'LKR' }
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    if (init.method === 'POST') {
      assert.equal(url.pathname, '/public/orders')
      assert.deepEqual(JSON.parse(init.body), { holdId: 'hold', customer: guest, tiers: [{ name: 'Free', quantity: 1 }] })
      return Response.json(order, { status: 201, headers: { 'X-Order-Token': 'guest-token' } })
    }
    assert.equal(url.href, base + '/public/orders/order')
    assert.equal(init.headers['X-Order-Token'], 'guest-token')
    assert.equal(init.cache, 'no-store')
    return Response.json({ ...order, tickets: [] })
  })
  const created = await checkout(base, 'hold', guest, ['Free'])
  assert.equal(ticketState(await receipt(base, created.order.id, created.token), Date.now()), 'issuing')
})

test('a QR appears only after confirmation and ticket issuance', () => {
  const data = { status: 'PENDING_PAYMENT', holdExpiresAt: '2026-01-01T00:00:00Z', tickets: [{ position: 1 }] }
  assert.equal(ticketState(data, 0), 'waiting')
  assert.equal(ticketState(data, Date.parse(data.holdExpiresAt)), 'expired')
  assert.equal(ticketState({ ...data, status: 'CONFIRMED' }, 0), 'ready')
  assert.equal(ticketState({ ...data, status: 'FAILED' }, 0), 'failed')
  assert.equal(ticketState({ ...data, status: 'REFUNDED' }, 0), 'refunded')
})

test('an expired hold and a missing access token block checkout', async t => {
  const responses = [new Response(null, { status: 404 }), Response.json({})]
  t.mock.method(globalThis, 'fetch', async () => responses.shift())
  await assert.rejects(checkout(base, 'hold', guest, ['Adult']), /hold has ended/)
  await assert.rejects(checkout(base, 'hold', guest, ['Adult']), /Missing order access/)
})
