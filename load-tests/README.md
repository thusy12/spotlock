# Local flash sale tests

The scripts send requests only to the gateway at `127.0.0.1:8080`. They measure
single-place holds, queue joins and availability reads. They do not complete checkout or payment.

| Scenario | Short run | k6 with FULL=1 | Required outcome |
|---|---|---|---|
| race | 100 simultaneous attempts | 1,000 simultaneous attempts | Exactly 50 created, all others HTTP 409 |
| steady | 200/s for 5 seconds | 200/s for 10 minutes | All holds created |
| spike | 100/s for 3 seconds | 50,000 joins in 2 minutes | All joins created |
| availability | 200/s for 5 seconds | 200/s for 1 minute | All reads return HTTP 200 |

Full runs also require p95 below 300 ms for holds, 200 ms for joins and 50 ms for
availability reads.
Any dropped arrival or unexpected status fails the k6 run.

## Prepare disposable data

1. Use a local booking database and Redis instance reserved for testing. Start
   booking and waiting-room services with the same admission secret. On the
   loopback-only gateway set `SPOTLOCK_RATE_PER_SECOND=2000` and
   `SPOTLOCK_RATE_BURST=2000` before startup so one load generator can simulate
   many visitors. Keep the usual defaults for rate-limit testing and deployment.
2. Once booking migrations finish, run
   `psql -v ON_ERROR_STOP=1 -d <test_database> -f load-tests/fixture.sql`
   as the database owner. Copy the race and steady slot IDs from the output.
3. Use a manager token for the printed tenant to create a sale on the spike
   offering. In PowerShell, with the test token in `$env:MANAGER_TOKEN`, run
   the following from the repository root.

```powershell
$headers = @{ Authorization = "Bearer $env:MANAGER_TOKEN"; 'Idempotency-Key' = [guid]::NewGuid().ToString() }
$body = @{
    offeringId = '<spike offering UUID>'
    opensAt = [DateTime]::UtcNow.AddSeconds(15).ToString('o')
    admissionRatePerMinute = 200
    maxPerPerson = 1
} | ConvertTo-Json
$sale = Invoke-RestMethod http://127.0.0.1:8080/sales -Method Post -Headers $headers -ContentType application/json -Body $body
$env:SALE_ID = $sale.id
$env:SCENARIO = 'race'
$env:SLOT_ID = '<race slot UUID>'
k6 run load-tests/run.js
$env:SCENARIO = 'steady'
$env:SLOT_ID = '<steady slot UUID>'
k6 run load-tests/run.js
$env:SCENARIO = 'availability'
$env:OFFERING_ID = '<steady offering UUID>'
k6 run load-tests/run.js
$env:SCENARIO = 'spike'
k6 run load-tests/run.js
Invoke-RestMethod "http://127.0.0.1:8080/sales/$env:SALE_ID/stats" -Headers $headers
```

Use k6 with Web Crypto support. Set `$env:FULL = '1'` before running for the
long profiles. Without k6, substitute `node load-tests/smoke.mjs` (Node 22+)
for each k6 command. The Node runner uses the short profiles, reports elapsed
time and p95, and checks response counts. It cannot certify k6 thresholds.

Compare waiting plus admitted with successful joins for this sale. Sold stays
zero without checkout. Check the race slot immediately, before holds expire,
using `SELECT capacity, held FROM slot WHERE capacity = 50;` in the test database.
Remove the sale with `Invoke-RestMethod "http://127.0.0.1:8080/sales/$env:SALE_ID" -Method Delete -Headers $headers`.
Use fresh disposable data for each suite. The fixture rejects a duplicate tenant.

## Check for overselling

After every run, execute `psql -v ON_ERROR_STOP=1 -d <test_database> -f load-tests/reconcile.sql`
as the database owner. It compares slot counters with the holds behind them and exits with an
error for an oversold slot, a counter mismatch or a seat with two live holds. It checks the
`load-demo` business. Pass `-v tenant=<slug>` for another one.

## Local smoke results, 23 December 2026

Node runner, short profiles, on an i5-8250U laptop with 12 GB of memory shared with the
development stack and a browser. Inventory reconciled after every group of runs.

An earlier steady run returned 94 HTTP 500 responses out of 1,000. The booking service was
saturated and refused gateway connections. Database samples showed guests waiting for one slot
row, which each reservation kept locked across three round trips. `HoldStore` now updates the
slot and records the hold and its event in one statement.

Old and new builds, alternating on the same database, 1,000 holds at 200/s sent directly to
the booking service:

| Build | Elapsed | p95 |
|---|---|---|
| Before | 10.2, 16.8, 10.2 s | 5,103, 11,744, 4,593 ms |
| After | 8.2, 7.3, 8.7 s | 3,217, 2,288, 3,847 ms |

With the old build stopped, two more runs of the new build had p95 values of 2,640 and 821 ms.
Three availability runs had p95 values of 136, 155 and 325 ms. **The 300 ms and 50 ms targets
are not met on this machine.** Results vary too much here to certify them. Run the full k6
profiles on the demo VM before tagging `v0.6.0` or adding an availability cache.

## Local smoke results, 21 December 2026

Node 24 against local Java services, PostgreSQL 17 and Redis, with the gateway
settings above. The first run included service warm-up. The steady repeat used
another empty slot on the same offering.

| Scenario | Responses | Elapsed | p95 |
|---|---|---:|---:|
| Race | 50 created, 50 conflicts | 2.927 s | 2,816 ms |
| Steady | 1,000 created | 8.289 s | 5,230 ms |
| Steady repeat | 1,000 created | 5.007 s | 87 ms |
| Spike | 300 created | 3.014 s | 75 ms |

PostgreSQL showed 50 held out of 50 on the race slot. Sale stats showed
100 waiting, 200 admitted, zero sold and zero blocked. The first two hold
runs exceeded the full profile latency target. Full k6 benchmarks remain pending.
