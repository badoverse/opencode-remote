# opencode `/remote` command

A custom opencode command that exposes an opencode server on `0.0.0.0` so you can control it from a phone or another computer on your LAN.

## What it does

Running `/remote` in opencode:

- Reuses the opencode background service the TUI is already connected to, exposing it on `0.0.0.0` through a small TCP bridge (`socat` on Linux/macOS, a built-in PowerShell forwarder on Windows). If no background service is running (or `OPENCODE_REMOTE_STANDALONE=1` is set), it launches a detached `opencode serve --hostname 0.0.0.0 --port 4096` instead.
- Picks the real LAN adapter (skips Docker/virtual/tunnel interfaces).
- Generates a random server password (or reuses the one from the already running server) and saves it to `~/.config/opencode/remote-password`, so saved logins keep working.
- Advertises itself as `_opencode._tcp` over mDNS so the companion Android app can find it automatically, including a `tailscale=<ip>` TXT record so the app pins the off-LAN address too.
- Opens a QR code for a one-time pairing link: scan it with the phone camera and the browser is signed in for 30 days — no URL or password typing.
- Prints the local URL, LAN URL, Tailscale URL (when available), username, password, and the pairing link as a fallback.

## Why reuse the running server

Two opencode servers can share one database but not one event stream. A prompt
sent through one is never broadcast to clients of the other, so the phone looks
frozen until it reconnects even though the history is there.

`/remote` therefore bridges the managed service to `0.0.0.0:4096` whenever it
is up, so the TUI, web UI and phone share one process. The port is read from
opencode's `service.json` on Windows (falling back to `opencode service status`
and `OPENCODE_SERVICE_PORT`, default `49374` on Linux/macOS). Only submitted
prompts and output are shared; an unsent draft stays on the device where it was
typed.

## Install (Linux / macOS)

```bash
mkdir -p ~/.local/bin ~/.config/opencode/commands
install -m 755 command/remote.sh ~/.local/bin/opencode-remote
cp command/remote.md command/remote-pair.md command/remote-close.md ~/.config/opencode/commands/
```

Make sure `~/.local/bin` is in `PATH`. OpenCode reloads command files automatically, so no restart is needed.

## Install (Windows)

```powershell
$cfg = Join-Path $env:USERPROFILE '.config\opencode'
New-Item -ItemType Directory -Force -Path (Join-Path $cfg 'commands'), (Join-Path $cfg 'bin') | Out-Null
Copy-Item -LiteralPath .\command\remote-windows.md -Destination (Join-Path $cfg 'commands\remote.md') -Force
Copy-Item -LiteralPath .\command\remote-windows.ps1 -Destination (Join-Path $cfg 'bin\opencode-remote.ps1') -Force
```

Then restart opencode (or start a new session) and run `/remote`. On Windows the
helper lives at `~/.config/opencode/bin/opencode-remote.ps1` and accepts
`start` (default), `pair`, `stop`, and `status`.

## Phone app (auto-discovery)

`android/` is a small companion APK. The server advertises `_opencode._tcp` over
mDNS and the app lists every opencode server on the Wi-Fi, then connects with one
tap and signs in automatically (it redeems a `/api/pair` code, so no password
typing). Saved addresses — including Tailscale `100.x` IPs and `.ts.net` names —
stay pinned in the list with an online/offline state and connect with one tap
even when mDNS can't see them. When it discovers the server, it also reads the
`tailscale=` TXT record and pins that address automatically.

- Build/install instructions and the MIUI workaround: [`android/README.md`](android/README.md)
- Requires `avahi` on the PC (`avahi-publish`); without it everything else still
  works, the phone just won't auto-detect the server.
- Prebuilt debug APK after building: `android/app/build/outputs/apk/debug/app-debug.apk`

## Hosting indicator (TUI)

`plugins/streaming-status/` adds a live badge to the top of the right sidebar:
green **● Streaming session** while the remote bridge is up, dim **○ Remote off**
when it is not. When a client is connected it names the source — `· Tailscale`,
`· tailnet`, `· LAN`, or `· remote`.

Install it as a local TUI plugin:

```bash
mkdir -p ~/.config/opencode/plugins/streaming-status
cp plugins/streaming-status/tui.tsx ~/.config/opencode/plugins/streaming-status/
```

Add the directory to `~/.config/opencode/cli.json` (absolute path):

```json
{
  "plugins": ["/home/you/.config/opencode/plugins/streaming-status"]
}
```

OpenCode reloads it automatically. If your bridge uses a non-default port, use
the object form:

```json
{
  "plugins": [
    {
      "package": "/home/you/.config/opencode/plugins/streaming-status",
      "options": { "remotePort": 4096 }
    }
  ]
}
```

## Usage notes

- **Phones:** easiest is the QR code `/remote` opens (or `opencode-remote pair --open`). It encodes a one-time `/auth/connect/<code>` link that expires in 5 minutes and signs that browser in for 30 days. `opencode-remote pair` prints a fresh link/QR without restarting the server; on Windows `opencode-remote.ps1 pair` prints the link without generating a QR image.
- The LAN URL only works while both devices are on the same network. For access from anywhere, expose the port through a tunnel/VPN or use a build with native `opencode pair --remote`.
- The helper takes `start` (default), `pair`, `stop` and `status`. `start` is idempotent: when already hosting it only reports status and leaves mDNS alone. `start --pair` forces a new QR, `start --no-open` skips opening the window.
- Slash commands: `/remote` starts or reports; `/remote-pair` prints a fresh QR/link; `/remote-close` stops the bridge and closes remote clients. If the bridge is a systemd unit it is disabled too, so it stays off across reboots; `/remote` re-enables it. Local opencode keeps running.
- State (password, pid, log, QR) lives in `$XDG_RUNTIME_DIR/opencode-remote/` (or `/tmp/opencode-remote/` on macOS), and in `%TEMP%\opencode-remote\` on Windows. The password itself is kept in `~/.config/opencode/remote-password` (mode 600).
- To use a fixed password, set `OPENCODE_SERVER_PASSWORD` before starting the server.
- To change the port, set `OPENCODE_REMOTE_PORT`.
- To bridge a different background service port, set `OPENCODE_SERVICE_PORT` (default `49374` on Linux/macOS; Windows discovers the port from opencode's service state). Set `OPENCODE_REMOTE_STANDALONE=1` to force a separate server (the old behaviour).
- Bridge mode needs `socat` on Linux/macOS (`sudo dnf install socat`, `sudo apt install socat`, or `brew install socat`); Windows needs no extra dependency (it uses built-in PowerShell/.NET sockets). On Windows, re-running `/remote` also replaces an older standalone `opencode serve --port 4096` process with the bridge so the TUI and phone share one event stream.
- The pairing link is a bearer credential for 30 days; anyone who sees the QR can control opencode. Keep it on your own network.
- If the phone can't connect, allow TCP 4096 through the firewall, e.g. on Fedora:
  `sudo firewall-cmd --add-port=4096/tcp`
