# opencode `/remote` command

A custom opencode command that starts opencode's web server bound to `0.0.0.0` so you can control it from a phone or another computer on your LAN.

## What it does

Running `/remote` in opencode:

- Launches `opencode serve --hostname 0.0.0.0 --port 4096` fully detached (via WMI), so it does not hold the shell open.
- Picks the real LAN adapter (skips WSL/Docker/Hyper-V virtual switches).
- Generates a random server password (or reuses one if a server is already listening on port 4096).
- Prints the local URL, LAN URL, username, and password.

## Install

Copy `command/remote.md` into your opencode commands folder:

```powershell
$dest = Join-Path $env:USERPROFILE '.config\opencode\command'
New-Item -ItemType Directory -Force -Path $dest | Out-Null
Copy-Item -LiteralPath .\command\remote.md -Destination $dest -Force
```

Then restart opencode (or start a new session) and run `/remote`.

## Usage notes

- The LAN URL only works while both devices are on the same network. For access from anywhere, expose the port through a tunnel/VPN or use a build with native `opencode pair --remote`.
- To use a fixed password, set `$env:OPENCODE_SERVER_PASSWORD` before starting the server.
- To stop the server later, run `Get-Process opencode | Stop-Process`.
- If the phone can't connect, allow the port through Windows Firewall (admin PowerShell):

  ```powershell
  New-NetFirewallRule -DisplayName "opencode 4096" -Direction Inbound -Protocol TCP -LocalPort 4096 -Action Allow
  ```
