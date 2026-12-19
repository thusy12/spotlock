import test from 'node:test'
import assert from 'node:assert/strict'
import { acceptOffer, joinWaitlist, offerLink, previewOffer } from '../src/waitlist.ts'

const base = 'http://localhost'
const id = 'b79930de-a955-4d2f-9b1c-4570399ffc82'
const token = 'bfa703d4-2cdd-49a1-b597-daea056e18c2'
const link = offerLink('/demo/activity', '#offer=' + id + '&token=' + token)

test('full slot join sends contact and group size with a stable request key', async t => {
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url.pathname, '/public/demo/waitlist')
    assert.equal(init.method, 'POST')
    assert.equal(init.headers['Idempotency-Key'], 'join-key')
    assert.deepEqual(JSON.parse(init.body), { slotId: id, quantity: 2, email: 'test@example.com' })
    return new Response(null, { status: 202 })
  })
  await joinWaitlist(base, 'demo', id, 2, 'test@example.com', 'join-key')
})

test('preview keeps the token out of the URL and only confirmation creates a hold', async t => {
  assert.equal(offerLink('/demo/activity', '#offer=' + id), null)
  assert.equal(offerLink('/demo/activity', '#offer=invalid&token=' + token), null)
  const calls = []
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url.search, '?tenantSlug=demo')
    assert.equal(init.headers.get('X-Offer-Token'), token)
    assert.equal(init.cache, 'no-store')
    if (init.method === 'POST') assert.equal(init.headers.get('Idempotency-Key'), id)
    calls.push([init.method, url.pathname])
    return Response.json({ quantity: 2 })
  })
  await previewOffer(base, 'demo', link)
  await acceptOffer(base, 'demo', link)
  assert.deepEqual(calls, [['GET', '/public/waitlist-offers/' + id], ['POST', '/public/waitlist-offers/' + id + '/accept']])
})

test('expired invitations direct guests back to the calendar', async t => {
  t.mock.method(globalThis, 'fetch', async () => new Response(null, { status: 410 }))
  await assert.rejects(acceptOffer(base, 'demo', link), /expired/)
})
