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
