package space.badoverse.opencode

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import android.app.Activity
import android.app.AlertDialog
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
        val reachable: Boolean? = null,
    )

    private val serviceType = "_opencode._tcp."
    private lateinit var nsd: NsdManager
    private lateinit var prefs: android.content.SharedPreferences

    private val servers = LinkedHashMap<String, Server>()
    private val shown = ArrayList<Server>()
    private val resolving = HashSet<String>()
    private val resolveAttempts = HashMap<String, Int>()
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var adapter: ArrayAdapter<String>

    private var discovering = false

    private val multicastLock: WifiManager.MulticastLock by lazy {
        (getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("opencode-mdns")
            .apply { setReferenceCounted(false) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = getSharedPreferences("opencode", Context.MODE_PRIVATE)
        setTheme(if (prefs.getBoolean("dark_mode", true)) R.style.AppTheme else R.style.AppTheme_Light)
        super.onCreate(savedInstanceState)
        nsd = getSystemService(Context.NSD_SERVICE) as NsdManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(16))
        }

        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
        })

        root.addView(TextView(this).apply {
            text = getString(R.string.subtitle)
            textSize = 14f
            setPadding(0, dp(6), 0, dp(16))
        })

        status = TextView(this).apply {
            text = getString(R.string.searching)
            textSize = 14f
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(status)

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_2, android.R.id.text1, ArrayList())
        list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                val server = shown.getOrNull(position) ?: return@setOnItemClickListener
                connectFlow(server)
            }
            setOnItemLongClickListener { _, _, position, _ ->
                val server = shown.getOrNull(position) ?: return@setOnItemLongClickListener false
                if (!server.saved) return@setOnItemLongClickListener false
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(getString(R.string.remove_saved))
                    .setMessage("${server.name}\n${server.host}:${server.port}")
                    .setPositiveButton(android.R.string.ok) { _, _ -> removeSaved(server) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10), 0, 0)
        }
        actions.addView(Button(this).apply {
            text = getString(R.string.add_server)
            setOnClickListener { addServerDialog() }
        })
        actions.addView(Button(this).apply {
            text = getString(R.string.sign_out)
            setOnClickListener { signOut() }
        })
        root.addView(actions)

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        bottom.addView(android.widget.Switch(this).apply {
            text = getString(R.string.dark_mode)
            textSize = 14f
            isChecked = prefs.getBoolean("dark_mode", true)
            setOnCheckedChangeListener { _, checked ->
                if (prefs.getBoolean("dark_mode", true) == checked) return@setOnCheckedChangeListener
                prefs.edit().putBoolean("dark_mode", checked).apply()
                recreate()
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(Button(this).apply {
            text = getString(R.string.rescan)
            setOnClickListener { restartDiscovery() }
        })
        root.addView(bottom)

        setContentView(root)
        loadSaved()
        handleIntent(intent)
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
        checkSaved()
    }

    override fun onPause() {
        stopDiscovery()
        if (multicastLock.isHeld) multicastLock.release()
        super.onPause()
    }

    private fun startDiscovery() {
        if (discovering) return
        try {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            discovering = true
            status.text = getString(R.string.searching)
        } catch (e: Exception) {
            discovering = false
            status.text = getString(R.string.discovery_failed, e.message ?: "unknown")
        }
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
        servers.entries.removeAll { !it.value.saved }
        refresh()
        status.text = getString(R.string.searching)
        // NsdManager needs a short moment after stopDiscovery.
        list.postDelayed({ startDiscovery() }, 400)
    }

    private fun connect(server: Server, password: String, requirePassword: Boolean, remember: Boolean) {
        val intent = Intent(this, WebActivity::class.java).apply {
            putExtra("host", server.host)
            putExtra("port", server.port)
            putExtra("password", password)
            putExtra("requirePassword", requirePassword)
            putExtra("remember", remember)
        }
        startActivity(intent)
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

    private fun promptPassword(server: Server, save: Boolean, requirePassword: Boolean) {
        val input = EditText(this).apply {
            hint = getString(R.string.password)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val rememberBox = android.widget.CheckBox(this).apply {
            text = getString(R.string.remember_week)
            isChecked = true
            setPadding(dp(4), dp(6), dp(4), 0)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
            addView(input)
            if (requirePassword) addView(rememberBox)
        }
        AlertDialog.Builder(this)
            .setTitle(server.name)
            .setMessage("${server.host}:${server.port}")
            .setView(content)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val entered = input.text.toString()
                if (entered.isEmpty()) {
                    toast(getString(R.string.password_required))
                    return@setPositiveButton
                }
                if (save) prefs.edit().putString("password", entered).apply()
                connect(server, entered, requirePassword, rememberBox.isChecked)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun lanPasswordKey(server: Server) = "lan_password_${server.host}:${server.port}"
    private fun lanAuthKey(server: Server) = "lan_auth_${server.host}:${server.port}"

    private fun addServerDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.manual_hint)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.add_server))
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                var raw = input.text.toString().trim()
                if (raw.isEmpty()) {
                    toast(getString(R.string.manual_empty))
                    return@setPositiveButton
                }
                if (!raw.startsWith("http://") && !raw.startsWith("https://")) raw = "http://$raw"
                val uri = android.net.Uri.parse(raw)
                val host = uri.host
                if (host.isNullOrEmpty()) {
                    toast(getString(R.string.manual_invalid))
                    return@setPositiveButton
                }
                val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 4096
                saveServer(host, port)
                connectFlow(servers[key(host, port)] ?: Server(host, host, port, saved = true))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun signOut() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.sign_out))
            .setMessage(getString(R.string.sign_out_confirm))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                val editor = prefs.edit().remove("password")
                prefs.all.keys
                    .filter { it.startsWith("lan_password_") || it.startsWith("lan_auth_") }
                    .forEach { editor.remove(it) }
                editor.apply()
                toast(getString(R.string.signed_out))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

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
        val raw = prefs.getString("saved_servers", null) ?: return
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
        refresh()
        if (servers.isNotEmpty()) status.text = getString(R.string.found, servers.size)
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
        servers[k] = Server(finalName, host, port, saved = true, reachable = existing?.reachable)
        persistSaved()
        refresh()
        checkSaved()
    }

    private fun removeSaved(server: Server) {
        servers.remove(key(server.host, server.port))
        persistSaved()
        refresh()
    }

    private fun checkSaved() {
        val targets = servers.values.filter { it.saved }
        if (targets.isEmpty()) return
        Thread {
            val results = HashMap<String, Boolean>()
            targets.forEach { results[key(it.host, it.port)] = probe(it.host, it.port) }
            runOnUiThread {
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

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            runOnUiThread { status.text = getString(R.string.searching) }
        }

        override fun onServiceFound(info: NsdServiceInfo) {
            resolve(info)
        }

        override fun onServiceLost(info: NsdServiceInfo) {
            resolving.remove(info.serviceName)
            runOnUiThread {
                val before = servers.size
                servers.entries.removeAll { !it.value.saved && it.value.name == info.serviceName }
                if (servers.size != before) refresh()
            }
        }

        override fun onDiscoveryStopped(serviceType: String) {}

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            discovering = false
            runOnUiThread {
                status.text = getString(R.string.discovery_failed, "code $errorCode")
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
                        list.postDelayed({ resolve(serviceInfo) }, 800L * attempts)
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
                        val key = "$host:$port"
                        servers[key] = Server(serviceInfo.serviceName, host, port)
                        if (tailscale != null && IPV4.matches(tailscale) && servers[key(tailscale, port)] == null) {
                            // Pin the Tailscale address so it stays available off-LAN.
                            saveServer(tailscale, port, getString(R.string.tailscale_server))
                        }
                        refresh()
                        status.text = getString(R.string.found, servers.size)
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

    private fun refresh() {
        shown.clear()
        shown.addAll(servers.values.sortedByDescending { it.saved })
        val items = shown.map { server ->
            val tags = ArrayList<String>()
            if (server.saved) {
                val source = if (isTailscale(server.host)) "Tailscale" else "saved"
                if (server.name != source) tags.add(source)
            }
            when (server.reachable) {
                true -> tags.add("online")
                false -> tags.add("offline")
                null -> {}
            }
            val suffix = if (tags.isEmpty()) "" else "  [" + tags.joinToString(" · ") + "]"
            "${server.name}$suffix\n${server.host}:${server.port}"
        }
        adapter.clear()
        adapter.addAll(items)
        adapter.notifyDataSetChanged()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    }
}
