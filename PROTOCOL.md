# XPAIR wire protocol (v1)

XPAIR mirrors an Android screen to a desktop over the local network. The phone is
the server, the desktop is the client. One TCP connection carries everything:
handshake, video, input and keepalive.

- Transport: TCP, default port `47821`.
- Discovery: mDNS/NSD service type `_xpair._tcp` with TXT records `id`, `name`, `v`.
- Framing: `uint32 length` (big endian, body length) + `uint8 type` + `body`.
  Maximum frame size 8 MiB.

## Handshake (plaintext)

```
desktop -> phone   HELLO       {"v":1,"deviceId":"...","name":"...","platform":"desktop","nonce":"<32B hex>"}
phone   -> desktop CHALLENGE   {"v":1,"deviceId":"...","name":"...","platform":"android","nonce":"<32B hex>","known":true|false,"rotation":0}
phone   -> desktop PAIR_OFFER  {"secret":"<32B base64>"}          # only when known=false
desktop -> phone   AUTH        {"mac":"<hex>"}
phone   -> desktop AUTH_OK     {"mac":"<hex>","salt":"<16B hex>"}
phone   -> desktop STATE       {...}                              # immediately after AUTH_OK
```

`mac` is HMAC-SHA256:

- client: `HMAC(secret, "xpair-client" || clientNonce || serverNonce)`
- server: `HMAC(secret, "xpair-server" || serverNonce || clientNonce)`

The session key is `HKDF-SHA256(secret, salt, "xpair-v1-session")` (32 bytes).

### Pairing

Pairing is automatic and needs no code. On the first connection the phone answers
with `PAIR_OFFER`, which carries a fresh random secret; both sides store it against
the peer's `deviceId` and reuse it forever after. A device that is not paired only
gets that one offer: the phone shows a pairing notification, and the desktop must
present the stored secret on every later connection. Removing the pairing on either
side (or revoking a device on the phone) invalidates the secret.

Because the offer travels in the clear on the first connection, first-time pairing
is trust-on-first-use: an attacker already on the same LAN at that exact moment
could take part in it. Every connection after that is authenticated by the secret.
The internet path (v0.2) replaces this with a proper handshake, since trust on first
use over the open internet is not acceptable.

## Encrypted traffic

Everything after `AUTH_OK` is encrypted. Two schemes, chosen per frame type:

- **Video** (`VIDEO_CONFIG`, `VIDEO_FRAME`): AES-256-CTR. The body starts with an
  8-byte big-endian counter; the IV is 8 zero bytes followed by that counter. CTR is
  used because it streams and needs no padding; a frame lost in transit cannot
  desynchronise later frames because each frame carries its own counter.
- **Control** (`INPUT`, `STATE`, `REQUEST_KEYFRAME`, `ERROR`, `PING`, `PONG`):
  AES-256-GCM. The body is `nonce(12) || ciphertext || tag(16)`. Input injection
  changes what the phone does, so those frames are authenticated.

## Frame types

| type | name | direction | body |
|------|------|-----------|------|
| 0x01 | HELLO | desktop to phone | JSON |
| 0x02 | CHALLENGE | phone to desktop | JSON |
| 0x03 | PAIR_OFFER | phone to desktop | JSON |
| 0x04 | AUTH | desktop to phone | JSON |
| 0x05 | AUTH_OK | phone to desktop | JSON |
| 0x06 | ERROR | both | JSON `{"message":"..."}` |
| 0x10 | STATE | phone to desktop | JSON |
| 0x11 | VIDEO_CONFIG | phone to desktop | `counter(8) + flags(1) + json` |
| 0x12 | VIDEO_FRAME | phone to desktop | `counter(8) + flags(1) + annexb` |
| 0x13 | REQUEST_KEYFRAME | desktop to phone | empty |
| 0x20 | INPUT | desktop to phone | JSON |
| 0x30 | PING | both | empty |
| 0x31 | PONG | both | empty |

### STATE

```json
{"viewOnly":false,"controlAvailable":true,"width":1080,"height":2400,
 "rotation":0,"deviceName":"Pixel","paired":true}
```

`viewOnly` is true whenever the phone cannot inject input: accessibility service not
enabled, or the user turned control off in the app. The desktop shows a plain
"view only" badge and does not send input frames.

### VIDEO_CONFIG

```json
{"codec":"avc1","width":1080,"height":2400,"rotation":0,
 "sps":"<base64 csd-0>","pps":"<base64 csd-1>"}
```

Sent whenever the encoder format changes: on session start, on rotation and on
resolution change. It uses the same envelope as a video frame, with the flags byte
always zero. `csd-0` and `csd-1` are the raw `MediaCodec` codec-specific data
(SPS/PPS with start codes), which the desktop converts to `avcC` for WebCodecs.

### VIDEO_FRAME

`counter` is the CTR counter, `flags` bit 0 is set on a keyframe. The payload is the
encoder output in Annex B form (start-code separated NAL units).

### INPUT

```json
{"kind":"touch","action":"down","x":0.42,"y":0.61}
{"kind":"touch","action":"move","x":0.44,"y":0.65}
{"kind":"touch","action":"up","x":0.45,"y":0.66}
{"kind":"key","key":"back"}
{"kind":"scroll","x":0.5,"y":0.5,"dy":-0.35}
```

`x` and `y` are normalised to the phone's display (0..1). Touch down, move and up
are accumulated on the phone into a single gesture, because Android's accessibility
API dispatches a whole gesture at once rather than incremental pointer events.

## Versioning

`v` in HELLO and CHALLENGE is the protocol version. Both sides refuse a mismatched
version with an `ERROR` frame so a stale client never silently misbehaves.
