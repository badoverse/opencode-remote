package space.badoverse.opencode

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class WebActivity : Activity() {

    private lateinit var web: WebView
    private var password: String = ""
    private var dark = true
    private var themeChecked = false
    private var requirePassword = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences("opencode", Context.MODE_PRIVATE)
        dark = prefs.getBoolean("dark_mode", true)
        setTheme(if (dark) R.style.AppTheme else R.style.AppTheme_Light)
        super.onCreate(savedInstanceState)
        val host = intent.getStringExtra("host") ?: run { finish(); return }
        val port = intent.getIntExtra("port", 4096)
        password = intent.getStringExtra("password") ?: ""
        requirePassword = intent.getBooleanExtra("requirePassword", false)
        val remember = intent.getBooleanExtra("remember", false)
        if (requirePassword) {
            // LAN connections must prove the password; drop the old session first.
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
        val base = "http://$host:$port"

        web = WebView(this)
        web.setBackgroundColor(if (dark) 0xFF121212.toInt() else 0xFFFAFAFA.toInt())
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
        }
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpAuthRequest(
                view: WebView,
                handler: HttpAuthHandler,
                host: String,
                realm: String
            ) {
                if (password.isNotEmpty()) handler.proceed("opencode", password)
                else handler.cancel()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (themeChecked) return
                themeChecked = true
                val scheme = if (dark) "dark" else "light"
                view.evaluateJavascript(
                    "(function(){try{return localStorage.getItem('opencode-color-scheme')}catch(e){return null}})()"
                ) { current ->
                    if (current?.trim('"') != scheme) {
                        view.evaluateJavascript(
                            "try{localStorage.setItem('opencode-color-scheme','$scheme')}catch(e){}",
                            null
                        )
                        view.postDelayed({ view.reload() }, 120)
                    }
                }
            }
        }

        if (password.isEmpty()) {
            if (requirePassword) {
                Toast.makeText(this, getString(R.string.password_required), Toast.LENGTH_LONG).show()
                finish()
                return
            }
            web.loadUrl(base)
        } else {
            Thread {
                val code = try {
                    requestPairingCode(base, password)
                } catch (e: Exception) {
                    null
                }
                runOnUiThread {
                    when {
                        code != null -> {
                            if (requirePassword) {
                                val editor = getSharedPreferences("opencode", Context.MODE_PRIVATE).edit()
                                if (remember) {
                                    editor.putString("lan_password_$host:$port", password)
                                        .putLong("lan_auth_$host:$port", System.currentTimeMillis())
                                } else {
                                    editor.remove("lan_password_$host:$port")
                                        .remove("lan_auth_$host:$port")
                                }
                                editor.apply()
                            }
                            // Redeeming the link sets the session cookie inside this WebView,
                            // then redirects to the app.
                            web.loadUrl("$base/auth/connect/$code")
                        }
                        requirePassword -> {
                            getSharedPreferences("opencode", Context.MODE_PRIVATE).edit()
                                .remove("lan_password_$host:$port")
                                .remove("lan_auth_$host:$port")
                                .apply()
                            Toast.makeText(
                                this@WebActivity,
                                getString(R.string.wrong_password),
                                Toast.LENGTH_LONG,
                            ).show()
                            finish()
                        }
                        else -> web.loadUrl(base)
                    }
                }
            }.start()
        }
    }

    private fun requestPairingCode(base: String, password: String): String? {
        val connection = (URL("$base/api/pair").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 8000
            doOutput = true
            setRequestProperty(
                "Authorization",
                "Basic " + Base64.encodeToString("opencode:$password".toByteArray(), Base64.NO_WRAP)
            )
        }
        return try {
            connection.outputStream.use { it.write(ByteArray(0)) }
            if (connection.responseCode != 200) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body).optString("code").ifEmpty { null }
        } finally {
            connection.disconnect()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::web.isInitialized && web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
