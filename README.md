# opencode `/remote` command

A custom opencode command that starts opencode's web server bound to `0.0.0.0` so you can control it from a phone or another computer on your LAN.

## What it does

Running `/remote` in opencode:

- Launches `opencode serve --hostname 0.0.0.0 --port 4096` fully detached, so it does not hold the shell open.
- Picks the real LAN adapter (skips Docker/virtual/tunnel interfaces).
- Generates a random server password (or reuses the one from the already running server).
- Prints the local URL, LAN URL, username, and password.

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

## Usage notes

- The LAN URL only works while both devices are on the same network. For access from anywhere, expose the port through a tunnel/VPN or use a build with native `opencode pair --remote`.
- The helper also takes `start` (default), `stop` and `status`: `opencode-remote stop`.
- State (password, pid, log) lives in `$XDG_RUNTIME_DIR/opencode-remote/` (or `/tmp/opencode-remote/` on macOS).
- To use a fixed password, set `OPENCODE_SERVER_PASSWORD` before starting the server.
- To change the port, set `OPENCODE_REMOTE_PORT`.
- If the phone can't connect, allow TCP 4096 through the firewall, e.g. on Fedora:
  `sudo firewall-cmd --add-port=4096/tcp`
