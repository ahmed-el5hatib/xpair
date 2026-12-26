# XPAIR

Mirror and control your Android phone from your computer, over your Wi-Fi. No USB, no ADB, no account.

![The XPAIR desktop app](docs/desktop.png)

XPAIR is two small apps that find each other on the local network:

- **XPAIR for Android** captures the screen with MediaProjection, encodes it with the phone's hardware H.264 encoder and sends it over an encrypted TCP connection.
- **XPAIR for Windows** finds the phone over mDNS, decodes the stream with WebCodecs and shows it in a window. Mouse clicks become taps on the phone.

## Install

| Platform | Download | Notes |
|---|---|---|
| Windows 10/11 | `XPAIR-Setup-<version>.exe` from [Releases](../../releases/latest) | Installs to your user profile, adds a Start menu and desktop shortcut, updates itself. |
| Android 8.0+ | `XPAIR.apk` from [Releases](../../releases/latest) | Allow "install unknown apps" for your browser or file manager once. Each new version installs over the old one. |

## Use it

1. Open XPAIR on the phone and tap **Start sharing**. Android shows its screen-capture prompt: allow it. Android asks every session and there is no way around that.
2. Open XPAIR on the computer. The phone appears in the list within a second or two. Click it.
3. The first time, the two pair themselves and remember each other. Nothing to type.
4. The phone's screen is now on the desktop. Click and drag to tap and swipe, scroll to scroll, and use the toolbar for Back, Home, Recents and Lock.

If the phone never appears, its address is shown in the Android app: type it into **Or type the address** on the desktop. Some routers block multicast between clients, which stops discovery but not the connection.

### Control is optional

Tapping and swiping on the phone needs Android's accessibility service. Without it XPAIR still mirrors the screen and says **View only** instead of pretending taps work. The switch in the Android app pauses control without revoking the permission.

## Security

- Traffic is authenticated with a secret established at pairing and encrypted: AES-256-CTR for video, AES-256-GCM for input. See [PROTOCOL.md](PROTOCOL.md).
- Pairing is trust on first use on your own network. That is fine on a home LAN and not fine on the open internet, which is why v0.1 does not leave the LAN.
- The phone only accepts connections while you are sharing, and you can forget paired computers at any time in the Android app.
- Nothing is sent to a server. There is no server.

## What v0.1 is and is not

v0.1 works on one Wi-Fi network. Mirroring the phone while you are away from home needs a relay path, which is v0.2: signaling plus STUN, with TURN only when a NAT forces it.

Not in v0.1 yet: audio, clipboard, file transfer, multi-device mirroring.

The desktop client has been tested against a scripted phone that streams a real H.264
clip, which covers pairing, encryption, decoding and painting. The phone half has not
been run on a device yet.

## Build from source

Android, with JDK 17 and the Android SDK 34:

```
cd android
./gradlew assembleRelease
```

Desktop, with Node 20:

```
cd desktop
npm install
npm run build      # compiles the main process and the renderer
npm run dist       # Windows installer into desktop/release
```

The APK is signed with the keystore committed in `keystore/`, so versions install over each other. It is a public test key, not a secret.

## License

MIT. See [LICENSE](LICENSE).
