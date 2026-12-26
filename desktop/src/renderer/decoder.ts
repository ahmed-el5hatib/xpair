export interface VideoConfig {
  codec: string
  width: number
  height: number
  rotation: number
  sps: string
  pps: string
}

function base64ToBytes(b64: string): Uint8Array {
  const bin = atob(b64)
  const out = new Uint8Array(bin.length)
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i)
  return out
}

/** Splits an Annex B buffer into NAL units, start codes removed. */
export function splitAnnexB(data: Uint8Array): Uint8Array[] {
  const starts: number[] = []
  const heads: number[] = []
  let i = 0
  while (i + 3 < data.length) {
    if (data[i] === 0 && data[i + 1] === 0 && data[i + 2] === 1) {
      starts.push(i)
      heads.push(i + 3)
      i += 3
    } else if (data[i] === 0 && data[i + 1] === 0 && data[i + 2] === 0 && data[i + 3] === 1) {
      starts.push(i)
      heads.push(i + 4)
      i += 4
    } else {
      i++
    }
  }
  const out: Uint8Array[] = []
  for (let n = 0; n < starts.length; n++) {
    const end = n + 1 < starts.length ? starts[n + 1] : data.length
    if (end > heads[n]) out.push(data.subarray(heads[n], end))
  }
  return out
}

/** WebCodecs wants AVCC: each NAL prefixed with its 4-byte length. */
export function toAvcc(data: Uint8Array): Uint8Array {
  const nals = splitAnnexB(data)
  if (nals.length === 0) return data
  let total = 0
  for (const n of nals) total += 4 + n.length
  const out = new Uint8Array(total)
  let pos = 0
  for (const n of nals) {
    out[pos] = (n.length >>> 24) & 0xff
    out[pos + 1] = (n.length >>> 16) & 0xff
    out[pos + 2] = (n.length >>> 8) & 0xff
    out[pos + 3] = n.length & 0xff
    out.set(n, pos + 4)
    pos += 4 + n.length
  }
  return out
}

function buildAvcC(sps: Uint8Array, pps: Uint8Array): Uint8Array {
  const out = new Uint8Array(11 + sps.length + pps.length)
  out[0] = 1
  out[1] = sps[1]
  out[2] = sps[2]
  out[3] = sps[3]
  out[4] = 0xff
  out[5] = 0xe1
  out[6] = (sps.length >> 8) & 0xff
  out[7] = sps.length & 0xff
  out.set(sps, 8)
  const p = 8 + sps.length
  out[p] = 1
  out[p + 1] = (pps.length >> 8) & 0xff
  out[p + 2] = pps.length & 0xff
  out.set(pps, p + 3)
  return out
}

function hex2(v: number): string {
  return v.toString(16).padStart(2, '0')
}

/** Decodes the H.264 stream with WebCodecs and paints it on a canvas. */
export class H264Player {
  private decoder: VideoDecoder | null = null
  private ctx: CanvasRenderingContext2D | null = null
  private ts = 0
  private gotKey = false

  onNeedKeyframe: (() => void) | null = null
  onError: ((message: string) => void) | null = null
  onFrameSize: ((width: number, height: number) => void) | null = null

  constructor(private canvas: HTMLCanvasElement) {
    this.ctx = canvas.getContext('2d')
  }

  static get supported(): boolean {
    return typeof (globalThis as { VideoDecoder?: unknown }).VideoDecoder !== 'undefined'
  }

  configure(cfg: VideoConfig): void {
    this.close()
    if (!H264Player.supported) {
      this.onError?.('This build cannot decode H.264.')
      return
    }
    const csd = [...splitAnnexB(base64ToBytes(cfg.sps)), ...splitAnnexB(base64ToBytes(cfg.pps))]
    const sps = csd.find((n) => (n[0] & 0x1f) === 7)
    const pps = csd.find((n) => (n[0] & 0x1f) === 8)
    if (!sps || !pps) {
      this.onError?.('The phone sent an incomplete video configuration.')
      return
    }
    const codec = `avc1.${hex2(sps[1])}${hex2(sps[2])}${hex2(sps[3])}`
    this.canvas.width = cfg.width
    this.canvas.height = cfg.height
    this.onFrameSize?.(cfg.width, cfg.height)
    this.ts = 0
    this.gotKey = false

    try {
      this.decoder = new VideoDecoder({
        output: (frame) => {
          if (this.ctx) this.ctx.drawImage(frame, 0, 0, this.canvas.width, this.canvas.height)
          frame.close()
        },
        error: (e) => {
          this.onError?.(e.message)
          this.gotKey = false
          this.onNeedKeyframe?.()
        }
      })
      this.decoder.configure({
        codec,
        description: buildAvcC(sps, pps),
        optimizeForLatency: true
      })
    } catch (e) {
      this.onError?.(`Could not start the video decoder: ${(e as Error).message}`)
    }
  }

  push(data: Uint8Array, keyframe: boolean): void {
    const d = this.decoder
    if (!d || d.state !== 'configured') return
    if (!keyframe && !this.gotKey) return
    if (keyframe) this.gotKey = true
    try {
      d.decode(
        new EncodedVideoChunk({
          type: keyframe ? 'key' : 'delta',
          timestamp: this.ts,
          data: toAvcc(data)
        })
      )
      this.ts += 33333
    } catch (e) {
      this.onError?.((e as Error).message)
    }
  }

  close(): void {
    try {
      this.decoder?.close()
    } catch {
      // already closed
    }
    this.decoder = null
  }
}
