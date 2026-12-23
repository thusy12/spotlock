import http from 'k6/http'
import { check } from 'k6'
import { Counter } from 'k6/metrics'
import { workload } from './workload.mjs'

const test = workload(__ENV)
const accepted = new Counter('accepted')
const responseCallback = http.expectedStatuses(...test.statuses)
const scenario = test.seconds === 0
    ? { executor: 'per-vu-iterations', vus: test.count, iterations: 1 }
    : {
        executor: 'constant-arrival-rate',
        rate: test.count, timeUnit: test.seconds + 's', duration: test.seconds + 's',
        preAllocatedVUs: 150, maxVUs: 1000,
    }

// Constant arrival can add one request when the rate does not divide evenly.
const count = n => [(test.seconds ? 'count>=' : 'count==') + n]

export const options = {
    scenarios: { [test.name]: scenario },
    discardResponseBodies: true,
    thresholds: {
        accepted: count(test.expected),
        checks: ['rate==1'],
        http_req_failed: ['rate==0'],
        iterations: count(test.count),
        ...(test.seconds ? { dropped_iterations: ['count==0'] } : {}),
        ...(test.full ? { http_req_duration: ['p(95)<' + test.p95] } : {}),
    },
}

export default function () {
    const response = http.request(test.method, test.url, test.body, {
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': crypto.randomUUID() },
        responseCallback,
    })
    accepted.add(response.status === test.success ? 1 : 0)
    check(response, { 'expected status': r => test.statuses.includes(r.status) })
}
