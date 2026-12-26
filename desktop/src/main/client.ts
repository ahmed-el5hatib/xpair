import * as net from 'net'
import * as crypto from 'crypto'
import * as fs from 'fs'
import * as path from 'path'
import { EventEmitter } from 'events'

export const PROTO_VERSION = 1
export const DEFAULT_PORT = 47821

export const T = {
  HELLO: 0x01,
  CHALLENGE: 0x02,
  PAIR_OFFER: 0x03,
  AUTH: 0x04,
  AUTH_OK: 0x05,
  ERROR: 0x06,
  BYE: 0x07,
  STATE: 0x10,
  VIDEO_CONFIG: 0x11,
  VIDEO_FRAME: 0x12,
  REQUEST_KEYFRAME: 0x13,
  INPUT: 0x20,
  PING: 0x30,
  PONG: 0x31
} as const

export interface VideoConfig {
  codec: string
  width: number
  height: number
  rotation: number
  sps: string
  pps: string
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

interface Pairing {
  secret: string
  name: string
  pairedAt: number
}

function hkdf(secret: Buffer, salt: Buffer, info: string, len = 32): Buffer {
  const prk = crypto.createHmac('sha256', salt).update(secret).digest()
  const out = Buffer.alloc(len)
  let prev = Buffer.alloc(0)
  let pos = 0
  let counter = 1
  while (pos < len) {
    prev = crypto
      .createHmac('sha256', prk)
      .update(Buffer.concat([prev, Buffer.from(info, 'utf8'), Buffer.from([counter])]))
      .digest()
    prev.copy(out, pos)
    pos += prev.length
    counter++
  }
  return out.subarray(0, len)
}

function ctrDecrypt(key: Buffer, counter: number, data: Buffer): Buffer {
  const iv = Buffer.alloc(16)
  iv.writeBigUInt64BE(BigInt(counter), 8)
  const d = crypto.createDecipheriv('aes-256-ctr', key, iv)
  return Buffer.concat([d.update(data), d.final()])
}

function gcmSeal(key: Buffer, plain: Buffer): Buffer {
  const nonce = crypto.randomBytes(12)
  const c = crypto.createCipheriv('aes-256-gcm', key, nonce)
  const ct = Buffer.concat([c.update(plain), c.final()])
  return Buffer.concat([nonce, ct, c.getAuthTag()])
}

function gcmOpen(key: Buffer, sealed: Buffer): Buffer | null {
  try {
    if (sealed.length < 28) return null
    const nonce = sealed.subarray(0, 12)
    const tag = sealed.subarray(sealed.length - 16)
    const ct = sealed.subarray(12, sealed.length - 16)
    const d = crypto.createDecipheriv('aes-256-gcm', key, nonce)
    d.setAuthTag(tag)
    return Buffer.concat([d.update(ct), d.final()])
  } catch {
    return null
  }
}

/**
 * One connection to a phone: pairing handshake, then encrypted video and input.
 * See PROTOCOL.md for the wire format.
 */
export class XpairClient extends EventEmitter {
  private socket: net.Socket | null = null
  private buffer = Buffer.alloc(0)
  private ready = false
  private clientNonce = crypto.randomBytes(32)
  private serverNonce: Buffer | null = null
  private sessionKey: Buffer | null = null
  private peerId = ''
  private peerName = ''
  private pingTimer: NodeJS.Timeout | null = null
  private readonly deviceId: string

  constructor(private dataDir: string) {
    super()
    this.deviceId = this.loadOrCreateDeviceId()
  }

  get isReady(): boolean {
    return this.ready
  }

  connect(host: string, port: number): void {
    this.disconnect()
    this.ready = false
    this.buffer = Buffer.alloc(0)
    this.clientNonce = crypto.randomBytes(32)
    this.serverNonce = null
    this.sessionKey = null

    const socket = net.createConnection({ host, port })
    this.socket = socket
    socket.setNoDelay(true)
    socket.setTimeout(20000)
    socket.on('connect', () => {
      this.emit('status', 'handshake')
      this.send(T.HELLO, {
        v: PROTO_VERSION,
        deviceId: this.deviceId,
        name: 'XPAIR Desktop',
        platform: 'desktop',
        nonce: this.clientNonce.toString('hex')
      })
    })
    socket.on('data', (chunk) => this.onData(chunk))
    socket.on('timeout', () => {
      if (!this.ready) this.fail('The phone did not answer. Check that it is sharing and on the same Wi-Fi.')
    })
    socket.on('error', (err) => this.fail(err.message))
    socket.on('close', () => {
      this.cleanup()
      this.emit('closed')
    })
  }

