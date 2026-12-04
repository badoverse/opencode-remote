import { Plugin } from "@opencode/plugin/tui"
import { createSignal } from "solid-js"
import { execFile } from "node:child_process"
import { networkInterfaces } from "node:os"

/**
 * Shows whether this machine is hosting the session over /remote, and where
 * the connected client comes from (Tailscale, another tailnet, LAN, remote).
 * Renders at the top of the right sidebar.
 */
const INTERVAL = 2500
const GREEN = "#22c55e"
const DIM = "#6b7280"

function run(cmd: string, args: string[]): Promise<string> {
  return new Promise((resolve) => {
    execFile(cmd, args, { timeout: 1500 }, (error, stdout) => {
      resolve(error ? "" : stdout)
    })
  })
}

async function hosting(port: number): Promise<boolean> {
  const controller = new AbortController()
  const timeout = setTimeout(() => controller.abort(), 1200)
  try {
    // 401 is expected here: it proves an OpenCode API is behind the bridge.
    const res = await fetch(`http://127.0.0.1:${port}/api/info`, {
      signal: controller.signal,
    })
    return res.status === 200 || res.status === 401
  } catch {
    return false
  } finally {
    clearTimeout(timeout)
  }
}

/** Established clients of the LAN bridge, as bare IPs. */
async function clients(port: number): Promise<string[]> {
  const out = await run("ss", ["-Htn", "state", "established", `( sport = :${port} )`])
  return out
    .split("\n")
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => line.split(/\s+/)[3] ?? "")
    .map((addr) =>
      addr.includes("]:") ? addr.slice(1, addr.indexOf("]")) : addr.replace(/:\d+$/, ""),
    )
    .filter(Boolean)
}

async function tailscaleAddresses(): Promise<Set<string>> {
  const out = await run("tailscale", ["status", "--json"])
  const set = new Set<string>()
  if (!out) return set
  try {
    const data = JSON.parse(out)
    for (const peer of Object.values(data.Peer ?? {})) {
      for (const ip of peer.TailscaleIPs ?? []) set.add(String(ip).replace(/\/.*$/, ""))
    }
  } catch {
    // Not on Tailscale, or the CLI is unavailable.
  }
  return set
}

function localLanPrefixes(): Set<string> {
  const prefixes = new Set<string>()
  for (const infos of Object.values(networkInterfaces())) {
    for (const info of infos ?? []) {
      if (info.family !== "IPv4" || info.internal) continue
      if (info.address.startsWith("100.")) continue // tailnet, not LAN
      prefixes.add(info.address.split(".").slice(0, 3).join("."))
    }
  }
  return prefixes
}

function privateAddress(ip: string): boolean {
  const p = ip.split(".").map(Number)
  if (p.length !== 4 || p.some((n) => Number.isNaN(n))) return false
  if (p[0] === 10) return true
  if (p[0] === 172 && p[1] >= 16 && p[1] <= 31) return true
  if (p[0] === 192 && p[1] === 168) return true
  if (p[0] === 100 && p[1] >= 64 && p[1] <= 127) return true
  return false
}

async function source(port: number): Promise<string> {
  const peers = await clients(port)
  if (peers.length === 0) return ""
  const tailscale = await tailscaleAddresses()
  if (peers.some((ip) => tailscale.has(ip))) return "Tailscale"
  const lan = localLanPrefixes()
  if (peers.some((ip) => lan.has(ip.split(".").slice(0, 3).join(".")))) return "LAN"
  if (peers.some(privateAddress)) return "tailnet"
  return "remote"
}

export default Plugin.define({
  id: "streaming-status",
  setup(context) {
    const port = Number(context.options?.port ?? 4096)
    const [on, setOn] = createSignal(false)
    const [via, setVia] = createSignal("")
    let timer: ReturnType<typeof setTimeout> | undefined
    let stopped = false

    const tick = async () => {
      let up = false
      let from = ""
      try {
        up = await hosting(port)
        if (up) from = await source(port)
      } catch {
        up = false
        from = ""
      }
      if (stopped) return
      setOn(up)
      setVia(from)
      timer = setTimeout(tick, INTERVAL)
    }
    void tick()

    context.ui.slot({
      prepend: "sidebar.content",
      render: () => (
        <text fg={on() ? GREEN : DIM}>
          {on()
            ? via()
              ? `● Streaming session · ${via()}`
              : "● Streaming session"
            : "○ Remote off"}
        </text>
      ),
    })

    return () => {
      stopped = true
      if (timer) clearTimeout(timer)
    }
  },
})
