import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { csv, summarize, type Sale, type Refill } from './reports'
import type { SlotReport } from './booking'

type Props = { report: SlotReport; base: string; token: string; account: string }
type Plan = { name: string; webhooks: boolean; activeKeys: number; keyLimit: number }
type Hook = { id: string; endpoint: string }
type Delivery = { id: string; type: string; status: string; attempts: number; active: boolean }
type Usage = { month: string; tickets?: number; bookings?: number; predictions?: number; drafts?: number }

async function api<T>(props: Props, path: string, method = 'GET', body?: object, request?: string): Promise<T> {
  const response = await fetch(new URL(path, props.base), { method, cache: 'no-store',
    signal: AbortSignal.timeout(10000), headers: {
      Authorization: 'Bearer ' + props.token, ...(request && { 'Idempotency-Key': request }),
      ...(body && { 'Content-Type': 'application/json' }),
    }, body: body && JSON.stringify(body) })
  if (!response.ok) throw new Error(response.status === 400 ? 'Use an approved HTTPS endpoint.' : 'Request failed. Refresh and try again.')
  return [202, 204].includes(response.status) ? undefined as T : response.json()
}

function save(report: SlotReport, rows: ReturnType<typeof summarize>) {
  const file = URL.createObjectURL(new Blob([csv(report, rows)], { type: 'text/csv;charset=utf-8' }))
  const link = document.createElement('a')
  link.href = file
  link.download = 'spotlock-' + report.from + '.csv'
  link.click()
  setTimeout(() => URL.revokeObjectURL(file), 1000)
}

function Webhooks(props: Readonly<Props>) {
  const [url, setUrl] = useState('')
  const [request, setRequest] = useState(() => crypto.randomUUID())
  const [secret, setSecret] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const hooks = useQuery({ queryKey: ['hooks', props.account, props.report.slug], retry: false, gcTime: 0,
    queryFn: () => Promise.all([api<Hook[]>(props, '/webhook-subscriptions'), api<Delivery[]>(props, '/webhook-deliveries')]) })
  async function change(action: () => Promise<unknown>) {
    setBusy(true)
    setError('')
    try { await action(); await hooks.refetch() }
    catch (e) { setError((e as Error).message) }
    finally { setBusy(false) }
  }
  async function create() {
    const result = await api<{ signingKey?: string }>(props, '/webhook-subscriptions', 'POST', { endpoint: url }, request)
    setSecret(result.signingKey ?? '')
    if (!result.signingKey) setError('Already created. Replace the subscription if the key was lost.')
    setRequest(crypto.randomUUID())
    setUrl('')
  }
  return <section>
    <h3>Outbound webhooks</h3>
    <div className="console-tools">
      <input type="url" aria-label="Approved HTTPS endpoint" placeholder="Approved HTTPS endpoint" value={url}
        disabled={busy} onChange={e => { setUrl(e.target.value); setRequest(crypto.randomUUID()) }} />
      <button disabled={busy || !url || !!secret} onClick={() => change(create)}>Subscribe</button>
      <button disabled={busy} onClick={() => hooks.refetch()}>Refresh deliveries</button>
    </div>
    {secret && <p>Save this signing key now. <code>{secret}</code> <button onClick={() => setSecret('')}>Hide key</button></p>}
    {(error || hooks.error) && <p role="alert">{error || hooks.error?.message}</p>}
    {hooks.data?.[0].map(h => <p key={h.id}>{h.endpoint} <button disabled={busy}
      onClick={() => { if (confirm('Stop deliveries to ' + h.endpoint + '?')) void change(() =>
        api(props, '/webhook-subscriptions/' + h.id, 'DELETE')) }}>Remove</button></p>)}
    {hooks.data?.[1].map(d => <p key={d.id}>{d.type} &middot; {d.status} &middot; {d.attempts} attempts
      {d.active && d.status === 'FAILED' && <button disabled={busy} onClick={() => change(() =>
        api(props, '/webhook-deliveries/' + d.id + '/replay', 'POST', undefined, crypto.randomUUID()))}>Replay</button>}</p>)}
  </section>
}

