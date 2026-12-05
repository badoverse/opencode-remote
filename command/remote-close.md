---
description: Stop exposing opencode on the LAN/tailnet and close remote clients
agent: build
---

The helper already ran and printed its details below:

!`bash "$HOME/.local/bin/opencode-remote" stop`

Report back briefly:
- That remote access is closed: port 4096 is no longer listening, so phones and other devices cannot connect.
- If the LAN bridge is a systemd unit, it is **disabled** too, so it will not come back after a reboot. `/remote` re-enables it.
- Local opencode, this TUI, and the session keep running; only the LAN bridge and mDNS advertisement are gone.
- Paired devices keep their 30-day sign-in, so running `/remote` again restores access without re-pairing.
- If the output says the port is still in use but not by the script, report what it printed and which process owns 4096.
