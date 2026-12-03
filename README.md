# opencode `/remote` command

A custom opencode command that starts opencode's web server bound to `0.0.0.0` so you can control it from a phone or another computer on your LAN.

## What it does

Running `/remote` in opencode:

- Launches `opencode serve --hostname 0.0.0.0 --port 4096` fully detached, so it does not hold the shell open.
- Picks the real LAN adapter (skips Docker/virtual/tunnel interfaces).
- Generates a random server password (or reuses the one from the already running server) and saves it to `~/.config/opencode/remote-password`, so saved logins keep working.
- Advertises itself as `_opencode._tcp` over mDNS so the companion Android app can find it automatically.
- Opens a QR code for a one-time pairing link: scan it with the phone camera and the browser is signed in for 30 days — no URL or password typing.
- Prints the local URL, LAN URL, username, password, and the pairing link as a fallback.

## Install (Linux / macOS)

```bash
mkdir -p ~/.local/bin ~/.config/opencode/commands
install -m 755 command/remote.sh ~/.local/bin/opencode-remote
cp command/remote.md ~/.config/opencode/commands/remote.md
```

Make sure `~/.local/bin` is in `PATH`. OpenCode reloads command files automatically, so no restart is needed.

## Install (Windows)

```powershell
$dest = Join-Path $env:USERPROFILE '.config\opencode\command'
New-Item -ItemType Directory -Force -Path $dest | Out-Null
Copy-Item -LiteralPath .\command\remote-windows.md -Destination (Join-Path $dest 'remote.md') -Force
```

Then restart opencode (or start a new session) and run `/remote`.

## Phone app (auto-discovery)

`android/` is a small companion APK. The server advertises `_opencode._tcp` over
mDNS and the app lists every opencode server on the Wi-Fi, then connects with one
tap and signs in automatically (it redeems a `/api/pair` code, so no password
typing).

- Build/install instructions and the MIUI workaround: [`android/README.md`](android/README.md)
- Requires `avahi` on the PC (`avahi-publish`); without it everything else still
  works, the phone just won't auto-detect the server.
- Prebuilt debug APK after building: `android/app/build/outputs/apk/debug/app-debug.apk`

## Usage notes

- **Phones:** easiest is the QR code `/remote` opens (or `opencode-remote pair --open`). It encodes a one-time `/auth/connect/<code>` link that expires in 5 minutes and signs that browser in for 30 days. `opencode-remote pair` prints a fresh link/QR without restarting the server.
- The LAN URL only works while both devices are on the same network. For access from anywhere, expose the port through a tunnel/VPN or use a build with native `opencode pair --remote`.
- The helper also takes `start` (default), `pair`, `stop` and `status`: `opencode-remote stop`. `start --no-open` skips opening the QR image.
- State (password, pid, log, QR) lives in `$XDG_RUNTIME_DIR/opencode-remote/` (or `/tmp/opencode-remote/` on macOS). The password itself is kept in `~/.config/opencode/remote-password` (mode 600).
- To use a fixed password, set `OPENCODE_SERVER_PASSWORD` before starting the server.
- To change the port, set `OPENCODE_REMOTE_PORT`.
- The pairing link is a bearer credential for 30 days; anyone who sees the QR can control opencode. Keep it on your own network.
- If the phone can't connect, allow TCP 4096 through the firewall, e.g. on Fedora:
  `sudo firewall-cmd --add-port=4096/tcp`
