import { useCallback, useEffect, useRef, useState } from 'react'
import { H264Player, type VideoConfig } from './decoder'
import type { DiscoveredDevice, PhoneState } from './global'

type Status = 'idle' | 'connecting' | 'connected'

export default function App() {
  const [devices, setDevices] = useState<DiscoveredDevice[]>([])
  const [status, setStatus] = useState<Status>('idle')
  const [message, setMessage] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [pairedNotice, setPairedNotice] = useState<string | null>(null)
  const [update, setUpdate] = useState<string | null>(null)
  const [state, setState] = useState<PhoneState | null>(null)
  const [phoneName, setPhoneName] = useState('')
  const [address, setAddress] = useState('')
  const [frameSize, setFrameSize] = useState({ width: 0, height: 0 })

  const canvasRef = useRef<HTMLCanvasElement | null>(null)
  const playerRef = useRef<H264Player | null>(null)
  const pressedRef = useRef(false)
  const lastMoveRef = useRef(0)

  useEffect(() => {
    const api = window.xpair
    if (!api) return

    api.onDevices((list) => setDevices(list))
    api.onStatus((s) => {
      setStatus((s.state as Status) ?? 'idle')
      setMessage(s.message ?? '')
      if (s.peer?.name) setPhoneName(s.peer.name)
    })
    api.onPeer((p) => setPhoneName(p.name))
    api.onPaired((name) => {
      setPairedNotice(`Paired with ${name}. This computer is remembered.`)
      window.setTimeout(() => setPairedNotice(null), 6000)
    })
    api.onConfig((cfg) => playerRef.current?.configure(cfg as VideoConfig))
    api.onFrame((data, key) => playerRef.current?.push(data, key))
    api.onState((s) => setState(s))
    api.onError((m) => setError(m))
    api.onClosed(() => {
      setStatus('idle')
      setMessage('')
      setState(null)
    })
    api.onUpdateAvailable((v) => setUpdate(v))
    api.startDiscovery()
  }, [])

  useEffect(() => {
    if (!canvasRef.current) return
    const player = new H264Player(canvasRef.current)
    player.onError = (m) => setError(m)
    player.onNeedKeyframe = () => window.xpair.keyframe()
    player.onFrameSize = (width, height) => setFrameSize({ width, height })
    playerRef.current = player
    return () => {
      player.close()
      playerRef.current = null
    }
  }, [])

  const connect = useCallback((host: string, port?: number) => {
    setError(null)
    setStatus('connecting')
    window.xpair.connect(host, port)
  }, [])

  const norm = (e: React.MouseEvent) => {
    const rect = (e.currentTarget as HTMLElement).getBoundingClientRect()
    return {
      x: Math.min(1, Math.max(0, (e.clientX - rect.left) / rect.width)),
      y: Math.min(1, Math.max(0, (e.clientY - rect.top) / rect.height))
    }
  }

  const send = (payload: Record<string, unknown>) => window.xpair.input(payload)

  const onDown = (e: React.MouseEvent) => {
    if (e.button !== 0) return
    pressedRef.current = true
    const { x, y } = norm(e)
    send({ kind: 'touch', action: 'down', x, y })
  }

  const onMove = (e: React.MouseEvent) => {
    if (!pressedRef.current) return
    const now = performance.now()
    if (now - lastMoveRef.current < 16) return
    lastMoveRef.current = now
    const { x, y } = norm(e)
    send({ kind: 'touch', action: 'move', x, y })
  }

  const onUp = (e: React.MouseEvent) => {
    if (!pressedRef.current) return
    pressedRef.current = false
    const { x, y } = norm(e)
    send({ kind: 'touch', action: 'up', x, y })
  }

  const onWheel = (e: React.WheelEvent) => {
    const rect = (e.currentTarget as HTMLElement).getBoundingClientRect()
    const x = (e.clientX - rect.left) / rect.width
    const y = (e.clientY - rect.top) / rect.height
    const dy = Math.max(-0.5, Math.min(0.5, e.deltaY / 600))
    send({ kind: 'scroll', x, y, dy })
  }

  const key = (k: string) => send({ kind: 'key', key: k })

  const connected = status === 'connected'
  const viewOnly = state?.viewOnly ?? true
  const aspect = frameSize.width && frameSize.height ? frameSize.width / frameSize.height : 9 / 19.5

  return (
    <div className="app">
      <aside className="sidebar">
        <div className="brand">
          <div className="logo">X</div>
          <div>
            <div className="brand-name">XPAIR</div>
            <div className="brand-sub">Phone on your desktop</div>
          </div>
        </div>

        <div className="section-title">Phones on this network</div>
        {devices.length === 0 && (
          <p className="hint">
            No phone found yet. Open XPAIR on your phone, tap Start sharing, and keep both devices on the
            same Wi-Fi.
          </p>
        )}
        <div className="device-list">
          {devices.map((d) => (
            <button
              key={d.id}
              className="device"
              disabled={status !== 'idle'}
              onClick={() => connect(d.address, d.port)}
            >
              <span className="device-name">{d.name}</span>
              <span className="device-addr">
                {d.address}:{d.port}
              </span>
            </button>
          ))}
        </div>

        <div className="section-title">Or type the address</div>
        <div className="addr-row">
          <input
            value={address}
            onChange={(e) => setAddress(e.target.value)}
            placeholder="192.168.1.20"
            spellCheck={false}
          />
          <button
            className="btn primary"
            disabled={!address.trim() || status !== 'idle'}
            onClick={() => connect(address.trim())}
          >
            Connect
          </button>
        </div>

        <div className="status">
          <span className={`dot ${connected ? 'ok' : status === 'connecting' ? 'busy' : ''}`} />
          {status === 'connected' ? `Connected to ${phoneName || 'phone'}` : message || 'Not connected'}
        </div>

        {pairedNotice && <div className="notice">{pairedNotice}</div>}
        {update && <div className="notice">Update {update} is downloading.</div>}
      </aside>

      <main className="stage">
        {error && (
          <div className="error-bar">
            {error}
            <button className="btn ghost small" onClick={() => setError(null)}>
              Dismiss
            </button>
          </div>
        )}

        {!connected && (
          <div className="empty">
            <h1>Your phone, on this screen</h1>
            <ol>
              <li>Install XPAIR on the phone and open it.</li>
              <li>Tap Start sharing, then allow the screen capture prompt.</li>
              <li>Pick the phone here. It pairs itself the first time.</li>
            </ol>
            <p className="hint">No cable, no ADB, no account.</p>
          </div>
        )}

        <div className={`screen-wrap ${connected ? '' : 'hidden'}`}>
          {connected && viewOnly && <div className="badge">View only</div>}
          <canvas
            ref={canvasRef}
            className="screen"
            style={{ aspectRatio: String(aspect) }}
            onMouseDown={onDown}
            onMouseMove={onMove}
            onMouseUp={onUp}
            onMouseLeave={onUp}
            onWheel={onWheel}
            onContextMenu={(e) => e.preventDefault()}
          />
          <div className="toolbar">
            <button className="btn" onClick={() => key('back')} disabled={viewOnly}>
              Back
            </button>
            <button className="btn" onClick={() => key('home')} disabled={viewOnly}>
              Home
            </button>
            <button className="btn" onClick={() => key('recents')} disabled={viewOnly}>
              Recents
            </button>
            <button className="btn" onClick={() => key('lock')} disabled={viewOnly}>
              Lock
            </button>
            <button
              className="btn"
              onClick={() => {
                const el = document.querySelector('.stage')
                if (!document.fullscreenElement) void el?.requestFullscreen()
                else void document.exitFullscreen()
              }}
            >
              Full screen
            </button>
            <button className="btn danger" onClick={() => window.xpair.disconnect()}>
              Disconnect
            </button>
          </div>
        </div>
      </main>
    </div>
  )
}
