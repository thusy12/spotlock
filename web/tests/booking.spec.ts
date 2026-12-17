import { test, expect } from '@playwright/test'

test.use({ channel: process.env.SPOTLOCK_BROWSER || undefined })

test('widget opens a class booking and the guest receives a persistent QR ticket', async ({ page }) => {
  test.setTimeout(90000)
  await page.goto('http://localhost:5173/widget-demo.html')
  const opened = page.context().waitForEvent('page')
  await page.getByRole('link', { name: 'Book a spot' }).click()
  const booking = await opened
  await booking.getByRole('link', { name: /Studio Tour/ }).click()
  await booking.locator('.slot-choice:enabled').first().click()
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
})
