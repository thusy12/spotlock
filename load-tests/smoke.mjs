// Lightweight local check for machines without k6. Only the short profiles are supported.
import { setTimeout as sleep } from 'node:timers/promises'
import { workload } from './workload.mjs'

const test = workload({ ...process.env, FULL: '0' })
const results = {}
const times = []
async function send() {
    const start = performance.now()
    const response = await fetch(test.url, {
        method: test.method, body: test.body, signal: AbortSignal.timeout(30000),
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': crypto.randomUUID() },
    })
    await response.arrayBuffer()
    times.push(performance.now() - start)
    results[response.status] = (results[response.status] || 0) + 1
}

const started = performance.now()
const requests = []
for (let i = 0; i < test.count; i++) {
    const delay = started + i * test.seconds * 1000 / test.count - performance.now()
    if (delay > 0) await sleep(delay)
    requests.push(send().catch(error => {
        console.error(error.message)
        process.exitCode = 1
    }))
}
await Promise.all(requests)
times.sort((a, b) => a - b)
console.log(test.name, results, {
    elapsedMs: Math.round(performance.now() - started),
    p95Ms: Math.round(times[Math.ceil(times.length * 0.95) - 1]),
})
if (results[test.success] !== test.expected || Object.keys(results).some(code => !test.statuses.includes(Number(code)))) {
    process.exitCode = 1
}
