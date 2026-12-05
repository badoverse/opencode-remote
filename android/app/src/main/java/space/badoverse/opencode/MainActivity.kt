package space.badoverse.opencode

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL

class MainActivity : Activity() {

    private data class Server(
        val name: String,
        val host: String,
        val port: Int,
        val saved: Boolean = false,
        /** Seen over mDNS during the current scan. */
        val discovered: Boolean = false,
        /** The mDNS service name, kept separately because saved servers can be renamed. */
        val serviceName: String? = null,
        val reachable: Boolean? = null,
    )

    private val serviceType = "_opencode._tcp."
    private lateinit var nsd: NsdManager
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var p: Palette

    private val servers = LinkedHashMap<String, Server>()
    private val resolving = HashSet<String>()
    private val resolveAttempts = HashMap<String, Int>()

    private lateinit var listContainer: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var statusSpinner: ProgressBar
    private lateinit var statusDot: View

    private var discovering = false
    private var discoveryError: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val recheck = object : Runnable {
        override fun run() {
            checkReachable()
            handler.postDelayed(this, RECHECK_MS)
        }
    }

    private val multicastLock: WifiManager.MulticastLock by lazy {
        (getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("opencode-mdns")
            .apply { setReferenceCounted(false) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = getSharedPreferences("opencode", Context.MODE_PRIVATE)
        val dark = Look.isDark(this, prefs)
        setTheme(if (dark) R.style.AppTheme else R.style.AppTheme_Light)
        super.onCreate(savedInstanceState)
        p = Look.palette(dark)
        nsd = getSystemService(Context.NSD_SERVICE) as NsdManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.bg)
        }
        root.addView(buildHeader())

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        content.addView(buildStatusRow())
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listContainer)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        bottom.addView(
            primaryButton("+  " + getString(R.string.add_server), p) { addServerDialog() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        root.addView(bottom)

        setContentView(root)
        Look.edgeToEdge(this, root, p)
        loadSaved()
        handleIntent(intent)
    }

    private fun buildHeader(): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(8), dp(10))
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher)
            contentDescription = null
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })

        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label(getString(R.string.app_name), 21f, p.text, bold = true))
        titles.addView(label(getString(R.string.tagline), 13f, p.muted).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        header.addView(iconButton(R.drawable.ic_refresh, getString(R.string.rescan), p) {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            it.animate().rotationBy(360f).setDuration(500).start()
            restartDiscovery()
        })
        header.addView(iconButton(
            if (p.dark) R.drawable.ic_sun else R.drawable.ic_moon,
            getString(if (p.dark) R.string.theme_light else R.string.theme_dark),
            p,
        ) {
            prefs.edit().putBoolean(Look.PREF_DARK, !p.dark).apply()
            recreate()
        })
        header.addView(iconButton(R.drawable.ic_more, getString(R.string.more), p) { showMainMenu(it) })
        return header
    }

    private fun buildStatusRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(p.surface, dp(12).toFloat(), p.border)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val indicator = FrameLayout(this)
        statusSpinner = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = ColorStateList.valueOf(p.accent)
        }
        indicator.addView(statusSpinner, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
        statusDot = View(this).apply { background = oval(p.success) }
        indicator.addView(statusDot, FrameLayout.LayoutParams(dp(8), dp(8), Gravity.CENTER))
        row.addView(indicator, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(10) })
        statusText = label(getString(R.string.searching), 14f, p.text)
        row.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Supports opencode-remote://connect?host=192.168.0.119&port=4096 deep links. */
    private fun handleIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "opencode-remote" || data.host != "connect") return
        val host = data.getQueryParameter("host") ?: return
        val port = data.getQueryParameter("port")?.toIntOrNull() ?: 4096
        saveServer(host, port)
        connectFlow(servers[key(host, port)] ?: Server(host, host, port, saved = true))
    }

    override fun onResume() {
        super.onResume()
        if (!multicastLock.isHeld) multicastLock.acquire()
        startDiscovery()
        handler.post(recheck)
    }

    override fun onPause() {
        handler.removeCallbacks(recheck)
        stopDiscovery()
        if (multicastLock.isHeld) multicastLock.release()
        super.onPause()
    }

    // ---------------------------------------------------------------- discovery

    private fun startDiscovery() {
        if (discovering) return
        try {
            discoveryError = null
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            discovering = true
        } catch (e: Exception) {
            discovering = false
            discoveryError = e.message ?: "unknown"
        }
        updateStatus()
    }

    private fun stopDiscovery() {
        if (!discovering) return
        discovering = false
        try {
            nsd.stopServiceDiscovery(discoveryListener)
        } catch (_: Exception) {
        }
    }

    private fun restartDiscovery() {
        stopDiscovery()
        val keys = servers.keys.toList()
        keys.forEach { k ->
            val s = servers[k] ?: return@forEach
            if (!s.saved) servers.remove(k)
            else if (s.discovered) servers[k] = s.copy(discovered = false)
        }
        refresh()
        updateStatus()
        // NsdManager needs a short moment after stopDiscovery.
        handler.postDelayed({ startDiscovery() }, 400)
        checkReachable()
    }

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            runOnUiThread { updateStatus() }
        }

        override fun onServiceFound(info: NsdServiceInfo) {
            resolve(info)
        }

        override fun onServiceLost(info: NsdServiceInfo) {
            resolving.remove(info.serviceName)
            runOnUiThread {
                var changed = false
                servers.entries.toList().forEach { (k, s) ->
                    if (!s.discovered || s.serviceName != info.serviceName) return@forEach
                    if (s.saved) servers[k] = s.copy(discovered = false) else servers.remove(k)
                    changed = true
                }
                if (changed) {
                    refresh()
                    updateStatus()
                }
            }
        }

        override fun onDiscoveryStopped(serviceType: String) {}

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            discovering = false
            runOnUiThread {
                discoveryError = "code $errorCode"
                updateStatus()
            }
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            discovering = false
        }
    }

    private fun resolve(info: NsdServiceInfo) {
        if (!resolving.add(info.serviceName)) return
        @Suppress("DEPRECATION")
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    // Transient resolution failures are common right after discovery starts.
                    val attempts = (resolveAttempts[serviceInfo.serviceName] ?: 0) + 1
                    resolveAttempts[serviceInfo.serviceName] = attempts
                    resolving.remove(serviceInfo.serviceName)
                    if (attempts < 3) {
                        handler.postDelayed({ resolve(serviceInfo) }, 800L * attempts)
                    }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    resolving.remove(serviceInfo.serviceName)
                    resolveAttempts.remove(serviceInfo.serviceName)
                    val host = bestAddress(serviceInfo) ?: return
                    val port = if (serviceInfo.port > 0) serviceInfo.port else 4096
                    val tailscale = serviceInfo.attributes?.get("tailscale")
                        ?.toString(Charsets.UTF_8)?.trim()
                    runOnUiThread {
                        val k = key(host, port)
                        val existing = servers[k]
                        // Keep a saved entry's flag and custom name; mark it as seen nearby.
                        servers[k] = Server(
                            name = existing?.takeIf { it.saved }?.name ?: serviceInfo.serviceName,
                            host = host,
                            port = port,
                            saved = existing?.saved ?: false,
                            discovered = true,
                            serviceName = serviceInfo.serviceName,
                            reachable = true,
                        )
                        if (tailscale != null && IPV4.matches(tailscale) && servers[key(tailscale, port)] == null) {
                            // Pin the Tailscale address so it stays available off-LAN.
                            saveServer(tailscale, port, getString(R.string.tailscale_server))
                        }
                        refresh()
                        updateStatus()
                    }
                }
            })
        } catch (e: Exception) {
            resolving.remove(info.serviceName)
        }
    }

    /** Prefer the IP the server put in its TXT record: it skips docker/vpn interfaces. */
    private fun bestAddress(info: NsdServiceInfo): String? {
        val txtIp = info.attributes?.get("ip")?.toString(Charsets.UTF_8)?.trim()
        if (txtIp != null && IPV4.matches(txtIp)) return txtIp

        val addresses: List<InetAddress> =
            if (Build.VERSION.SDK_INT >= 34) info.hostAddresses
            else listOfNotNull(info.host)
        return addresses
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
    }

    private fun onWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun updateStatus() {
        val nearby = servers.values.count { it.discovered }
        val error = discoveryError
        var spinning = false
        var dotColor = p.success
        statusText.text = when {
            nearby > 0 -> resources.getQuantityString(R.plurals.found_nearby, nearby, nearby)
            error != null -> {
                dotColor = p.danger
                getString(R.string.discovery_failed, error)
            }
            !onWifi() -> {
                dotColor = p.muted
                getString(R.string.not_on_wifi)
            }
            else -> {
                spinning = true
                getString(R.string.searching)
            }
        }
        statusSpinner.visibility = if (spinning) View.VISIBLE else View.GONE
        statusDot.visibility = if (spinning) View.GONE else View.VISIBLE
        statusDot.background = oval(dotColor)
    }

    // ---------------------------------------------------------------- list

    private enum class Kind { NEARBY, TAILSCALE, SAVED }

    private fun kindOf(s: Server) = when {
        s.discovered -> Kind.NEARBY
        isTailscale(s.host) -> Kind.TAILSCALE
        else -> Kind.SAVED
    }

    private fun refresh() {
        listContainer.removeAllViews()
        val nearby = servers.values.filter { it.discovered }
        val saved = servers.values.filter { it.saved && !it.discovered }
            .sortedWith(compareBy<Server> { it.reachable != true }.thenBy { it.name.lowercase() })

        if (nearby.isEmpty() && saved.isEmpty()) {
            listContainer.addView(emptyState())
            return
        }
        if (nearby.isNotEmpty()) {
            listContainer.addView(sectionLabel(getString(R.string.section_nearby), p))
            nearby.forEach { addCard(it) }
        }
        if (saved.isNotEmpty()) {
            listContainer.addView(sectionLabel(getString(R.string.section_saved), p))
            saved.forEach { addCard(it) }
        }
        listContainer.addView(label(getString(R.string.long_press_hint), 12f, p.muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(16), dp(8), 0)
        })
    }

    private fun addCard(s: Server) {
        listContainer.addView(
            serverCard(s),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            },
        )
    }

    private fun serverCard(s: Server): View {
        val radius = dp(18).toFloat()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = withRipple(rounded(p.surface, radius, p.border), p.ripple, radius)
            setPadding(dp(14), dp(14), dp(4), dp(14))
            isClickable = true
            isFocusable = true
            contentDescription = "${s.name}, ${s.host}:${s.port}"
            setOnClickListener { connectFlow(s) }
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showServerMenu(it, s)
                true
            }
        }

        val kind = kindOf(s)
        val tone = when (kind) {
            Kind.NEARBY -> p.success
            Kind.TAILSCALE, Kind.SAVED -> p.accent
        }
        val badge = FrameLayout(this).apply { background = oval(tone.alpha(0.16f)) }
        badge.addView(ImageView(this).apply {
            setImageResource(
                when (kind) {
                    Kind.NEARBY -> R.drawable.ic_wifi
                    Kind.TAILSCALE -> R.drawable.ic_lock
                    Kind.SAVED -> R.drawable.ic_computer
                }
            )
            imageTintList = ColorStateList.valueOf(tone)
        }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        card.addView(badge, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) })

        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(s.name, 16f, p.text, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        texts.addView(label("${s.host}:${s.port}", 13f, p.muted).apply {
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(2), 0, dp(6))
        })
        texts.addView(statusChip(s, kind))
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        card.addView(iconButton(R.drawable.ic_more, getString(R.string.more), p, p.muted) { showServerMenu(it, s) })
        if (s.reachable == false) card.alpha = 0.72f
        return card
    }

    private fun statusChip(s: Server, kind: Kind): View {
        val (text, color) = when {
            s.reachable == false -> getString(R.string.status_offline) to p.danger
            kind == Kind.NEARBY -> getString(R.string.status_nearby) to p.success
            s.reachable == true -> getString(R.string.status_online) to p.success
            else -> getString(R.string.status_checking) to p.muted
        }
        val parts = ArrayList<String>()
        if (kind == Kind.TAILSCALE && s.name != getString(R.string.tailscale_server)) parts.add(getString(R.string.tailscale_server))
        if (kind == Kind.NEARBY && s.saved) parts.add(getString(R.string.section_saved))
        parts.add(text)

        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chip.addView(View(this).apply { background = oval(color) }, LinearLayout.LayoutParams(dp(7), dp(7)).apply {
            marginEnd = dp(6)
        })
        chip.addView(label(parts.joinToString(" · "), 12f, color, bold = true))
        return chip
    }

    private fun emptyState(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(p.surface, dp(20).toFloat(), p.border)
            setPadding(dp(24), dp(28), dp(24), dp(20))
        }
        val badge = FrameLayout(this).apply { background = oval(p.accent.alpha(0.14f)) }
        badge.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_computer)
            imageTintList = ColorStateList.valueOf(p.accent)
        }, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        box.addView(badge, LinearLayout.LayoutParams(dp(64), dp(64)))
        box.addView(label(getString(R.string.empty_title), 18f, p.text, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(6))
        })
        box.addView(label(getString(R.string.empty_body), 14f, p.muted).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
        })
        box.addView(textButton(getString(R.string.empty_action), p) { addServerDialog() }.apply {
            setPadding(dp(16), dp(12), dp(16), dp(4))
        })
        return FrameLayout(this).apply {
            setPadding(0, dp(16), 0, 0)
            addView(box)
        }
    }

    // ---------------------------------------------------------------- menus

    private fun showMainMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, getString(R.string.help))
            menu.add(0, 2, 1, getString(R.string.sign_out))
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> sheet(p, getString(R.string.help), getString(R.string.help_body),
                        positive = getString(R.string.got_it), negative = null) { true }
                    2 -> signOut()
                }
                true
            }
            show()
        }
    }

    private fun showServerMenu(anchor: View, s: Server) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, getString(R.string.connect))
            if (s.saved) menu.add(0, 2, 1, getString(R.string.rename))
            if (!s.saved) menu.add(0, 3, 2, getString(R.string.save_server))
            menu.add(0, 4, 3, getString(R.string.copy_address))
            if (s.saved) menu.add(0, 5, 4, getString(R.string.remove))
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> connectFlow(s)
                    2 -> renameDialog(s)
                    3 -> saveServer(s.host, s.port, s.name)
                    4 -> {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("address", "${s.host}:${s.port}"))
                        if (Build.VERSION.SDK_INT < 33) toast(getString(R.string.copied))
                    }
                    5 -> confirmRemove(s)
                }
                true
            }
            show()
        }
    }

    // ---------------------------------------------------------------- connecting

    private fun connect(server: Server, password: String, requirePassword: Boolean, remember: Boolean) {
        val intent = Intent(this, WebActivity::class.java).apply {
            putExtra("host", server.host)
            putExtra("port", server.port)
            putExtra("name", server.name)
            putExtra("password", password)
            putExtra("requirePassword", requirePassword)
            putExtra("remember", remember)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_CONNECT)
    }

    private fun connectFlow(server: Server) {
        if (isTailscale(server.host)) {
            // Tailscale: use the saved password so it stays one tap.
            val saved = prefs.getString("password", "") ?: ""
            if (saved.isNotEmpty()) {
                connect(server, saved, requirePassword = false, remember = false)
            } else {
                promptPassword(server, save = true, requirePassword = false)
            }
            return
        }
        // LAN: reuse a remembered password for a week, otherwise ask.
        val saved = prefs.getString(lanPasswordKey(server), "") ?: ""
        val at = prefs.getLong(lanAuthKey(server), 0L)
        if (saved.isNotEmpty() && System.currentTimeMillis() - at < WEEK_MS) {
            connect(server, saved, requirePassword = true, remember = true)
        } else {
            promptPassword(server, save = false, requirePassword = true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CONNECT || resultCode != WebActivity.RESULT_WRONG_PASSWORD || data == null) return
        val host = data.getStringExtra("host") ?: return
        val port = data.getIntExtra("port", 4096)
        val server = servers[key(host, port)] ?: Server(data.getStringExtra("name") ?: host, host, port)
        val tailscale = isTailscale(host)
        if (tailscale) prefs.edit().remove("password").apply()
        promptPassword(server, save = tailscale, requirePassword = !tailscale, error = getString(R.string.wrong_password))
    }

    private fun promptPassword(server: Server, save: Boolean, requirePassword: Boolean, error: String? = null) {
        val (field, input) = passwordField(getString(R.string.password), p)
        val rememberBox = CheckBox(this).apply {
            text = getString(R.string.remember_week)
            setTextColor(p.text)
            buttonTintList = ColorStateList.valueOf(p.accent)
            isChecked = true
            setPadding(dp(6), 0, 0, 0)
        }
        val errorText = label(error ?: "", 13f, p.danger).apply {
            visibility = if (error == null) View.GONE else View.VISIBLE
            setPadding(dp(4), dp(8), 0, 0)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(field)
            addView(errorText)
            if (requirePassword) {
                addView(rememberBox, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) })
            }
        }
        val submit: () -> Boolean = submit@{
            val entered = input.text.toString().trim()
            if (entered.isEmpty()) {
                errorText.text = getString(R.string.password_required)
                errorText.visibility = View.VISIBLE
                return@submit false
            }
            if (save) prefs.edit().putString("password", entered).apply()
            connect(server, entered, requirePassword, rememberBox.isChecked)
            true
        }
        val dialog = sheet(
            p,
            title = server.name,
            message = getString(R.string.password_message, "${server.host}:${server.port}"),
            content = content,
            positive = getString(R.string.connect),
            onPositive = submit,
        )
        input.imeOptions = EditorInfo.IME_ACTION_GO
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO && submit()) dialog.dismiss()
            true
        }
        showKeyboard(dialog, input)
    }

    private fun lanPasswordKey(server: Server) = "lan_password_${server.host}:${server.port}"
    private fun lanAuthKey(server: Server) = "lan_auth_${server.host}:${server.port}"

    // ---------------------------------------------------------------- dialogs

    private fun addServerDialog() {
        val address = inputField(getString(R.string.address_hint), p, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).apply {
            typeface = Typeface.MONOSPACE
        }
        val name = inputField(getString(R.string.name_hint), p, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val errorText = label("", 13f, p.danger).apply {
            visibility = View.GONE
            setPadding(dp(4), dp(8), 0, 0)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(address)
            addView(errorText)
            addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            })
        }
        val dialog = sheet(
            p,
            title = getString(R.string.add_server),
            message = getString(R.string.add_message),
            content = content,
            positive = getString(R.string.connect),
        ) {
            val parsed = parseAddress(address.text.toString())
            if (parsed == null) {
                errorText.text = getString(
                    if (address.text.isBlank()) R.string.manual_empty else R.string.manual_invalid
                )
                errorText.visibility = View.VISIBLE
                return@sheet false
            }
            val (host, port) = parsed
            saveServer(host, port, name.text.toString().trim().ifEmpty { null })
            connectFlow(servers[key(host, port)] ?: Server(host, host, port, saved = true))
            true
        }
        showKeyboard(dialog, address)
    }

    private fun parseAddress(input: String): kotlin.Pair<String, Int>? {
        var raw = input.trim()
        if (raw.isEmpty()) return null
        if (!raw.startsWith("http://") && !raw.startsWith("https://")) raw = "http://$raw"
        val uri = android.net.Uri.parse(raw)
        val host = uri.host
        if (host.isNullOrEmpty() || host.contains(' ')) return null
        val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 4096
        return host to port
    }

    private fun renameDialog(s: Server) {
        val input = inputField(getString(R.string.name_hint), p, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply {
            setText(s.name)
            setSelection(text.length)
        }
        val dialog = sheet(
            p,
            title = getString(R.string.rename),
            message = "${s.host}:${s.port}",
            content = input,
            positive = getString(R.string.save),
        ) {
            val name = input.text.toString().trim()
            saveServer(s.host, s.port, name.ifEmpty { defaultName(s.host) })
            true
        }
        showKeyboard(dialog, input)
    }

    private fun confirmRemove(s: Server) {
        sheet(
            p,
            title = getString(R.string.remove_saved),
            message = getString(R.string.remove_body, s.name),
            positive = getString(R.string.remove),
            danger = true,
        ) {
            removeSaved(s)
            true
        }
    }

    private fun signOut() {
        sheet(
            p,
            title = getString(R.string.sign_out),
            message = getString(R.string.sign_out_confirm),
            positive = getString(R.string.sign_out),
            danger = true,
        ) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            val editor = prefs.edit().remove("password")
            prefs.all.keys
                .filter { it.startsWith("lan_password_") || it.startsWith("lan_auth_") }
                .forEach { editor.remove(it) }
            editor.apply()
            toast(getString(R.string.signed_out))
            true
        }
    }

    private fun showKeyboard(dialog: android.app.Dialog, field: View) {
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        field.requestFocus()
    }

    // ---------------------------------------------------------------- saved servers

    private fun key(host: String, port: Int) = "$host:$port"

    /** Tailscale addresses: 100.64.0.0/10 and MagicDNS names ending in .ts.net. */
    private fun isTailscale(host: String): Boolean {
        if (host.endsWith(".ts.net", ignoreCase = true)) return true
        val parts = host.split(".")
        if (parts.size != 4 || parts[0] != "100") return false
        val second = parts[1].toIntOrNull() ?: return false
        return second in 64..127
    }

    private fun defaultName(host: String): String =
        if (isTailscale(host)) getString(R.string.tailscale_server)
        else getString(R.string.saved_server)

    private fun loadSaved() {
        val raw = prefs.getString("saved_servers", null)
        if (raw != null) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val host = o.optString("host")
                    if (host.isEmpty()) continue
                    val port = o.optInt("port", 4096)
                    val name = o.optString("name").ifEmpty { defaultName(host) }
                    servers[key(host, port)] = Server(name, host, port, saved = true)
                }
            } catch (_: Exception) {
            }
        }
        refresh()
        updateStatus()
    }

    private fun persistSaved() {
        val arr = JSONArray()
        servers.values.filter { it.saved }.forEach { s ->
            arr.put(
                JSONObject()
                    .put("name", s.name)
                    .put("host", s.host)
                    .put("port", s.port)
            )
        }
        prefs.edit().putString("saved_servers", arr.toString()).apply()
    }

    private fun saveServer(host: String, port: Int, name: String? = null) {
        val k = key(host, port)
        val existing = servers[k]
        val finalName = name ?: existing?.name?.takeIf { it.isNotBlank() } ?: defaultName(host)
        servers[k] = (existing ?: Server(finalName, host, port)).copy(name = finalName, saved = true)
        persistSaved()
        refresh()
        checkReachable()
    }

    private fun removeSaved(server: Server) {
        val k = key(server.host, server.port)
        val current = servers[k]
        // A server that is still on the Wi-Fi stays listed, just no longer saved.
        if (current != null && current.discovered) {
            servers[k] = current.copy(saved = false, name = current.serviceName ?: current.name)
        } else {
            servers.remove(k)
        }
        persistSaved()
        refresh()
        updateStatus()
    }

    private fun checkReachable() {
        val targets = servers.values.filter { it.saved && !it.discovered }
        if (targets.isEmpty()) return
        Thread {
            val results = HashMap<String, Boolean>()
            targets.forEach { results[key(it.host, it.port)] = probe(it.host, it.port) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                var changed = false
                results.forEach { (k, ok) ->
                    val current = servers[k] ?: return@forEach
                    if (current.reachable != ok) {
                        servers[k] = current.copy(reachable = ok)
                        changed = true
                    }
                }
                if (changed) refresh()
            }
        }.start()
    }

    private fun probe(host: String, port: Int): Boolean {
        return try {
            val connection = (URL("http://$host:$port/api/info").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 1500
                requestMethod = "GET"
            }
            try {
                connection.responseCode in 200..499
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
        private const val RECHECK_MS = 20_000L
        private const val REQ_CONNECT = 1
    }
}
