import { useEffect, useState } from 'react'
import { useQuery } from '@tanstack/react-query'

type Entry = {
  visitorId: string
  position: number
  provisional: boolean
  estimatedWaitSeconds: number
  admissionToken: string | null
  expiresAt: string | null
}

export type Admission = { sale: string; token: string }

async function readEntry(url: URL, signal: AbortSignal, key?: string): Promise<Entry> {
  const response = await fetch(url, {
    method: key ? 'POST' : 'GET',
    headers: key ? { 'Idempotency-Key': key } : {},
    cache: 'no-store', signal,
  })
  if (!response.ok) throw new Error('Could not check the queue. Your place is saved. Retrying…')
  return response.json()
}

export function useAdmission(base: string, sale: string | null, active: boolean) {
  const storage = 'spotlock.queue:' + base + ':' + sale
  const [key, setKey] = useState('')
  const [expired, setExpired] = useState(false)
  const [storageError, setStorageError] = useState(false)
  useEffect(() => {
    setExpired(false)
    try {
      setKey(sale ? localStorage.getItem(storage) ?? '' : '')
    } catch {
      setStorageError(true)
    }
  }, [storage, sale])
  function join() {
    const next = crypto.randomUUID()
    try {
      localStorage.setItem(storage, next)
      setKey(next)
      setExpired(false)
    } catch {
      setStorageError(true)
    }
  }
  const queue = new URL('/public/sales/' + sale + '/queue', base)
  const entry = useQuery({
    queryKey: ['queue', base, sale, key],
    enabled: !!sale && !!key && active,
    queryFn: ({ signal, client, queryKey }) => {
      const prior = client.getQueryData<Entry>(queryKey)
      return prior ? readEntry(new URL(queue.href + '/' + prior.visitorId), signal) : readEntry(queue, signal, key)
    },
    refetchInterval: query => query.state.data?.expiresAt ? false : 3000,
    retry: false,
    gcTime: 0,
  })
  const expiresAt = entry.data?.expiresAt
  useEffect(() => {
    if (!expiresAt) return
    const timer = setTimeout(() => setExpired(true), Math.max(0, Date.parse(expiresAt) - Date.now()))
    return () => clearTimeout(timer)
  }, [expiresAt])
  const token = entry.data?.admissionToken
  const admission = sale && token && expiresAt && !expired && Date.parse(expiresAt) > Date.now()
    ? { sale, token } : undefined
  return { admission, join, expired, storageError, entry, joined: !!key }
}

export function WaitingRoom({ room }: Readonly<{ room: ReturnType<typeof useAdmission> }>) {
  const { entry, joined, expired, storageError, join } = room
  const place = entry.data
  const minutes = Math.ceil((place?.estimatedWaitSeconds ?? 0) / 60)
  return <section className="reserve-panel" aria-label="Waiting room">
    <h2>Waiting room</h2>
    {storageError && <p role="alert">Enable browser storage to save your place in line.</p>}
    {(!joined || expired) && <>
      <p className="my-3">{expired ? 'Your admission pass expired. Join again for a new place.'
        : 'Join to get a place in line. Your place is saved if you refresh this page.'}</p>
      <button type="button" className="action" onClick={join}>Join queue</button>
    </>}
    {joined && !expired && <div role="status">
      {entry.isPending && <p>Checking your place…</p>}
      {entry.error && <p>{entry.error.message}</p>}
      {place && place.position > 0 && <>
        <p className="text-3xl font-bold my-3">Position {place.position.toLocaleString()}</p>
        <p>Estimated wait · {minutes ? minutes + ' min' : 'Less than a minute'}</p>
        <small>{place.provisional ? 'Positions may change until the sale opens.'
          : 'When your turn comes, you have five minutes to reserve.'}</small>
      </>}
    </div>}
  </section>
}
