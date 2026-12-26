import { Bonjour, Browser, Service } from 'bonjour-service'

export interface DiscoveredDevice {
  id: string
  name: string
  host: string
  port: number
  address: string
}

/**
 * Finds phones advertising _xpair._tcp on the local network. mDNS is the fast path;
 * the UI also accepts a typed address for networks that block multicast.
 */
export class Discovery {
  private bonjour: Bonjour | null = null
  private browser: Browser | null = null
  private devices = new Map<string, DiscoveredDevice>()
  onUpdate: ((devices: DiscoveredDevice[]) => void) | null = null

  start(): void {
    if (this.browser) return
    this.bonjour = new Bonjour()
    this.browser = this.bonjour.find({ type: 'xpair' })
    this.browser.on('up', (service: Service) => this.upsert(service))
    this.browser.on('down', (service: Service) => this.remove(service))
  }

  stop(): void {
    try {
      this.browser?.stop()
      this.bonjour?.destroy()
    } catch {
      // ignore
    }
    this.browser = null
    this.bonjour = null
  }

  list(): DiscoveredDevice[] {
    return [...this.devices.values()]
  }

  private upsert(service: Service): void {
    const txt = (service.txt ?? {}) as Record<string, string>
    const id = String(txt.id ?? service.name)
    const address = this.pickAddress(service)
    if (!address) return
    this.devices.set(id, {
      id,
      name: String(txt.name ?? service.name ?? 'Android'),
      host: service.host ?? address,
      port: service.port ?? 47821,
      address
    })
    this.emit()
  }

  private remove(service: Service): void {
    const txt = (service.txt ?? {}) as Record<string, string>
    const id = String(txt.id ?? service.name)
    if (this.devices.delete(id)) this.emit()
  }

  private pickAddress(service: Service): string | null {
    const addresses = service.addresses ?? []
    const v4 = addresses.find((a) => /^\d+\.\d+\.\d+\.\d+$/.test(a))
    if (v4) return v4
    const referer = (service as unknown as { referer?: { address?: string } }).referer
    if (referer?.address) return referer.address
    if (service.host && /^\d+\.\d+\.\d+\.\d+$/.test(service.host)) return service.host
    return addresses[0] ?? null
  }

  private emit(): void {
    this.onUpdate?.(this.list())
  }
}
