/// <reference types="vite/client" />
import { useEffect, useRef, useState } from 'react'
import decoderUrl from '../node_modules/html5-qrcode/html5-qrcode.min.js?url'

type Reader = {
  start: (camera: MediaTrackConstraints, config: { fps: number }, success: (qr: string) => void,
    miss: () => void) => Promise<void>
  stop: () => Promise<void>
  clear: () => void
}
type Decoder = {
  Html5Qrcode: new (element: string, config: { formatsToSupport: number[]; useBarCodeDetectorIfSupported: boolean }) => Reader
  Html5QrcodeSupportedFormats: { QR_CODE: number }
}

let loading: Promise<Decoder> | undefined
function loadDecoder() {
  loading ??= new Promise<Decoder>((resolve, reject) => {
    const script = document.createElement('script')
    script.src = decoderUrl
    script.onload = () => resolve(window as unknown as Decoder)
    script.onerror = () => { loading = undefined; reject(new Error('Scanner unavailable')) }
    document.head.append(script)
  })
  return loading
}

export function ScanCamera({ submit, disabled }: Readonly<{ submit: (payload: string) => void; disabled: boolean }>) {
  const [active, setActive] = useState(false)
  const [error, setError] = useState(false)
  const current = useRef({ submit, disabled })
  current.current = { submit, disabled }
  useEffect(() => {
    if (!active) return
    let reader: Reader | undefined
    let stopped = false
    let last = ''
    let seen = 0
    async function open() {
      const api = await loadDecoder()
      if (stopped) return
      const camera = new api.Html5Qrcode('scan-video', {
        formatsToSupport: [api.Html5QrcodeSupportedFormats.QR_CODE], useBarCodeDetectorIfSupported: true,
      })
      await camera.start({ facingMode: 'environment' }, { fps: 8 }, payload => {
        if (stopped || current.current.disabled) return
        const now = Date.now()
        const repeated = last === payload && now - seen < 2000
        last = payload
        seen = now
        if (!repeated) current.current.submit(payload)
      }, () => {})
      if (stopped) await camera.stop()
      else reader = camera
    }
    open().catch(() => { if (!stopped) { setError(true); setActive(false) } })
    const hide = () => { if (document.hidden) setActive(false) }
    document.addEventListener('visibilitychange', hide)
    return () => {
      stopped = true
      document.removeEventListener('visibilitychange', hide)
      if (reader) void reader.stop().then(() => reader?.clear()).catch(() => {})
    }
  }, [active])
  return <>
    <div className="viewfinder">
      <div id="scan-video" />
      {!active && <div className="lens-label">Camera off</div>}
      <span aria-hidden="true" />
    </div>
    <button type="button" className="scan-primary" disabled={!active && disabled}
      onClick={() => { setError(false); setActive(!active) }}>{active ? 'Stop camera' : 'Start camera'}</button>
    {error && <p role="alert">Camera unavailable. Use HTTPS, allow camera access, or search for a guest below.</p>}
  </>
}
