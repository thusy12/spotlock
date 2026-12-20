import { useMutation } from '@tanstack/react-query'
import type { Booking } from './bookings'

type Risk = {
  orderId: string
  auditId: string
  probability: number
  reasons: string[]
  trainingSource: 'SYNTHETIC' | 'TENANT'
}

type Props = { base: string; token: string; row: Booking }
type Decision = 'USEFUL' | 'DISMISSED'

async function requestRisk({ base, token, row }: Props) {
  const url = new URL('/predictions/no-show', base)
  url.search = new URLSearchParams({ slotId: row.slotId, orderId: row.id }).toString()
  const response = await fetch(url, { headers: { Authorization: 'Bearer ' + token },
    cache: 'no-store', signal: AbortSignal.timeout(15000) })
  if (response.status === 404) throw new Error('No estimate available for this booking yet.')
  if (!response.ok) throw new Error('Risk estimates are unavailable. Try again later.')
  const results: Risk[] = await response.json()
  const risk = results.find(item => item.orderId === row.id)
  if (!risk || !Number.isFinite(risk.probability) || risk.probability < 0 || risk.probability > 1) {
    throw new Error('No estimate available for this booking.')
  }
  return { ...risk, key: crypto.randomUUID() }
}

export function NoShowRisk(props: Readonly<Props>) {
  const prediction = useMutation({ mutationFn: () => requestRisk(props), retry: false, gcTime: 0 })
  const risk = prediction.data
  const review = useMutation({
    gcTime: 0, retry: false,
    mutationFn: async (decision: Decision) => {
      if (!risk) throw new Error('Missing prediction.')
      const url = new URL('/predictions/' + encodeURIComponent(risk.auditId) + '/decision', props.base)
      url.searchParams.set('decision', decision)
      const response = await fetch(url, { method: 'POST', signal: AbortSignal.timeout(10000),
        headers: { Authorization: 'Bearer ' + props.token, 'Idempotency-Key': risk.key } })
      if (!response.ok) throw new Error('Feedback could not be saved.')
      return decision
    },
  })
  if (!risk) return <div className="risk-request">
    <button type="button" disabled={prediction.isPending} onClick={() => prediction.mutate()}>
      {prediction.isPending ? 'Estimating...' : 'Show no-show risk'}
    </button>
    {prediction.error && <p role="alert">{prediction.error.message}</p>}
  </div>

  return <section className="risk-panel" aria-label="No-show estimate">
    <div>
      <strong className="risk-badge">No-show risk {Math.round(risk.probability * 100)}%</strong>
      <p>{risk.trainingSource === 'TENANT' ? 'Based on this business\u2019s check-in history.' : 'Demo estimate from synthetic bookings.'}</p>
      <small>For guidance only. The booking stays unchanged.</small>
    </div>
    <div>
      <ul>{risk.reasons.map(reason => <li key={reason}>{reason}</li>)}</ul>
      <small>Audit ID {risk.auditId}</small>
    </div>
    <div>
      {review.data ? <p role="status">{review.data === 'USEFUL' ? 'Marked useful' : 'Estimate dismissed'}</p>
        : <div className="console-tools">
          <button type="button" disabled={review.isPending} onClick={() => review.mutate('USEFUL')}>Useful</button>
          <button type="button" disabled={review.isPending} onClick={() => review.mutate('DISMISSED')}>Dismiss</button>
        </div>}
      {review.error && <p role="alert">Feedback could not be saved. Retry the same choice.</p>}
    </div>
  </section>
}
