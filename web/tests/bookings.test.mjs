import test from 'node:test'
import assert from 'node:assert/strict'
import { loadBookings, resend } from '../src/bookings.ts'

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