function Reports(props: Readonly<Props & { owner: boolean }>) {
  const { report, account, owner } = props
  const params = new URLSearchParams({ from: report.from, to: report.to, zone: report.timeZone })
  const key = [account, report.slug, owner]
  const metrics = useQuery({ queryKey: ['reports', ...key, params.toString()], gcTime: 0, retry: false,
    queryFn: () => Promise.all([api<Sale[]>(props, '/reports/sales?' + params), api<Refill[]>(props, '/reports/refills?' + params)]) })
  const usage = useQuery({ queryKey: ['usage', ...key], gcTime: 0, retry: false,
    queryFn: () => Promise.all([api<Usage[]>(props, '/usage/orders'), api<Usage[]>(props, '/usage/ai')]) })
  const plan = useQuery({ queryKey: ['plan', ...key], enabled: owner, gcTime: 0, retry: false,
    queryFn: () => api<Plan>(props, '/tenant/plan') })
  const rows = metrics.data && summarize(report, ...metrics.data)
  const months = new Map<string, Usage>()
  for (const item of usage.data?.flat() ?? []) months.set(item.month, { ...months.get(item.month), ...item })
  return <>
    {metrics.isPending && <p role="status">Loading reports...</p>}
    {metrics.error && <p role="alert">Unable to load the weekly report.</p>}
    {rows && !metrics.error && <>
      <div className="console-tools"><strong>Week starting {report.from}</strong>
        <button onClick={() => save(report, rows)}>Download CSV</button></div>
      <table><thead><tr>{['Offering', 'Occupancy', 'Net revenue', 'No-show rate', 'Refill rate'].map(h =>
        <th key={h}>{h}</th>)}</tr></thead>
        <tbody>{rows.map(row => <tr key={row.id}><td>{row.name}</td><td>{row.occupancy}</td>
          <td>{row.net}</td><td>{row.noShow}</td><td>{row.refill}</td></tr>)}</tbody></table>
      <p>No-shows count unused tickets after a session ends. Refill measures the share of offered spots converted to bookings.</p>
    </>}
    <h3>Monthly usage (UTC)</h3>
    {usage.error && <p role="alert">Monthly usage is unavailable.</p>}
    {usage.data && !months.size && <p>No usage recorded yet.</p>}
    {Array.from(months.keys()).sort((a, b) => b.localeCompare(a)).map(month => {
      const u = months.get(month)!
      return <p key={month}>{month} &middot; {u.bookings ?? 0} bookings &middot; {u.tickets ?? 0} tickets &middot; {u.predictions ?? 0} predictions &middot; {u.drafts ?? 0} drafts</p>
    })}
    {owner && plan.error && <p role="alert">Plan details are unavailable.</p>}
    {owner && plan.data && <p>{plan.data.name} plan &middot; {plan.data.activeKeys} of {plan.data.keyLimit} active API keys</p>}
    {owner && plan.data?.webhooks && <Webhooks {...props} />}
  </>
}

export function BusinessReports(props: Readonly<Props>) {
  const [open, setOpen] = useState(false)
  let roles: string[] = []
  try {
    const claims = JSON.parse(atob(props.token.split('.')[1].replaceAll('-', '+').replaceAll('_', '/')))
    if (Array.isArray(claims.realm_access?.roles)) roles = claims.realm_access.roles
  } catch { return null }
  const owner = roles.includes('OWNER')
  if (!owner && !roles.includes('MANAGER')) return null
  return <details className="suggestions business-reports" onToggle={event => setOpen(event.currentTarget.open)}>
    <summary>Reports and usage</summary>
    {open && <Reports {...props} owner={owner} />}
  </details>
}
