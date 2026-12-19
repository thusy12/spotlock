import test from 'node:test'
import assert from 'node:assert/strict'
import { loadBookings, resend, staffCancellation } from '../src/bookings.ts'

test('week and status use the business zone and tenant comes from the token', async t => {
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url.pathname, '/orders')
    assert.deepEqual(Object.fromEntries(url.searchParams), { from: '2026-12-14', zone: 'Asia/Colombo', status: 'CONFIRMED' })
    assert.equal(init.headers.Authorization, 'Bearer abc')
    assert.equal(init.cache, 'no-store')
    return Response.json([])
  })
  assert.deepEqual(await loadBookings('http://localhost', 'abc', '2026-12-14', 'Asia/Colombo', 'CONFIRMED'), [])
})

test('resend posts only the order id and reports rejected requests', async t => {
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url.pathname, '/orders/123/resend')
    assert.equal(init.method, 'POST')
    assert.equal(init.body, undefined)
    return new Response(null, { status: 404 })
  })
  await assert.rejects(resend('http://localhost', 'abc', '123'), /could not be queued/)
})

test('staff preview and confirmation keep the same refund choice and send an explicit zero', async t => {
  const requests = []
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url.pathname + url.search, '/orders/123/cancel?choice=POLICY')
    assert.equal(init.headers.get('Authorization'), 'Bearer abc')
    requests.push(init)
    return Response.json({ refund: 0, currency: 'LKR' })
  })
  await staffCancellation('http://localhost', 'abc', '123', 'POLICY')
  await staffCancellation('http://localhost', 'abc', '123', 'POLICY', 0)
  assert.equal(requests[0].method, 'GET')
  assert.equal(requests[0].body, undefined)
  assert.equal(requests[1].method, 'POST')
  assert.ok(requests[1].headers.get('Idempotency-Key'))
  assert.deepEqual(JSON.parse(requests[1].body), { expectedRefund: 0 })
})

test('full refund rejects a changed booking without retrying', async t => {
  const request = t.mock.method(globalThis, 'fetch', async url => {
    assert.equal(url.search, '?choice=FULL')
    return new Response(null, { status: 409 })
  })
  await assert.rejects(staffCancellation('http://localhost', 'abc', '123', 'FULL', 12.5), /changed/)
  assert.equal(request.mock.calls.length, 1)
})
