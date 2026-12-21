# Spotlock availability calendar

Use Node 24 and npm. Start the booking service and gateway from the repository README.
From the repository root run the following commands.

```powershell
npm.cmd --prefix web install
npm.cmd --prefix web run generate
npm.cmd --prefix web test
npm.cmd --prefix web run build
npm.cmd --prefix web run dev
```

Open http://localhost:5173/demo-studio or replace the slug with an existing business.
The second path segment selects a published offering by ID. The calendar shows the next
30 days in venue time and refreshes remaining capacity every 30 seconds. Select a time, adjust the number of spots, and choose Reserve to create a temporary hold.
The timer uses the gateway's expiresAt value. A hold lasts at most eight minutes and ends
no later than the session start. Refreshing the activity in the same tab restores the timer.
Retrying the same request after a network error reuses its key. A hold is not a paid booking.

The optional local demo fixture inserts three classes and 14 days of sessions into a migrated
booking database. Running it again leaves an existing demo-studio business untouched.

```powershell
Get-Content -Raw infra/demo-studio.sql | docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec -T postgres psql -v ON_ERROR_STOP=1 -U spotlock -d spotlock_booking
```

Set VITE_GATEWAY_URL and VITE_TENANT_SLUG in web/.env to change the defaults
(http://127.0.0.1:8080 and demo-studio). These variables are public. Keep credentials out of them.
Use localhost for the browser origin to match the gateway CORS configuration.
Generate the checked-in public models again after changes to the booking OpenAPI document.

## Try live seating

Start Kafka and Redis alongside PostgreSQL, booking and the gateway. With the
booking migrations applied, run this once from the repository root.

```powershell
Get-Content -Raw infra/demo-seats.sql | docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec -T postgres psql -v ON_ERROR_STOP=1 -U spotlock -d spotlock_booking
```

Open http://localhost:5173/demo-hall in two separate browser profiles. Choose
the same show in both, switch the second to List, and reserve a seat in the
first. The second profile should announce the change and disable that seat
in both views. The demo adds a single show two days from setup. Running the
script again leaves an existing demo-hall untouched.

## Guest checkout

Start the order service alongside booking and the gateway using the root README.
For a free browser test, run the following from the repository root after loading
demo-studio. It adds Studio Tour once, with two weeks of sessions.

```powershell
Get-Content -Raw infra/demo-checkout.sql | docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec -T postgres psql -v ON_ERROR_STOP=1 -U spotlock -d spotlock_booking
```

Open http://localhost:5173/demo-studio, select Studio Tour, hold a time and
confirm with a test guest name and email. The tab stores the order access
token in session storage. Refresh to check that the QR ticket returns.
Opening the URL in a separate browser profile should show no ticket.

For paid sessions set VITE_STRIPE_PUBLISHABLE_KEY in web/.env to the
pk_test_ key from the same sandbox as the order service. Restart Vite or
rebuild the preview. Keep secret keys on the server. Forward events with
`stripe listen --forward-to localhost:8083/webhooks/stripe` and configure the
listener signing secret on the order service before starting it. Use a
[Stripe test card](https://docs.stripe.com/testing) on a paid class.
Verify that tickets appear only after server confirmation and issuance.

## Scan tickets at the door

Run `npm.cmd ci` in `web` after pulling the new QR dependency. Use the production build for
offline reloads. For a desktop check, run the following in the web directory.

```powershell
npm.cmd run build
node node_modules/vite/bin/vite.js preview --host localhost --port 5173 --strictPort
```

Stop the development server on port 5173 first. Open [the scanner](http://localhost:5173/scan)
or follow **Scan tickets** in the staff console. Sign in as staff, manager or owner. Choose a week
and a session, tap **Download**, enter the door name and allow camera access. You can also search
by guest name or booking reference and check in a single ticket manually.

On a phone, use an HTTPS origin with a reachable HTTPS gateway and Keycloak. Set the build
variables `VITE_GATEWAY_URL` and `VITE_OIDC_AUTHORITY`, allow the web origin in the gateway and
Keycloak, and register the exact `/scan` login callback. Use the staff build. The guest-only demo
does not expose staff APIs. Install from the browser menu or add to the home screen. Sign in and
download a session **inside the installed app** while online.

1. Wait for **Scanner saved for offline use** and check the last sync time and ticket count.
2. Disconnect and scan a valid ticket. Look for **Welcome in** and one pending admission.
3. Reload the same tab offline and scan again. **Already used** shows the original time and door.
4. Reconnect and check that the pending count returns to zero. Use **Sync now** to retry.
   If needed, sign back in with the same account. Review conflicts before switching sessions.
5. Remove the downloaded list before handing over a shared device. The list contains guest names.
   Never clear site storage while admissions are pending.

To repeat the automated offline test, keep the preview running with the default local API and
Keycloak URLs. In a second PowerShell window in `web`, run the following. This uses Edge with a
simulated camera and API responses. It exercises the bundled ZXing fallback with a QR image.

```powershell
$env:SPOTLOCK_BROWSER = 'msedge'
node node_modules/@playwright/test/cli.js test tests/scanner.spec.ts --output=target/scan-playwright
```

The browser caches the app and QR decoder. The staff list and queue are stored separately for each
account and business on the device. Keep the signed-in tab open when working offline. New tickets
and cancellations made elsewhere are invisible until sync. Unknown QR codes are rejected offline.
The server resolves conflicts by first committed check-in, even if another device has an earlier clock.

## Test the waitlist locally

Select **Full / Join waitlist** on a full session, enter an email and group size, and join.
Release capacity by cancelling a test booking or letting a hold expire. Booking publishes
an invitation through its transactional outbox. With [notifications configured](../README.md#test-booking-emails),
open [Mailpit](http://localhost:8025), find the invitation for that guest and click **Review offer**.

If the notification service is offline, use PowerShell with local test data only from the repository root to find the latest invitation.
The output contains a private link. Keep it out of screenshots and shared logs.

```powershell
@'
SELECT 'http://localhost:5173/' || (p->>'tenantSlug') || '/' || (p->>'offeringId')
    || '#offer=' || (p->>'offerId') || '&token=' || (p->>'token')
FROM (SELECT body->'payload' AS p FROM booking_outbox
      WHERE body->>'type' = 'waitlist.offer-created' AND body->'payload'->>'email' = 'guest@example.com'
      ORDER BY id DESC LIMIT 1) AS invitation;
'@ | docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec -T postgres psql -At -U spotlock -d spotlock_booking
```

Replace `guest@example.com` with the test email in lowercase. Open the link to review the
session and time left. Only **Accept and continue to checkout** creates a hold. Reloading
after acceptance restores that hold in the same tab. To test expiry, join twice with different
addresses and enough demand to fill the released spots. Leave the first offer unanswered
and check for the second address after expiry.

## Cancel a guest booking

Use a new local Studio Tour booking for this test. Open its ticket link from Mailpit
in a fresh browser profile, or stay on the receipt after checkout. Choose **Review
cancellation** to see the policy and amount. **Keep booking** returns to the ticket.
**Confirm cancellation** cancels the whole order. Refresh to verify the QR has gone
and check that availability returns after the booking service processes the event.

Signed links expire after 24 hours. For a paid sandbox order, a pending refund can
take time. Check the ticket page again for the processed amount. A refund that changes
while the confirmation is open requires another review.

## Manage bookings and embed the booking button

Sign into the console and select Bookings. Choose a week, filter by status or
search by guest, activity or order ID. Confirmations can be resent after
delivery and before the session ends. Check Mailpit for the new message.
Owners and managers can choose **Cancel booking** on a confirmed order. Review the
policy amount or select **Full refund**, then confirm to invalidate all tickets.
**Keep booking** closes the review without changing the order. A positive refund
is queued for Stripe. Orders predating schedule snapshots
do not appear in the weekly report.

Open http://localhost:5173/widget-demo.html or embed the following on another
page. Replace the script origin with the hosted app URL when deploying.
The optional offering attribute accepts an offering UUID.

```html
<script defer src="http://localhost:5173/spotlock-widget.js"></script>
<spotlock-booking business="demo-studio" label="Book a spot"></spotlock-booking>
```

With the preview and services running and Studio Tour seeded, run
`npx playwright install chromium` and `npm run test:e2e` from web.
The test creates one real free demo booking and verifies the QR after refresh.
On Windows set `$env:SPOTLOCK_BROWSER='msedge'` to use installed Edge.
