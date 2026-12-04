---
description: Print a fresh QR/link for the already-running opencode remote server
agent: build
---

The helper already ran and printed its details below:

!`bash "$HOME/.local/bin/opencode-remote" pair --open`

Report back briefly:
- The phone link, and that a QR window should have opened. The link is single use, valid 5 minutes, and signs the device in for 30 days.
- If the output shows an error or no "Phone link", run `bash "$HOME/.local/bin/opencode-remote" pair` yourself and report what it prints.
- If no QR window appeared, open the "QR image" path with `xdg-open`.
- The server password is still the fallback if the QR cannot be used.

Remind the user: the link is a bearer credential for 30 days, so keep the QR off shared screens.
