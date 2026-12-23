---
description: Expose opencode on your LAN (reusing the running server) and print a URL to control it from another device
agent: build
---

> Windows only. Copy this file to `remote.md` on Windows and copy `remote-windows.ps1` to `~/.config/opencode/bin/opencode-remote.ps1` (see README).

Run exactly this PowerShell command with the bash tool (do not modify it), then report the printed URLs, username, and password back to the user in a short summary. It bridges the same opencode background service the TUI is already using, so prompts and streaming updates are shared live between the PC and the phone instead of one side looking frozen. It launches the bridge fully detached (hidden, with output redirected) so it does not hold this shell's pipe, and it picks the real LAN adapter instead of a virtual switch:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File "$env:USERPROFILE\.config\opencode\bin\opencode-remote.ps1"
```

Report back briefly:
- The Local URL, LAN URL, username, and password.
- Whether the output says `Mode: bridged to running opencode service` (PC and phone share one session stream) or `Mode: standalone opencode server` (no background service was found).
- If it says `Already hosting.`, nothing was restarted.
- If it says it replaced the old standalone server, the previous split-brain server was stopped and replaced by a bridge.

Notes to convey:
- The LAN URL only works while both devices are on the same network. For access from anywhere, the user must expose the port through a tunnel/VPN or upgrade to a build that has its native `opencode pair --remote`.
- To get a fresh one-time phone link, run the helper with `pair`:
  `powershell -NoProfile -ExecutionPolicy Bypass -File "$env:USERPROFILE\.config\opencode\bin\opencode-remote.ps1" pair`
- To stop the remote bridge later (without killing local opencode), run:
  `powershell -NoProfile -ExecutionPolicy Bypass -File "$env:USERPROFILE\.config\opencode\bin\opencode-remote.ps1" stop`
- To use a fixed password in standalone mode, set `$env:OPENCODE_SERVER_PASSWORD` before starting the helper.
- If the helper is missing, tell the user to copy `command\remote-windows.ps1` to `~/.config/opencode/bin/opencode-remote.ps1` or rerun the README install steps.
