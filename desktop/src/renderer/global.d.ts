export interface DiscoveredDevice {
  id: string
  name: string
  address: string
  port: number
}

export interface PhoneState {
  viewOnly: boolean
  controlAvailable: boolean
  controlEnabledByUser?: boolean
  width: number
  height: number
  rotation: number
  deviceName: string
  paired: boolean
}

export interface XpairBridge {
  startDiscovery: () => void
  connect: (host: string, port?: number) => void
  disconnect: () => void
  input: (payload: Record<string, unknown>) => void
  keyframe: () => void
  appInfo: () => Promise<{ version: string }>
  onDevices: (cb: (devices: DiscoveredDevice[]) => void) => void
  onStatus: (cb: (s: { state: string; message: string; peer?: { id: string; name: string } }) => void) => void
  onPeer: (cb: (p: { id: string; name: string }) => void) => void
  onPaired: (cb: (name: string) => void) => void
  onConfig: (cb: (c: unknown) => void) => void
  onFrame: (cb: (data: Uint8Array, key: boolean) => void) => void
  onState: (cb: (s: PhoneState) => void) => void
  onError: (cb: (m: string) => void) => void
  onClosed: (cb: () => void) => void
  onUpdateAvailable: (cb: (v: string) => void) => void
}

declare global {
  interface Window {
    xpair: XpairBridge
  }
}
