import { Plugin } from "@opencode/plugin/tui"
import { createSignal } from "solid-js"

/**
 * Shows whether this machine is hosting the session over /remote.
 * It probes the LAN bridge (default 127.0.0.1:4096) and renders a badge
 * at the top of the right sidebar.
 */
const INTERVAL = 2500
const GREEN = "#22c55e"
const DIM = "#6b7280"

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

export default Plugin.define({
  id: "streaming-status",
  setup(context) {
    const port = Number(context.options?.port ?? 4096)
    const [on, setOn] = createSignal(false)
    let timer: ReturnType<typeof setTimeout> | undefined
    let stopped = false

    const tick = async () => {
      const next = await hosting(port)
      if (stopped) return
      setOn(next)
      timer = setTimeout(tick, INTERVAL)
    }
    void tick()

    context.ui.slot({
      prepend: "sidebar.content",
      render: () => (
        <text fg={on() ? GREEN : DIM}>
          {on() ? "● Streaming session" : "○ Remote off"}
        </text>
      ),
    })

    return () => {
      stopped = true
      if (timer) clearTimeout(timer)
    }
  },
})
