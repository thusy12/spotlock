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

test('owner reviews a no-show estimate without changing a booking', async ({ page }) => {
  const sample = JSON.parse(process.env.SPOTLOCK_RISK_SAMPLE || 'null') ?? {
    orderId: id, auditId: randomUUID(), trainingSource: 'SYNTHETIC', probability: 0.0878,
    reasons: ['Booking lead time lowers the estimate compared with 14 days.',
      'Checkout time lowers the estimate compared with 4 minutes.'],
  }
  await page.addInitScript(() => {
    sessionStorage.setItem('oidc.user:http://localhost:8081/realms/spotlock:spotlock-web', JSON.stringify({
      access_token: 'owner', token_type: 'Bearer', profile: { sub: 'owner' }, expires_at: Date.now() / 1000 + 3600,
    }))
  })
  const today = new Date().toISOString().slice(0, 10)
  const slot = { id: slotId, name: 'Pottery', capacity: 10, sold: 1, held: 0, startsAt, endsAt: startsAt, status: 'OPEN' }
  let reads = 0
  const writes: string[] = []
  await page.route('http://127.0.0.1:8080/**', route => {
    const req = route.request()
    if (req.method() === 'OPTIONS') return route.fallback()
    const url = new URL(req.url())
    expect(req.headers()['authorization']).toBe('Bearer owner')
    if (req.method() === 'POST') writes.push(url.pathname)
    if (url.pathname === '/slots') return route.fulfill({ json: { business: 'Studio', timeZone: 'UTC',
      slug: 'studio', today, from: today, to: today, slots: [slot] } })
    if (url.pathname === '/orders') return route.fulfill({ json: [{ id: sample.orderId, slotId, startsAt,
      name: 'Alex', email: 'alex@example.org', status: 'CONFIRMED', quantity: 1, total: 10, currency: 'USD' }] })
    if (url.pathname === '/predictions/no-show') {
      expect(url.searchParams.get('slotId')).toBe(slotId)
      expect(url.searchParams.get('orderId')).toBe(sample.orderId)
      reads++
      return route.fulfill({ json: [sample] })
    }
    if (url.pathname === '/predictions/' + sample.auditId + '/decision') {
      expect(req.headers()['idempotency-key']).toBeTruthy()
      expect(url.searchParams.get('decision')).toBe('USEFUL')
      return route.fulfill({ status: 204 })
    }
    return route.abort()
  })
  await page.goto(web + '/console')
  await page.getByRole('button', { name: 'Bookings', exact: true }).click()
  await page.getByText('Show no-show risk').click()
  await expect(page.getByText('No-show risk ' + Math.round(sample.probability * 100) + '%')).toBeVisible()
  await expect(page.getByText('Demo estimate from synthetic bookings.')).toBeVisible()
  for (const reason of sample.reasons) await expect(page.getByText(reason)).toBeVisible()
  await expect(page.getByText('Audit ID ' + sample.auditId)).toBeVisible()
  await page.getByText('Useful', { exact: true }).click()
  await expect(page.getByText('Marked useful')).toBeVisible()
  expect(reads).toBe(1)
  expect(writes).toEqual(['/predictions/' + sample.auditId + '/decision'])
})

