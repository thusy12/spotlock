const uuid = /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i
const profiles = {
    race: { target: 'SLOT_ID', short: [100, 0], full: [1000, 0], statuses: [201, 409], p95: 300 },
    steady: { target: 'SLOT_ID', short: [1000, 5], full: [120000, 600], statuses: [201], p95: 300 },
    spike: { target: 'SALE_ID', short: [300, 3], full: [50000, 120], statuses: [201], p95: 200 },
    availability: { target: 'OFFERING_ID', short: [1000, 5], full: [12000, 60], statuses: [200], p95: 50 },
}

export function workload(env) {
    const full = env.FULL === '1'
    const name = env.SCENARIO
    if (!Object.hasOwn(profiles, name)) throw Error('Set SCENARIO to ' + Object.keys(profiles).join(', '))
    const { target, short, full: long, statuses, p95 } = profiles[name]
    const id = env[target]
    if (!uuid.test(id)) throw Error('Provide a ' + target + ' UUID')
    const [count, seconds] = full ? long : short
    const root = 'http://127.0.0.1:8080/public/'
    const day = offset => new Date(Date.now() + offset * 86400000).toISOString()
    return {
        name, full, count, seconds, statuses,
        p95,
        method: name === 'availability' ? 'GET' : 'POST',
        success: name === 'availability' ? 200 : 201,
        expected: name === 'race' ? 50 : count,
        url: root + {
            race: 'load-demo/holds',
            steady: 'load-demo/holds',
            spike: 'sales/' + id + '/queue',
            availability: 'load-demo/offerings/' + id + '/availability?from=' + day(0) + '&to=' + day(7),
        }[name],
        body: target === 'SLOT_ID' ? JSON.stringify({ slotId: id, quantity: 1 }) : null,
    }
}
