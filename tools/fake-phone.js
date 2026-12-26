// Speaks the XPAIR phone side of PROTOCOL.md so the desktop client can be tested
// without an Android device. Sends a real H.264 stream produced by ffmpeg.
const net = require('net')
const crypto = require('crypto')
const fs = require('fs')

const T = { HELLO:1, CHALLENGE:2, PAIR_OFFER:3, AUTH:4, AUTH_OK:5, ERROR:6, STATE:0x10, VIDEO_CONFIG:0x11, VIDEO_FRAME:0x12, REQUEST_KEYFRAME:0x13, INPUT:0x20, PING:0x30, PONG:0x31 }

function hkdf(secret, salt, info, len = 32) {
  const prk = crypto.createHmac('sha256', salt).update(secret).digest()
  const out = Buffer.alloc(len); let prev = Buffer.alloc(0); let pos = 0; let c = 1
  while (pos < len) {
    prev = crypto.createHmac('sha256', prk).update(Buffer.concat([prev, Buffer.from(info), Buffer.from([c])])).digest()
    prev.copy(out, pos); pos += prev.length; c++
  }
  return out.subarray(0, len)
}
function ctr(key, counter, data) {
  const iv = Buffer.alloc(16); iv.writeBigUInt64BE(BigInt(counter), 8)
  const c = crypto.createCipheriv('aes-256-ctr', key, iv)
  return Buffer.concat([c.update(data), c.final()])
}
function gcmSeal(key, plain) {
  const nonce = crypto.randomBytes(12)
  const c = crypto.createCipheriv('aes-256-gcm', key, nonce)
  const ct = Buffer.concat([c.update(plain), c.final()])
  return Buffer.concat([nonce, ct, c.getAuthTag()])
}

// --- split the ffmpeg stream into access units ---
const raw = fs.readFileSync('/tmp/test.h264')
const nals = []
let i = 0
while (i < raw.length - 3) {
  if (raw[i] === 0 && raw[i+1] === 0 && raw[i+2] === 1) {
    let j = i + 3
    while (j < raw.length - 3 && !(raw[j] === 0 && raw[j+1] === 0 && raw[j+2] === 1)) j++
    nals.push(raw.subarray(i, j))
    i = j
  } else i++
}
let sps = null, pps = null
for (const n of nals) {
  const t = n[3] & 0x1f
  if (t === 7 && !sps) sps = n
  if (t === 8 && !pps) pps = n
}
const aus = []
let cur = []
for (const n of nals) {
  const t = n[3] & 0x1f
  if (t === 1 || t === 5) { if (cur.length) aus.push(cur); cur = [n] }
  else cur.push(n)
}
if (cur.length) aus.push(cur)
console.log('nals', nals.length, 'access units', aus.length, 'sps', sps.length, 'pps', pps.length)

const server = net.createServer((sock) => {
  sock.setNoDelay(true)
  let buf = Buffer.alloc(0)
  let key = null, counter = 0, authed = false

  const send = (type, body) => {
    const h = Buffer.alloc(5); h.writeUInt32BE(body.length + 1, 0); h[4] = type
    sock.write(Buffer.concat([h, body]))
  }
  const sendVideo = (type, data, keyframe) => {
    const c = ++counter
    const plain = Buffer.concat([Buffer.from([keyframe ? 1 : 0]), data])
    const enc = ctr(key, c, plain)
    const b = Buffer.alloc(8 + enc.length); b.writeBigUInt64BE(BigInt(c), 0); enc.copy(b, 8)
    send(type, b)
  }

  sock.on('data', (chunk) => {
    buf = Buffer.concat([buf, chunk])
    while (buf.length >= 5) {
      const len = buf.readUInt32BE(0)
      if (buf.length < 4 + len) return
      const type = buf[4], body = buf.subarray(5, 4 + len)
      buf = buf.subarray(4 + len)
      if (type === T.HELLO) {
        const hello = JSON.parse(body.toString())
        const serverNonce = crypto.randomBytes(32)
        const secret = crypto.randomBytes(32)
        send(T.CHALLENGE, Buffer.from(JSON.stringify({ v:1, deviceId:'fakephone0001', name:'Test Phone', platform:'android', nonce: serverNonce.toString('hex'), known:false })))
        send(T.PAIR_OFFER, Buffer.from(JSON.stringify({ secret: secret.toString('base64') })))
        sock._secret = secret; sock._clientNonce = Buffer.from(hello.nonce, 'hex'); sock._serverNonce = serverNonce
      } else if (type === T.AUTH) {
        const claim = Buffer.from(JSON.parse(body.toString()).mac, 'hex')
        const expect = crypto.createHmac('sha256', sock._secret)
          .update(Buffer.concat([Buffer.from('xpair-client'), sock._clientNonce, sock._serverNonce])).digest()
        if (!crypto.timingSafeEqual(claim, expect)) { send(T.ERROR, Buffer.from('{"message":"bad mac"}')); sock.destroy(); return }
        const salt = crypto.randomBytes(16)
        const mac = crypto.createHmac('sha256', sock._secret)
          .update(Buffer.concat([Buffer.from('xpair-server'), sock._serverNonce, sock._clientNonce])).digest()
        send(T.AUTH_OK, Buffer.from(JSON.stringify({ mac: mac.toString('hex'), salt: salt.toString('hex') })))
        key = hkdf(sock._secret, salt, 'xpair-v1-session')
        authed = true
        console.log('authenticated, streaming', aus.length, 'frames')
        send(T.STATE, gcmSeal(key, Buffer.from(JSON.stringify({
          viewOnly:false, controlAvailable:true, width:540, height:1170, rotation:0, deviceName:'Test Phone', paired:true
        }))))
        sendVideo(T.VIDEO_CONFIG, Buffer.from(JSON.stringify({
          codec:'avc1', width:540, height:1170, rotation:0,
          sps: Buffer.from(sps).toString('base64'), pps: Buffer.from(pps).toString('base64')
        })), false)
        let n = 0
        const timer = setInterval(() => {
          if (!authed || n >= aus.length) { clearInterval(timer); return }
          const au = aus[n]
          const isKey = au.some(x => (x[3] & 0x1f) === 5)
          sendVideo(T.VIDEO_FRAME, Buffer.concat(au), isKey)
          n++
        }, 33)
        sock.on('close', () => clearInterval(timer))
      } else if (type === T.PING) {
        if (key) send(T.PONG, gcmSeal(key, Buffer.from('{}')))
      } else if (type === T.INPUT) {
        console.log('INPUT received')
      }
    }
  })
  sock.on('error', () => {})
})
server.listen(47821, '127.0.0.1', () => console.log('fake phone listening'))