for (const action of ['extra session', 'waitlist order', 'stale preview', 'staff access']) {
  test('suggestions require explicit manager approval for ' + action, async ({ page }) => {
    const role = action === 'staff access' ? 'STAFF' : action === 'extra session' ? 'OWNER' : 'MANAGER'
    const claims = Buffer.from(JSON.stringify({ tenant_id: tenant, realm_access: { roles: [role] } })).toString('base64url')
    const token = 'header.' + claims + '.signature'
    await page.addInitScript(token => {
      sessionStorage.setItem('oidc.user:http://localhost:8081/realms/spotlock:spotlock-web', JSON.stringify({
        access_token: token, token_type: 'Bearer', profile: { sub: 'reviewer' }, expires_at: Date.now() / 1000 + 3600,
      }))
    }, token)
    const today = new Date().toISOString().slice(0, 10)
    const future = (hours: number) => new Date(Date.now() + hours * 3600000).toISOString()
    const slot = { id: slotId, name: 'Pottery', capacity: 4, sold: 4, held: 0,
      startsAt: future(48), endsAt: future(49), status: 'OPEN' }
    const session = { id: randomUUID(), start: slot.endsAt, end: future(50), capacity: 4 }
    const ranking = { id: randomUUID(), groups: [
      { id: randomUUID(), position: 2, quantity: 2, attendance: 0.92 },
      { id: randomUUID(), position: 1, quantity: 3, attendance: 0.78 },
    ] }
    const writes: string[] = []
    let reviews = 0
    await page.route('http://127.0.0.1:8080/**', route => {
      const req = route.request()
      if (req.method() === 'OPTIONS') return route.fallback()
      const url = new URL(req.url())
      expect(req.headers()['authorization']).toBe('Bearer ' + token)
      if (req.method() === 'POST') {
        writes.push(url.pathname)
        const plan = action === 'extra session' ? session : ranking
        expect(req.headers()['idempotency-key']).toBe(plan.id)
        return route.fulfill({ status: action === 'stale preview' ? 409 : 204 })
      }
      if (url.pathname === '/slots') return route.fulfill({ json: { business: 'Studio', timeZone: 'UTC',
        slug: 'studio', today, from: today, to: today, slots: [slot] } })
      if (url.pathname === '/orders') return route.fulfill({ json: [] })
      if (url.pathname === '/suggestions') {
        expect(url.searchParams.get('slotId')).toBe(slotId)
        reviews++
        return route.fulfill({ json: { waiting: 5, session, ranking } })
      }
      return route.abort()
    })
    await page.goto(web + '/console')
    await page.getByRole('button', { name: 'Bookings', exact: true }).click()
    await expect(page.getByText('No matching bookings this week.')).toBeVisible()
    const panel = page.getByText('Schedule and waitlist suggestions')
    if (role === 'STAFF') {
      await expect(panel).toHaveCount(0)
      expect(reviews).toBe(0)
      expect(writes).toEqual([])
      return
    }
    await panel.click()
    await page.getByLabel('Session for suggestions').selectOption(slotId)
    await page.getByText('Review suggestions').click()
    await expect(page.getByText(/Guests are waiting for 5 spots/)).toBeVisible()
    await expect(page.getByText(/Current #2 .*92% estimated attendance/)).toBeVisible()
    expect(reviews).toBe(1)
    expect(writes).toEqual([])
    const extra = action === 'extra session'
    await page.getByText(extra ? 'Apply extra session' : 'Apply waitlist order').click()
    if (action === 'stale preview') {
      await expect(page.getByRole('alert')).toContainText('Review again')
    } else {
      await expect(page.getByText(extra ? /Extra session added/ : /Waitlist order updated/)).toBeVisible()
    }
    expect(writes).toEqual(['/suggestions/' + (extra ? session.id : ranking.id) + '/apply'])
  })
}

test('owner downloads weekly report and sees usage and failed webhook replay', async ({ page }) => {
  const claims = Buffer.from(JSON.stringify({ tenant_id: tenant, realm_access: { roles: ['OWNER'] } })).toString('base64url')
  await page.addInitScript(token => {
    sessionStorage.setItem('oidc.user:http://localhost:8081/realms/spotlock:spotlock-web', JSON.stringify({
      access_token: token, token_type: 'Bearer', profile: { sub: 'owner' }, expires_at: Date.now() / 1000 + 3600,
    }))
  }, 'header.' + claims + '.signature')
  let replayed = false
  const data: Record<string, unknown> = {
    '/slots': { business: 'Studio', timeZone: 'UTC', slug: 'studio', today: '2026-12-21', from: '2026-12-21',
      to: '2026-12-28', slots: [{ id: slotId, name: 'Pottery', offeringId: id, startsAt, endsAt: startsAt,
        sold: 2, capacity: 4, held: 0, status: 'OPEN' }] },
    '/orders': [], '/webhook-subscriptions': [],
    '/reports/sales': [{ slotId, currency: 'USD', net: '19.90', eligible: 2, missed: 1 }],
    '/reports/refills': [{ slotId, offered: 4, filled: 1 }],
    '/tenant/plan': { name: 'PRO', activeKeys: 1, keyLimit: 25, webhooks: true },
    '/usage/orders': [{ month: '2026-11', bookings: 2, tickets: 3 }, { month: '2026-12', bookings: 1, tickets: 2 }],
    '/usage/ai': [{ month: '2026-12', predictions: 3, drafts: 4 }],
  }
  await page.route('http://127.0.0.1:8080/**', route => {
    const req = route.request()
    if (req.method() === 'OPTIONS') return route.fallback()
    const path = new URL(req.url()).pathname
    if (path === '/webhook-deliveries/' + id + '/replay') {
      expect(req.headers()['idempotency-key']).toBeTruthy()
      replayed = true
      return route.fulfill({ status: 202 })
    }
    if (path === '/webhook-deliveries') return route.fulfill({ json: [
      { id, type: 'order.confirmed', active: true, attempts: 2, status: replayed ? 'PENDING' : 'FAILED' },
    ] })
    return path in data ? route.fulfill({ json: data[path] }) : route.abort()
  })
  await page.goto(web + '/console')
  await page.getByRole('button', { name: 'Bookings', exact: true }).click()
  await page.getByText('Reports and usage').click()
  await expect(page.getByText('USD 19.90')).toBeVisible()
  await expect(page.getByText('25.00%')).toBeVisible()
  await expect(page.getByText(/3 predictions.*4 drafts/)).toBeVisible()
  const months = page.locator('.business-reports p').filter({ hasText: /^2026-/ })
  await expect(months).toHaveText([/^2026-12/, /^2026-11/])
  const download = page.waitForEvent('download')
  await page.getByText('Download CSV').click()
  expect((await download).suggestedFilename()).toBe('spotlock-2026-12-21.csv')
  await page.getByText('Replay', { exact: true }).click()
  await expect(page.getByText(/order.confirmed.*PENDING/)).toBeVisible()
})
