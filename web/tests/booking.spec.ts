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
