---
description: Start opencode's web server on your LAN and print a URL to control it from another device
agent: build
---

Start LAN access with this helper and use its output:

!`bash "$HOME/.local/bin/opencode-remote"`

Report the Local URL, LAN URL, username, and password back to the user in a short summary. If the output above is empty or shows an error, run `bash "$HOME/.local/bin/opencode-remote"` yourself with the bash tool and report what it prints (for an error, check `$XDG_RUNTIME_DIR/opencode-remote/server.log` or `/tmp/opencode-remote/server.log`).

Then remind the user:
- The LAN URL only works while both devices are on the same network. For access from anywhere, expose the port through a tunnel/VPN.
- To stop the server later, run `opencode-remote stop`.
- To use a fixed password next time, export `OPENCODE_SERVER_PASSWORD` before starting it.
