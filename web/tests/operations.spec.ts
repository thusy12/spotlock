import { test, expect } from '@playwright/test'
import { randomUUID } from 'node:crypto'

test.use({ channel: process.env.SPOTLOCK_BROWSER || undefined })
const web = process.env.SPOTLOCK_WEB_URL || 'http://localhost:5173'
const id = randomUUID()
const tenant = randomUUID()
const slotId = randomUUID()
const holdId = randomUUID()
const startsAt = new Date(Date.now() + 3600000).toISOString()

test.beforeEach(async ({ page }) => {
  await page.route('http://127.0.0.1:8080/**', route => {
    if (route.request().method() !== 'OPTIONS') return route.fallback()
    return route.fulfill({ headers: {
      'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Methods': 'GET,POST',
      'Access-Control-Allow-Headers': 'authorization,content-type,idempotency-key,x-order-token',
    } })
  })
})

test('staff reserve before collecting cash and can request a reminder', async ({ page }) => {
  await page.addInitScript(() => {
    sessionStorage.setItem('oidc.user:http://localhost:8081/realms/spotlock:spotlock-web', JSON.stringify({
      access_token: 'demo', token_type: 'Bearer', profile: { sub: 'staff' }, expires_at: Date.now() / 1000 + 3600,
    }))
  })
  const today = new Date().toISOString().slice(0, 10)
  const slot = { id: slotId, name: 'Yoga', offeringId: 'yoga', capacity: 4, sold: 0, held: 0,
    startsAt, endsAt: startsAt, status: 'OPEN' }
  let sold = false
  let reminded = false
  let key = ''
  await page.route('http://127.0.0.1:8080/**', route => {
    const req = route.request()
    if (req.method() === 'OPTIONS') return route.fallback()
    const path = new URL(req.url()).pathname
    if (path === '/slots') return route.fulfill({ json: { business: 'Studio', timeZone: 'UTC',
      slug: 'studio', today, from: today, to: today, slots: [slot] } })
    if (path === '/orders') return route.fulfill({ json: sold ? [{ id, slotId, startsAt, name: 'Sam',
      email: 'sam@example.org', status: 'CONFIRMED', quantity: 2, total: 25, currency: 'USD',
      offlineMethod: 'CASH', resendable: true, reminded }] : [] })
    if (path === '/public/studio/offerings') return route.fulfill({ json: [{ id: 'yoga',
      priceTiers: [{ name: 'Adult', price: { amount: 12.5, currency: 'USD' } }] }] })
    if (path === '/public/studio/holds') {
      key = req.headers()['idempotency-key']
      return route.fulfill({ json: { holdId, slotId, quantity: 2, expiresAt: startsAt } })
    }
    if (path === '/orders/walk-in') {
      expect(req.headers()['authorization']).toBe('Bearer demo')
      expect(req.headers()['idempotency-key']).toBe(key)
      expect(req.postDataJSON()).toMatchObject({ method: 'CASH', expectedTotal: 25, booking: { holdId } })
      sold = true
      return route.fulfill({ status: 201, json: { id } })
    }
    if (path === '/orders/' + id + '/remind') {
      reminded = true
      return route.fulfill({ status: 202 })
    }
    return route.abort()
  })
  await page.goto(web + '/console')
  await page.getByRole('button', { name: 'Bookings', exact: true }).click()
  await page.getByText('Add walk-in').click()
  await page.getByLabel('Walk-in session').selectOption(slotId)
  await page.getByLabel('Walk-in price').selectOption('Adult')
  await page.getByLabel('Spots').fill('2')
  await page.getByLabel('Guest name').fill('Sam')
  await page.getByLabel('Guest email').fill('sam@example.org')
  await page.getByText('Reserve spots').click()
  await expect(page.getByText('Record payment received')).toBeVisible()
  expect(sold).toBe(false)
  await page.getByText('Record payment received').click()
  await page.getByText('Send reminder').click()
  await expect(page.getByText('Reminder requested')).toBeVisible()
})

for (const keep of [true, false]) {
  test('signed reminder allows explicit ' + (keep ? 'confirmation' : 'release'), async ({ page }) => {
    const token = ['guest1', tenant, id, '123', 'test'].join('.')
    const url = '/public/orders/' + id
    let action = ''
    await page.route('http://127.0.0.1:8080/**', route => {
      const req = route.request()
      if (req.method() === 'OPTIONS') return route.fallback()
      const path = new URL(req.url()).pathname
      expect(req.headers()['x-order-token']).toBe(token)
      if (req.method() === 'POST') {
        expect(req.headers()['idempotency-key']).toBeTruthy()
        action = path
        if (keep) return route.fulfill({ status: 204 })
        expect(req.postDataJSON()).toEqual({ expectedRefund: 5 })
      }
      if (path === url + '/cancel') return route.fulfill({ json: { refund: 5, currency: 'USD', cancelled: !!action } })
      return route.fulfill({ json: { id, status: 'CONFIRMED', currency: 'USD', total: 10,
        tickets: [{ position: 1, qrPayload: 'test' }], awaitingReply: !action, attending: !!action } })
    })
    await page.goto(web + '/tickets/' + id + '#ticket=' + token)
    await expect(page.getByText(/Refund under/)).toBeVisible()
    expect(action).toBe('')
    await page.getByText(keep ? 'Confirm attendance' : 'Release all spots').click()
    await expect(page.getByText(keep ? /Attendance confirmed/ : /Refund pending/)).toBeVisible()
    expect(action).toBe(url + (keep ? '/attendance' : '/cancel'))
  })
}
