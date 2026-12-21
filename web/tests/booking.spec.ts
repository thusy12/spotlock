import { test, expect } from '@playwright/test'

test.use({ channel: process.env.SPOTLOCK_BROWSER || undefined })

test('widget opens a class booking and the guest receives a persistent QR ticket', async ({ page, browser }) => {
  test.setTimeout(90000)
  await page.goto('http://localhost:5173/widget-demo.html')
  const opened = page.context().waitForEvent('page')
  await page.getByRole('link', { name: 'Book a spot' }).click()
  const booking = await opened
  await booking.getByRole('link', { name: /Studio Tour/ }).click()
  await booking.locator('.slot-choice:enabled').filter({ hasNot: booking.locator('.full') }).first().click()
  await booking.getByRole('button', { name: 'Reserve 1 spot' }).click()
  await booking.getByLabel('Full name').fill('Browser Test')
  await booking.getByLabel('Email address').fill('browser-' + Date.now() + '@example.com')
  const order = booking.waitForResponse(response =>
    response.request().method() === 'POST' && new URL(response.url()).pathname === '/public/orders')
  await booking.getByRole('button', { name: 'Confirm free booking' }).click()
  const result = await order
  expect(result.status()).toBe(201)
  await expect(booking.locator('.ticket svg')).toBeVisible({ timeout: 30000 })
  await booking.reload()
  await expect(booking.locator('.ticket svg')).toBeVisible()
  const guest = await browser.newContext()
  const signed = await guest.newPage()
  try {
    const token = await result.headerValue('X-Order-Token')
    if (!token) throw new Error('Missing guest link')
    await signed.goto(booking.url() + '#ticket=' + token)
    await signed.getByRole('button', { name: 'Review cancellation' }).click()
    await expect(signed.getByText(/Refund under the cancellation policy/)).toBeVisible()
    await expect(signed.locator('.ticket svg')).toBeVisible()
    await signed.getByRole('button', { name: 'Confirm cancellation' }).click()
    await expect(signed.getByText('Booking cancelled')).toBeVisible()
    await signed.reload()
    await expect(signed.getByText('No refund is due.')).toBeVisible()
    await expect(signed.locator('.ticket svg')).toHaveCount(0)
  } finally {
    await guest.close()
  }
})

test('a hold reaches a second guest in both seat views without reloading', async ({ page, browser }) => {
  test.setTimeout(90000)
  const other = await browser.newContext({ viewport: { width: 390, height: 844 } })
  const observer = await other.newPage()
  try {
    for (const guest of [page, observer]) {
      await guest.goto('http://localhost:5173/demo-hall')
      await guest.locator('.slot-choice').first().click()
      await expect(guest.getByText(/Live ·/)).toBeVisible({ timeout: 12000 })
    }
    const seat = page.getByRole('button', { name: /Floor, row A, seat 1, accessible.*available/ })
    await seat.click()
    await observer.getByRole('button', { name: 'List', exact: true }).click()
    const watched = observer.getByRole('button', { name: /Floor, row A, seat 1, accessible/ })
    await expect(watched).toBeEnabled()
    await page.getByRole('button', { name: 'Reserve seat' }).click()
    await expect(page.getByRole('heading', { name: 'Guest checkout' })).toBeVisible()
    await expect(page.getByRole('combobox')).toHaveValue('0')
    await expect(page.getByRole('option')).toHaveCount(1)
    await expect(page.getByRole('option')).toHaveText(/Floor/)
    await expect(watched).toHaveAccessibleName(/held/, { timeout: 8000 })
    await expect(watched).toBeDisabled()
    await expect(observer.getByText(/Seat A1 is now held/)).toBeVisible()
    await observer.getByRole('button', { name: 'Map', exact: true }).click()
    await expect(watched).toBeDisabled()
    await expect(observer.getByRole('button', { name: /Floor, row A, seat 2/ })).toBeEnabled()
  } finally {
    await other.close()
  }
})

test('a guest keeps their place after reload and sends the pass only on the sale hold', async ({ page }) => {
  test.setTimeout(60000)
  const keys = new Set<string>()
  let admitted = false
  let pass = ''
  const start = Date.now() + 86400000
  await page.route('**/public/queue-show/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/offerings')) {
      await route.fulfill({ json: [{ id: 'night', name: 'Night show', type: 'CLASS', durationMinutes: 60,
        priceTiers: [{ name: 'Guest', price: { amount: 0, currency: 'USD' } }] }] })
    } else if (path.endsWith('/availability')) {
      await route.fulfill({ json: { saleId: 'flash', offeringId: 'night', timeZone: 'UTC',
        slots: [{ slotId: 'slot', startsAt: new Date(start), endsAt: new Date(start + 3600000), remainingCapacity: 5 }] } })
    } else if (path.endsWith('/sales/flash/holds')) {
      pass = route.request().headers()['x-admission-token']
      await route.fulfill({ status: 201, json: { holdId: 'hold', slotId: 'slot', quantity: 1,
        seatIds: [], expiresAt: new Date(Date.now() + 300000) } })
    } else await route.abort()
  })
  await page.route('**/public/sales/flash/queue**', async route => {
    if (route.request().method() === 'POST') keys.add(route.request().headers()['idempotency-key'])
    await route.fulfill({ json: { visitorId: 'visitor', position: admitted ? 0 : 17, provisional: false,
      estimatedWaitSeconds: 80, admissionToken: admitted ? 'admitted-pass' : null,
      expiresAt: admitted ? new Date(Date.now() + 300000) : null } })
  })
  await page.goto('http://localhost:5173/queue-show')
  await page.getByRole('button', { name: 'Join queue' }).click()
  await expect(page.getByText('Position 17')).toBeVisible()
  await expect(page.locator('.slot-choice')).toHaveCount(0)
  await page.reload()
  await expect(page.getByText('Position 17')).toBeVisible()
  expect(keys.size).toBe(1)
  expect([...keys][0]).toBeTruthy()
  admitted = true
  await page.locator('.slot-choice').first().click()
  await page.getByRole('button', { name: 'Reserve 1 spot' }).click()
  await expect(page.getByRole('heading', { name: 'Guest checkout' })).toBeVisible()
  expect(pass).toBe('admitted-pass')
})
