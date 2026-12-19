import { test, expect } from '@playwright/test'
import { randomUUID, createHash } from 'node:crypto'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { QRCodeSVG } from 'qrcode.react'

test.use({ channel: process.env.SPOTLOCK_BROWSER || undefined, viewport: { width: 390, height: 844 } })

test('an offline scan survives reload, blocks a duplicate and syncs once', async ({ page, context }) => {
  const tenant = randomUUID()
  const slotId = randomUUID()
  const orderId = randomUUID()
  const ticketId = randomUUID()
  const payload = ['v1', tenant, orderId, slotId, ticketId, 'test-signature'].join('.')
  const digest = createHash('sha256').update(payload).digest('hex')
  const qr = renderToStaticMarkup(createElement(QRCodeSVG,
    { value: payload, size: 440, marginSize: 4, xmlns: 'http://www.w3.org/2000/svg' }))
  const token = 'demo.' + Buffer.from(JSON.stringify({ tenant_id: tenant })).toString('base64url') + '.test'
  await page.addInitScript(({ token, qr }) => {
    sessionStorage.setItem('oidc.user:http://localhost:8081/realms/spotlock:spotlock-web', JSON.stringify({
      access_token: token, token_type: 'Bearer', profile: { sub: 'door-test' }, expires_at: Date.now() / 1000 + 3600,
    }))
    // Exercise the bundled ZXing decoder even on a browser with a native detector.
    Reflect.deleteProperty(window, 'BarcodeDetector')
    navigator.mediaDevices.getUserMedia = async () => {
      const canvas = document.createElement('canvas')
      canvas.width = 640
      canvas.height = 480
      const ctx = canvas.getContext('2d')!
      const image = new Image()
      image.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(qr)
      await image.decode()
      const stream = canvas.captureStream(10)
      const timer = setInterval(() => {
        if (!stream.active) clearInterval(timer)
        ctx.fillStyle = '#fff'
        ctx.fillRect(0, 0, 640, 480)
        ctx.drawImage(image, 100, 20)
      }, 80)
      return stream
    }
  }, { token, qr })
  const slot = { id: slotId, name: 'Yoga', capacity: 4, startsAt: new Date().toISOString(),
    endsAt: new Date(Date.now() + 3600000).toISOString(), status: 'OPEN' }
  const ticket = { ticketId, orderId, position: 1, name: 'Alex Green', digest, door: null, usedAt: null }
  const submissions: { ticketId: string; door: string; scannedAt: string }[] = []
  await page.route('http://127.0.0.1:8080/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (request.method() === 'OPTIONS') return route.fulfill({ headers: {
      'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Methods': 'GET,POST',
      'Access-Control-Allow-Headers': 'authorization,content-type,idempotency-key',
    } })
    if (path === '/slots') return route.fulfill({ json: { timeZone: 'Asia/Colombo', slots: [slot] } })
    if (path === '/check-ins/manifest') return route.fulfill({ json: [ticket] })
    if (path === '/check-ins') {
      const body = request.postDataJSON()
      submissions.push(body)
      Object.assign(ticket, { door: body.door, usedAt: body.scannedAt })
      return route.fulfill({ json: { ...ticket, result: 'VALID' } })
    }
    return route.abort()
  })
  await page.goto((process.env.SPOTLOCK_SCANNER_URL || 'http://localhost:5173') + '/scan', { waitUntil: 'domcontentloaded' })
  await expect(page.getByText('Scanner saved for offline use')).toBeVisible()
  await page.getByLabel('Session', { exact: true }).selectOption(slotId)
  await page.getByText('Download', { exact: true }).click()
  await expect(page.getByText('Start camera')).toBeVisible()
  await page.waitForFunction(() => navigator.serviceWorker.controller !== null)
  await context.setOffline(true)
  await page.reload({ waitUntil: 'domcontentloaded' })
  await page.getByText('Start camera').click()
  await expect(page.getByText('Welcome in')).toBeVisible()
  await page.getByText('Stop camera').click()
  await page.reload({ waitUntil: 'domcontentloaded' })
  await page.getByText('Start camera').click()
  await expect(page.getByText('Already used')).toBeVisible()
  await page.getByText('Stop camera').click()
  expect(submissions).toHaveLength(0)
  await context.setOffline(false)
  await expect(page.getByText(/Online .*0 pending/)).toBeVisible()
  expect(submissions).toHaveLength(1)
  expect(submissions[0].ticketId).toBe(ticketId)
  expect(submissions[0]).not.toHaveProperty('payload')
})
