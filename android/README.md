# opencode remote (Android)

Companion app for the `/remote` command. It finds opencode servers on the local
network over mDNS/Bonjour (`_opencode._tcp`) and opens them in a WebView, signing
in automatically with the server password you enter once.

## What it does

- Browses `_opencode._tcp` with Android's `NsdManager` and lists every server it
  finds ("opencode on fedora — 192.168.0.119:4096").
- Tap a server: the app calls `POST /api/pair` with HTTP Basic auth, then loads
  `/auth/connect/<code>`, which sets the 30-day session cookie inside the
  WebView. No URL or password typing on every visit.
- Manual `host:port` entry for networks where multicast is blocked.
- Deep link, so a link can open the app directly:
  `opencode-remote://connect?host=192.168.0.119&port=4096`

The server side is advertised by `command/remote.sh` using `avahi-publish` (install
`avahi`/`avahi-utils` if the Discovery line is missing). The TXT record carries
`ip=<LAN address>` so the phone does not pick the docker/VPN address.

## Build

Requirements: JDK 17+, Android SDK with `platforms;android-35` and
`build-tools;35.0.0`, Gradle 8.9+ (tested 8.11.1).

```bash
cd android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradle assembleDebug   # or a local gradle 8.11.1 install
```

Output: `app/build/outputs/apk/debug/app-debug.apk` (~800 KB).

## Install

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On MIUI/HyperOS, `adb install` can fail with
`INSTALL_FAILED_USER_RESTRICTED` even when "Install via USB" is on. Workaround:

```bash
adb push app/build/outputs/apk/debug/app-debug.apk /data/local/tmp/oc.apk
adb shell pm install -r -t /data/local/tmp/oc.apk
```

Or copy the APK to the phone and open it with a file manager.

## Notes

- The password is stored in the app's private `SharedPreferences` (mode private,
  not encrypted). Use a throwaway password or a dedicated device if that matters.
- Cleartext HTTP is required because `opencode serve` is plain HTTP on the LAN.
- Tested on a Redmi Note 10 Pro, Android 13 (API 33).
