# Building XPAIR

## Android

Needs JDK 17 and Android SDK platform 34 with build-tools 34.0.0.

```
cd android
./gradlew assembleRelease        # signed APK in app/build/outputs/apk/release/
./gradlew assembleDebug          # same, for a quick check
```

Version numbers come from Gradle properties so CI can stamp a tag:

```
./gradlew assembleRelease -PxpairVersionName=0.1.1 -PxpairVersionCode=2
```

`versionCode` must go up for a new APK to install over the old one.

## Desktop

Needs Node 20.

```
cd desktop
npm install
npm run build:main       # main process and preload, TypeScript to dist-electron/
npm run build:renderer   # React renderer, Vite to dist/
npm run dist             # Windows NSIS installer, into desktop/release/
```

`npm run dist` only produces a Windows installer when run on Windows. The GitHub
Actions workflow does it on `windows-latest`.

## Releasing

Push a tag:

```
git tag v0.1.1 && git push origin v0.1.1
```

The build workflow then publishes one release containing `XPAIR.apk`, `XPAIR-Setup-<version>.exe`
and `latest.yml`, which is what the desktop updater reads.
