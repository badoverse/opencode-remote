package space.badoverse.opencode

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class WebActivity : Activity() {

    private sealed class PairResult {
        data class Code(val code: String) : PairResult()
        /** The server rejected the password. */
        object Unauthorized : PairResult()
        /** Older server without /api/pair: fall back to HTTP Basic auth in the WebView. */
        object Unsupported : PairResult()
        data class Failed(val reason: String) : PairResult()
    }

    private lateinit var p: Palette
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var connecting: View
    private lateinit var errorView: LinearLayout
    private lateinit var errorTitle: TextView
    private lateinit var errorBody: TextView

    private var host = ""
    private var port = 4096
    private var name = ""
    private var password: String = ""
    private var dark = true
    private var themeChecked = false
    private var requirePassword = false
    private var remember = false
    private var authAttempts = 0
    private var showingError = false

    private val base get() = "http://$host:$port"

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences("opencode", Context.MODE_PRIVATE)
        dark = Look.isDark(this, prefs)
        setTheme(if (dark) R.style.AppTheme else R.style.AppTheme_Light)
        super.onCreate(savedInstanceState)
        p = Look.palette(dark)
        host = intent.getStringExtra("host") ?: run { finish(); return }
        port = intent.getIntExtra("port", 4096)
        name = intent.getStringExtra("name") ?: host
        password = intent.getStringExtra("password") ?: ""
        requirePassword = intent.getBooleanExtra("requirePassword", false)
        remember = intent.getBooleanExtra("remember", false)
        if (requirePassword) {
            // LAN connections must prove the password; drop the old session first.
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }

        val root = FrameLayout(this).apply { setBackgroundColor(p.bg) }
        web = WebView(this).apply { setBackgroundColor(p.bg) }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(p.accent)
            progressBackgroundTintList = ColorStateList.valueOf(p.bg)
            visibility = View.GONE
        }
        root.addView(progress, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP))

        connecting = buildConnecting()
        root.addView(connecting, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        errorView = buildError()
        root.addView(errorView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        setContentView(root)
        Look.edgeToEdge(this, root, p)
        setupWebView()
        start()
    }

    private fun buildConnecting(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(p.bg)
            setPadding(dp(32), dp(32), dp(32), dp(32))
            isClickable = true
        }
        box.addView(ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(p.accent)
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        box.addView(label(getString(R.string.connecting_to, name), 18f, p.text, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(4))
        })
        box.addView(label("$host:$port", 13f, p.muted).apply {
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
        })
        box.addView(textButton(getString(R.string.cancel), p, p.muted) { finish() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) })
        return box
    }

    private fun buildError(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(p.bg)
            setPadding(dp(28), dp(32), dp(28), dp(32))
            isClickable = true
            visibility = View.GONE
        }
        val badge = FrameLayout(this).apply { background = oval(p.danger.alpha(0.14f)) }
        badge.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_cloud_off)
            imageTintList = ColorStateList.valueOf(p.danger)
        }, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        box.addView(badge, LinearLayout.LayoutParams(dp(64), dp(64)))
        errorTitle = label("", 19f, p.text, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(10))
        }
        box.addView(errorTitle)
        errorBody = label("", 14f, p.muted).apply { setLineSpacing(0f, 1.2f) }
        box.addView(errorBody, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, 0)
        }
        buttons.addView(textButton(getString(R.string.back), p, p.muted) { finish() })
        buttons.addView(primaryButton(getString(R.string.retry), p, R.drawable.ic_refresh) { retry() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
        box.addView(buttons)
        return box
    }

    private fun setupWebView() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99 && !showingError) View.VISIBLE else View.GONE
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpAuthRequest(
                view: WebView,
                handler: HttpAuthHandler,
                host: String,
                realm: String
            ) {
                // A second challenge means the password we sent was rejected.
                authAttempts++
                if (password.isNotEmpty() && authAttempts <= 1) {
                    handler.proceed("opencode", password)
                } else {
                    handler.cancel()
                    wrongPassword()
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                showError(
                    getString(R.string.load_failed_title),
                    "${error.description}\n\n" + getString(R.string.unreachable_body, "$host:$port", port),
                )
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url != "about:blank" && !showingError) connecting.visibility = View.GONE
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
    }

    private fun start() {
        showingError = false
        errorView.visibility = View.GONE
        connecting.visibility = View.VISIBLE
        authAttempts = 0

        if (password.isEmpty()) {
            if (requirePassword) {
                wrongPassword()
                return
            }
            web.loadUrl(base)
            return
        }
        Thread {
            val result = requestPairingCode(base, password)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is PairResult.Code -> {
                        if (requirePassword) rememberLanPassword(remember)
                        // Redeeming the link sets the session cookie inside this WebView,
                        // then redirects to the app.
                        web.loadUrl("$base/auth/connect/${result.code}")
                    }
                    PairResult.Unauthorized -> wrongPassword()
                    PairResult.Unsupported -> web.loadUrl(base)
                    is PairResult.Failed -> showError(
                        getString(R.string.unreachable_title),
                        getString(R.string.unreachable_body, "$host:$port", port),
                    )
                }
            }
        }.start()
    }

    private fun retry() {
        if (web.url.isNullOrEmpty() || web.url == "about:blank") start()
        else {
            showingError = false
            errorView.visibility = View.GONE
            connecting.visibility = View.VISIBLE
            web.reload()
        }
    }

    private fun showError(title: String, body: String) {
        showingError = true
        progress.visibility = View.GONE
        connecting.visibility = View.GONE
        errorTitle.text = title
        errorBody.text = body
        errorView.visibility = View.VISIBLE
    }

    private fun rememberLanPassword(keep: Boolean) {
        val editor = getSharedPreferences("opencode", Context.MODE_PRIVATE).edit()
        if (keep) {
            editor.putString("lan_password_$host:$port", password)
                .putLong("lan_auth_$host:$port", System.currentTimeMillis())
        } else {
            editor.remove("lan_password_$host:$port")
                .remove("lan_auth_$host:$port")
        }
        editor.apply()
    }

    /** Hand back to the server list, which asks for the password again with an error. */
    private fun wrongPassword() {
        if (requirePassword) rememberLanPassword(false)
        setResult(RESULT_WRONG_PASSWORD, Intent().apply {
            putExtra("host", host)
            putExtra("port", port)
            putExtra("name", name)
        })
        finish()
    }

    private fun requestPairingCode(base: String, password: String): PairResult {
        return try {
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
            try {
                connection.outputStream.use { it.write(ByteArray(0)) }
                when (connection.responseCode) {
                    200 -> {
                        val body = connection.inputStream.bufferedReader().use { it.readText() }
                        JSONObject(body).optString("code").ifEmpty { null }
                            ?.let { PairResult.Code(it) } ?: PairResult.Unsupported
                    }
                    401, 403 -> PairResult.Unauthorized
                    404, 405 -> PairResult.Unsupported
                    else -> PairResult.Failed("HTTP ${connection.responseCode}")
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            PairResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::web.isInitialized && web.canGoBack() && !showingError) web.goBack()
        else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    companion object {
        const val RESULT_WRONG_PASSWORD = Activity.RESULT_FIRST_USER + 1
    }
}
