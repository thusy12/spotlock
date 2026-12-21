export function workload(env) {
    const full = env.FULL === '1'
    const name = env.SCENARIO
    const spike = name === 'spike'
    if (!['race', 'steady', 'spike'].includes(name)) throw Error('Set SCENARIO to race, steady or spike')
    const id = spike ? env.SALE_ID : env.SLOT_ID
    if (!/^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i.test(id)) {
        throw Error(spike ? 'Provide a SALE_ID UUID' : 'Provide a SLOT_ID UUID')
    }
    const profiles = {
        race: { count: full ? 1000 : 100, seconds: 0 },
        steady: { count: full ? 120000 : 1000, seconds: full ? 600 : 5 },
        spike: { count: full ? 50000 : 300, seconds: full ? 120 : 3 },
    }
    const profile = profiles[name]
    return {
        ...profile, name, full,
        expected: name === 'race' ? 50 : profile.count,
        statuses: name === 'race' ? [201, 409] : [201],
        url: 'http://127.0.0.1:8080/public/' + (spike ? 'sales/' + id + '/queue' : 'load-demo/holds'),
        body: spike ? null : JSON.stringify({ slotId: id, quantity: 1 }),
    }
}
