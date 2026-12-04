---
description: Expose opencode on your LAN (reusing the running server) and print a URL to control it from another device
agent: build
---

The helper already ran and printed its details below:

!`bash "$HOME/.local/bin/opencode-remote"`

Report back briefly:
- The LAN URL, username and password (as a fallback).
- If the output says "Already hosting", nothing was restarted and no QR was generated on purpose. Tell the user they are already hosting, and to run `/remote-pair` (or `opencode-remote pair`) if they need a fresh QR/link.
- Otherwise a QR code window should have opened: scan it with the phone camera to sign in for 30 days, no URL or password typing. There is also a "Phone link" in the output that does the same thing but can only be used once and expires in 5 minutes.
- If the output shows an error, run `bash "$HOME/.local/bin/opencode-remote"` yourself and report what it prints (check `$XDG_RUNTIME_DIR/opencode-remote/server.log` or `/tmp/opencode-remote/server.log` for errors).
- If no QR window appeared but a link was printed, open the "QR image" path from the output with `xdg-open`.

Then remind the user:
- The LAN URL only works while both devices are on the same network. For access from anywhere, expose the port through a tunnel/VPN.
- The server is advertised on the Wi-Fi as `_opencode._tcp`, so the companion APK (`android/` in this repo) lists it automatically — no address typing.
- To get a new QR/link later, run `/remote-pair` (or `opencode-remote pair`). Re-running `/remote` while already hosting is a no-op.
- To stop the server, run `opencode-remote stop`.
- The password is saved in `~/.config/opencode/remote-password` and reused on future starts, so a saved login keeps working.