  disconnect(): void {
    this.cleanup()
    try {
      if (this.socket && !this.socket.destroyed) {
        this.socket.end()
        this.socket.destroy()
      }
    } catch {
      // ignore
    }
    this.socket = null
  }

  sendInput(payload: Record<string, unknown>): void {
    if (!this.ready || !this.sessionKey) return
    this.send(T.INPUT, gcmSeal(this.sessionKey, Buffer.from(JSON.stringify(payload), 'utf8')))
  }

  requestKeyframe(): void {
    if (!this.ready || !this.sessionKey) return
    this.send(T.REQUEST_KEYFRAME, gcmSeal(this.sessionKey, Buffer.from('{}', 'utf8')))
  }

  private cleanup(): void {
    this.ready = false
    if (this.pingTimer) {
      clearInterval(this.pingTimer)
      this.pingTimer = null
    }
  }

  private fail(message: string): void {
    this.emit('error', message)
    this.disconnect()
  }

  private onData(chunk: Buffer): void {
    this.buffer = Buffer.concat([this.buffer, chunk])
    while (this.buffer.length >= 5) {
      const len = this.buffer.readUInt32BE(0)
      if (len < 1 || len > 8 * 1024 * 1024) {
        this.fail('Protocol error: bad frame length.')
        return
      }
      if (this.buffer.length < 4 + len) return
      const type = this.buffer[4]
      const body = Buffer.from(this.buffer.subarray(5, 4 + len))
      this.buffer = this.buffer.subarray(4 + len)
      this.handle(type, body)
    }
  }

  private handle(type: number, body: Buffer): void {
    if (!this.ready) {
      this.handleHandshake(type, body)
      return
    }
    switch (type) {
      case T.VIDEO_CONFIG: {
        const plain = this.decryptVideo(body)
        if (!plain || plain.length < 2) return
        // The envelope carries a flags byte like every video frame; a config sent
        // without one is still accepted.
        const json = plain[0] === 0x7b ? plain : plain.subarray(1)
        try {
          this.emit('config', JSON.parse(json.toString('utf8')) as VideoConfig)
        } catch {
          this.emit('error', 'The phone sent an unreadable video configuration.')
        }
        return
      }
      case T.VIDEO_FRAME: {
        if (body.length < 9) return
        const counter = Number(body.readBigUInt64BE(0))
        const plain = this.decryptWith(this.sessionKey, counter, body.subarray(8))
        if (!plain || plain.length < 2) return
        this.emit('frame', plain.subarray(1), (plain[0] & 1) === 1)
        return
      }
      case T.STATE: {
        const plain = gcmOpen(this.sessionKey!, body)
        if (!plain) return
        try {
          this.emit('state', JSON.parse(plain.toString('utf8')) as PhoneState)
        } catch {
          // ignore
        }
        return
      }
      case T.ERROR: {
        try {
          this.emit('error', JSON.parse(body.toString('utf8')).message ?? 'Phone reported an error.')
        } catch {
          this.emit('error', 'Phone reported an error.')
        }
        return
      }
      case T.PING:
        this.send(T.PONG, gcmSeal(this.sessionKey!, Buffer.from('{}', 'utf8')))
        return
      case T.PONG:
        return
      default:
        return
    }
  }

  private decryptVideo(body: Buffer): Buffer | null {
    if (body.length < 9) return null
    const counter = Number(body.readBigUInt64BE(0))
    return this.decryptWith(this.sessionKey, counter, body.subarray(8))
  }

  private decryptWith(key: Buffer | null, counter: number, data: Buffer): Buffer | null {
    if (!key) return null
    try {
      return ctrDecrypt(key, counter, data)
    } catch {
      return null
    }
  }

