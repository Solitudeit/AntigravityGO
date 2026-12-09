package io.github.agy.app.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Performs the Google consent flow for `agy`.
 *
 * agy's OAuth is terminal-oriented: it prints a URL, the human authorises in a
 * browser, and the resulting code is fed back on stdin. There is no
 * browser-assisted flow available over ACP (agy answers
 * "No browser is available here"), so the app has to reproduce that dance.
 *
 * Two paths are offered:
 *  - in-app WebView, which intercepts the antigravity.google callback and
 *    returns the code automatically
 *  - external browser + paste, used when Google refuses the embedded UA
 */
class OAuthLoginActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var pasteField: EditText
    private lateinit var statusView: TextView
    private var finished = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val authUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (authUrl.isBlank()) {
            finishWithCode(null, "missing auth url")
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }

        statusView = TextView(this).apply {
            text = "Sign in with your Google account"
            textSize = 16f
        }
        root.addView(statusView)

        val openBrowser = Button(this).apply {
            text = "Open in browser"
            setOnClickListener {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)))
                    statusView.text = "Authorise in the browser, then paste the callback URL below."
                }.onFailure {
                    statusView.text = "No browser available: " + it.message
                }
            }
        }
        root.addView(openBrowser)

        pasteField = EditText(this).apply {
            hint = "Paste the antigravity.google/oauth-callback URL here"
            minLines = 2
        }
        root.addView(pasteField)

        val submit = Button(this).apply {
            text = "Continue"
            setOnClickListener {
                val raw = pasteField.text?.toString()?.trim().orEmpty()
                val code = extractCode(raw)
                if (code == null) {
                    statusView.text = "No ?code= found in that text."
                } else {
                    finishWithCode(code, null)
                }
            }
        }
        root.addView(submit)

        val hint = TextView(this).apply {
            text = "If the page below loads, sign in directly and it will finish automatically."
            textSize = 12f
        }
        root.addView(hint)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = settings.userAgentString
                .replace("; wv", "")
                .replace("Version/4.0 ", "")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val url = request.url.toString()
                    val code = extractCode(url)
                    if (code != null) {
                        finishWithCode(code, null)
                        return true
                    }
                    return false
                }

                @Deprecated("legacy")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                    val code = extractCode(url)
                    if (code != null) {
                        finishWithCode(code, null)
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView, url: String) {
                    val code = extractCode(url)
                    if (code != null) finishWithCode(code, null)
                }
            }
            loadUrl(authUrl)
        }
        root.addView(webView)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun extractCode(raw: String): String? {
        if (raw.isBlank()) return null
        val direct = Regex("code=([0-9A-Za-z._~\\-/]+)").find(raw)?.groupValues?.getOrNull(1)
        if (!direct.isNullOrBlank()) {
            return Uri.decode(direct).substringBefore('&')
        }
        val trimmed = raw.trim()
        if (trimmed.length > 20 && !trimmed.contains(" ") && !trimmed.startsWith("http")) {
            return trimmed
        }
        return null
    }

    private fun finishWithCode(code: String?, error: String?) {
        if (finished) return
        finished = true
        if (code != null) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("agy-oauth-code", code))
            OAuthBridge.deliver(code, null)
        } else {
            OAuthBridge.deliver(null, error ?: "cancelled")
        }
        runCatching { webView.stopLoading() }
        finish()
    }

    override fun onBackPressed() {
        finishWithCode(null, "cancelled")
        super.onBackPressed()
    }

    companion object {
        const val EXTRA_URL = "auth_url"
    }
}
