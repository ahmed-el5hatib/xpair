import { contextBridge, ipcRenderer } from 'electron'

contextBridge.exposeInMainWorld('xpair', {
  startDiscovery: () => ipcRenderer.send('discovery:start'),
  connect: (host: string, port?: number) => ipcRenderer.send('connect', { host, port }),
  disconnect: () => ipcRenderer.send('disconnect'),
  input: (payload: Record<string, unknown>) => ipcRenderer.send('input', payload),
  keyframe: () => ipcRenderer.send('keyframe'),
  appInfo: () => ipcRenderer.invoke('app:info'),
  onDevices: (cb: (devices: unknown) => void) => ipcRenderer.on('devices', (_e, d) => cb(d)),
  onStatus: (cb: (s: unknown) => void) => ipcRenderer.on('status', (_e, s) => cb(s)),
  onPeer: (cb: (p: unknown) => void) => ipcRenderer.on('peer', (_e, p) => cb(p)),
  onPaired: (cb: (name: string) => void) => ipcRenderer.on('paired', (_e, n) => cb(n)),
  onConfig: (cb: (c: unknown) => void) => ipcRenderer.on('config', (_e, c) => cb(c)),
  onFrame: (cb: (data: Uint8Array, key: boolean) => void) =>
    ipcRenderer.on('frame', (_e, data, key) => cb(data, key)),
  onState: (cb: (s: unknown) => void) => ipcRenderer.on('state', (_e, s) => cb(s)),
  onError: (cb: (m: string) => void) => ipcRenderer.on('error', (_e, m) => cb(m)),
  onClosed: (cb: () => void) => ipcRenderer.on('closed', () => cb()),
  onUpdateAvailable: (cb: (v: string) => void) => ipcRenderer.on('update-available', (_e, v) => cb(v))
})
