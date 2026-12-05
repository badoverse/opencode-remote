# opencode remote (Android)

Companion app for the `/remote` command. It finds opencode servers on the local
network over mDNS/Bonjour (`_opencode._tcp`), and keeps saved servers — including
Tailscale addresses — one tap away. It opens them in a WebView, signing in
automatically with the server password you enter once.

## What it does

- Browses `_opencode._tcp` with Android's `NsdManager` and lists every server it
  finds ("opencode on fedora — 192.168.0.119:4096").
- Shows servers as cards in two groups, **On this Wi-Fi** and **Saved**, each
  with an online/offline/checking status that refreshes every 20 seconds.
  Addresses in `100.64.0.0/10` or ending in `.ts.net` are labelled "Tailscale".
  Long-press a card, or tap its ⋮ button, to rename, copy, save or remove it.
- Tap a server: the app calls `POST /api/pair` with HTTP Basic auth, then loads
  `/auth/connect/<code>`, which sets the 30-day session cookie inside the
  WebView. No URL or password typing on every visit.
- LAN taps ask for the password unless **Remember for 7 days** was used; the old
  WebView cookie is cleared first, so a previous 30-day session can't skip it.
  Tailscale taps use the saved password and stay one-tap. A wrong password
  brings the password dialog back with an error; an unreachable server shows
  a screen with troubleshooting tips and **Try again**.
- **Add server** takes a `host:port` and an optional name. The ⋮ menu has
  **How it works** and **Sign out** (clears the WebView session, saved LAN
  passwords, and the saved Tailscale password).
- Follows the system theme until you pick one with the sun/moon button. The
  WebView sets `opencode-color-scheme`, so the chat follows the same choice.
- Manual `host:port` entry for networks where multicast is blocked. Whatever you
  enter is saved for next time.
- Deep link, so a link can open the app directly and save the server:
  `opencode-remote://connect?host=192.168.0.119&port=4096`

The server side is advertised by `command/remote.sh` using `avahi-publish` (install
`avahi`/`avahi-utils` if the Discovery line is missing). The TXT record carries
`ip=<LAN address>` so the phone does not pick the docker/VPN address.

## Tailscale (and other tailnets)

mDNS is link-local and does not cross Tailscale, so the search list cannot find
an off-LAN server. Two ways to get it pinned:

- Automatic: while the phone and PC are on the same Wi-Fi, the server's mDNS TXT
  record carries `tailscale=<ip>` (see `command/remote.sh`). The app saves that
  address automatically and labels it Tailscale, so it is already in the list
  when you leave the LAN.
- Manual: enter `100.x.y.z:4096` once, or use
  `opencode-remote://connect?host=100.x.y.z&port=4096`.

Either way it stays at the top of the list and connects with one tap from any
network while the tailnet is connected on both devices.

## Build

Requirements: JDK 17+, Android SDK with `platforms;android-35` and
`build-tools;35.0.0`, Gradle 8.9+ (tested 8.11.1).

```bash
cd android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk` (~870 KB).

Gradle 8.11 does not run on JDK 25; point `JAVA_HOME` at JDK 17 or 21 if the
build fails with just a version number as the error.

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
