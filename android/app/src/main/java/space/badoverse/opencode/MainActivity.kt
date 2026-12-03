package space.badoverse.opencode

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import android.app.Activity
import java.net.Inet4Address
import java.net.InetAddress

class MainActivity : Activity() {

    private data class Server(val name: String, val host: String, val port: Int)

    private val serviceType = "_opencode._tcp."
    private lateinit var nsd: NsdManager
    private lateinit var prefs: android.content.SharedPreferences

    private val servers = LinkedHashMap<String, Server>()
    private val resolving = HashSet<String>()
    private val resolveAttempts = HashMap<String, Int>()
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var passwordField: EditText
    private lateinit var manualField: EditText

    private var discovering = false

    private val multicastLock: WifiManager.MulticastLock by lazy {
        (getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("opencode-mdns")
            .apply { setReferenceCounted(false) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nsd = getSystemService(Context.NSD_SERVICE) as NsdManager
        prefs = getSharedPreferences("opencode", Context.MODE_PRIVATE)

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
                val key = adapter.getItem(position) ?: return@setOnItemClickListener
                val server = servers.values.firstOrNull { displayName(it) == key }
                if (server != null) connect(server)
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(TextView(this).apply {
            text = getString(R.string.password_hint)
            textSize = 13f
            setPadding(0, dp(14), 0, dp(6))
        })

        passwordField = EditText(this).apply {
            hint = getString(R.string.password)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(prefs.getString("password", ""))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString("password", s?.toString() ?: "").apply()
                }
            })
        }
        root.addView(passwordField)

        val manualRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        manualField = EditText(this).apply {
            hint = getString(R.string.manual_hint)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        manualRow.addView(manualField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        manualRow.addView(Button(this).apply {
            text = getString(R.string.open)
            setOnClickListener { openManual() }
        })
        root.addView(manualRow)

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(8), 0, 0)
        }
        bottom.addView(Button(this).apply {
            text = getString(R.string.rescan)
            setOnClickListener { restartDiscovery() }
        })
        root.addView(bottom)

        setContentView(root)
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
        connect(Server(host, host, port))
    }

    override fun onResume() {
        super.onResume()
        if (!multicastLock.isHeld) multicastLock.acquire()
        startDiscovery()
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
        servers.clear()
        refresh()
        status.text = getString(R.string.searching)
        // NsdManager needs a short moment after stopDiscovery.
        list.postDelayed({ startDiscovery() }, 400)
    }

    private fun connect(server: Server) {
        val intent = Intent(this, WebActivity::class.java).apply {
            putExtra("host", server.host)
            putExtra("port", server.port)
            putExtra("password", passwordField.text.toString())
        }
        startActivity(intent)
    }

    private fun openManual() {
        var raw = manualField.text.toString().trim()
        if (raw.isEmpty()) {
            toast(getString(R.string.manual_empty))
            return
        }
        if (!raw.startsWith("http://") && !raw.startsWith("https://")) raw = "http://$raw"
        val uri = android.net.Uri.parse(raw)
        val host = uri.host
        if (host.isNullOrEmpty()) {
            toast(getString(R.string.manual_invalid))
            return
        }
        val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 4096
        connect(Server(host, host, port))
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
                servers.entries.removeAll { it.value.name == info.serviceName }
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
                    runOnUiThread {
                        val key = "$host:$port"
                        servers[key] = Server(serviceInfo.serviceName, host, port)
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

    private fun displayName(server: Server): String = server.name

    private fun refresh() {
        val items = servers.values.map { server ->
            "${server.name}\n${server.host}:${server.port}"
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
    }
}