  private handleHandshake(type: number, body: Buffer): void {
    switch (type) {
      case T.CHALLENGE: {
        const msg = JSON.parse(body.toString('utf8')) as {
          deviceId: string
          name: string
          nonce: string
          known: boolean
        }
        this.peerId = msg.deviceId
        this.peerName = msg.name
        this.serverNonce = Buffer.from(msg.nonce, 'hex')
        this.emit('peer', { id: msg.deviceId, name: msg.name })
        if (msg.known) {
          const secret = this.pairingSecret(msg.deviceId)
          if (!secret) {
            this.fail(
              `This phone remembers a different pairing for this computer. Remove the pairing on the phone (Forget all) and connect again.`
            )
            return
          }
          this.sendAuth(secret)
        }
        return
      }
      case T.PAIR_OFFER: {
        const msg = JSON.parse(body.toString('utf8')) as { secret: string }
        const secret = Buffer.from(msg.secret, 'base64')
        this.storePairing(this.peerId, secret, this.peerName)
        this.emit('paired', this.peerName)
        this.sendAuth(secret)
        return
      }
      case T.AUTH_OK: {
        const msg = JSON.parse(body.toString('utf8')) as { mac: string; salt: string }
        const secret = this.pairingSecret(this.peerId)
        if (!secret || !this.serverNonce) {
          this.fail('Pairing data is missing.')
          return
        }
        const expected = crypto
          .createHmac('sha256', secret)
          .update(Buffer.concat([Buffer.from('xpair-server', 'utf8'), this.serverNonce, this.clientNonce]))
          .digest()
        const claimed = Buffer.from(msg.mac, 'hex')
        if (expected.length !== claimed.length || !crypto.timingSafeEqual(expected, claimed)) {
          this.fail('The phone failed to authenticate. Try connecting again.')
          return
        }
        this.sessionKey = hkdf(secret, Buffer.from(msg.salt, 'hex'), 'xpair-v1-session')
        this.ready = true
        if (this.socket) this.socket.setTimeout(0)
        this.pingTimer = setInterval(() => {
          if (this.sessionKey) this.send(T.PING, gcmSeal(this.sessionKey, Buffer.from('{}', 'utf8')))
        }, 10000)
        this.emit('ready', { id: this.peerId, name: this.peerName })
        return
      }
      case T.ERROR: {
        try {
          this.emit('error', JSON.parse(body.toString('utf8')).message ?? 'Phone reported an error.')
        } catch {
          this.emit('error', 'Phone reported an error.')
        }
        this.disconnect()
        return
      }
      default:
        return
    }
  }

  private sendAuth(secret: Buffer): void {
    if (!this.serverNonce) return
    const mac = crypto
      .createHmac('sha256', secret)
      .update(Buffer.concat([Buffer.from('xpair-client', 'utf8'), this.clientNonce, this.serverNonce]))
      .digest()
    this.send(T.AUTH, { mac: mac.toString('hex') })
  }

  private send(type: number, payload: Record<string, unknown> | Buffer): void {
    if (!this.socket || this.socket.destroyed) return
    const body = Buffer.isBuffer(payload)
      ? payload
      : Buffer.from(JSON.stringify(payload), 'utf8')
    const header = Buffer.alloc(5)
    header.writeUInt32BE(body.length + 1, 0)
    header[4] = type
    this.socket.write(Buffer.concat([header, body]))
  }

  private pairingFile(): string {
    return path.join(this.dataDir, 'pairings.json')
  }

  private loadPairings(): Record<string, Pairing> {
    try {
      return JSON.parse(fs.readFileSync(this.pairingFile(), 'utf8')) as Record<string, Pairing>
    } catch {
      return {}
    }
  }

  private pairingSecret(deviceId: string): Buffer | null {
    const all = this.loadPairings()
    const entry = all[deviceId]
    if (!entry?.secret) return null
    return Buffer.from(entry.secret, 'base64')
  }

  private storePairing(deviceId: string, secret: Buffer, name: string): void {
    if (!deviceId) return
    const all = this.loadPairings()
    all[deviceId] = { secret: secret.toString('base64'), name, pairedAt: Date.now() }
    try {
      fs.mkdirSync(this.dataDir, { recursive: true })
      fs.writeFileSync(this.pairingFile(), JSON.stringify(all, null, 2), { mode: 0o600 })
    } catch (e) {
      this.emit('error', `Could not save the pairing: ${(e as Error).message}`)
    }
  }

  private loadOrCreateDeviceId(): string {
    const file = path.join(this.dataDir, 'device.json')
    try {
      const raw = JSON.parse(fs.readFileSync(file, 'utf8')) as { id?: string }
      if (raw.id) return raw.id
    } catch {
      // create below
    }
    const id = crypto.randomBytes(8).toString('hex')
    try {
      fs.mkdirSync(this.dataDir, { recursive: true })
      fs.writeFileSync(file, JSON.stringify({ id }, null, 2))
    } catch {
      // ignore, id stays in memory for this run
    }
    return id
  }
}
