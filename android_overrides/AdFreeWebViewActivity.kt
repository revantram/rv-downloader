package com.rvbhati.rvdownloader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList

class AdFreeWebViewActivity : Activity() {

    data class SniffedMedia(
        val url: String,
        val kind: String // "audio", "video", "stream"
    )

    private lateinit var webView: WebView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var downloadBtn: Button

    private val sniffedList = CopyOnWriteArrayList<SniffedMedia>()
    private val seenUrls = HashSet<String>()

    private val browserUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val adHosts = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google",
        "pagead2.googlesyndication.com",
        "adnxs.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "exoclick.com",
        "juicyads.com",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "adsterra.com",
        "hilltopads.net",
        "clickadu.com",
        "admaven.com",
        "amazon-adsystem.com",
        "moatads.com",
        "scorecardresearch.com",
        "criteo.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "smartadserver.com",
        "yieldmo.com",
        "adroll.com",
        "trafficjunky.net",
        "ero-advertising.com",
        "tsyndicate.com",
        "realsrv.com",
        "onclickalgo.com",
        "onclkds.com",
        "acscdn.com",
        "adskeeper.co.uk",
        "revcontent.com",
        "zergnet.com",
        "media.net",
        "adsafeprotected.com",
        "quantserve.com",
        "2mdn.net",
        "ads-twitter.com",
        "connect.facebook.net/signals"
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val initialUrl = intent.getStringExtra("url") ?: "https://google.com"
        val initialTitle = intent.getStringExtra("title") ?: "Ad-Free Browser"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0D14"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Toolbar
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }

        val backBtn = makeToolbarButton("◀") {
            if (::webView.isInitialized && webView.canGoBack()) {
                webView.goBack()
            } else {
                finish()
            }
        }
        val reloadBtn = makeToolbarButton("↻") {
            if (::webView.isInitialized) webView.reload()
        }

        val titleContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        titleView = TextView(this).apply {
            text = initialTitle
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        subtitleView = TextView(this).apply {
            text = "🛡️ Ad-Free • $initialUrl"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        titleContainer.addView(titleView)
        titleContainer.addView(subtitleView)

        downloadBtn = Button(this).apply {
            text = "⬇ DL"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundColor(Color.parseColor("#2563EB"))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { showDetectedMediaDialog() }
        }

        val closeBtn = makeToolbarButton("✕") { finish() }

        toolbar.addView(backBtn)
        toolbar.addView(reloadBtn)
        toolbar.addView(titleContainer)
        toolbar.addView(downloadBtn)
        toolbar.addView(closeBtn)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
            max = 100
            visibility = View.GONE
        }

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setBackgroundColor(Color.parseColor("#0A0D14"))
        }

        root.addView(toolbar)
        root.addView(progressBar)
        root.addView(webView)
        setContentView(root)

        configureWebView(initialUrl)
    }

    private fun makeToolbarButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(initialUrl: String) {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            userAgentString = browserUserAgent
        }

        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onMediaFound(url: String?, kind: String?) {
                if (!url.isNullOrBlank()) {
                    recordMediaUrl(url, kind ?: "media")
                }
            }
        }, "RVSniffer")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    titleView.text = title
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                if (isAdUrl(u)) return true
                if (!u.startsWith("http://") && !u.startsWith("https://")) {
                    // Block intent:// or external ad schemes
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrBlank()) {
                    subtitleView.text = "🛡️ Ad-Free • $url"
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                injectAdBlockerAndSnifferJs()
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                if (isAdUrl(reqUrl)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                classifyMediaUrl(reqUrl)?.let { kind ->
                    recordMediaUrl(reqUrl, kind)
                }
                return super.shouldInterceptRequest(view, request)
            }
        }

        webView.loadUrl(initialUrl)
    }

    private fun isAdUrl(url: String): Boolean {
        val lower = url.lowercase()
        val host = try {
            Uri.parse(lower).host ?: lower
        } catch (_: Throwable) {
            lower
        }
        return adHosts.any { host.contains(it) || lower.contains("://$it") }
    }

    private fun classifyMediaUrl(url: String): String? {
        val clean = url.substringBefore('?').lowercase()
        return when {
            clean.endsWith(".mp3") || clean.endsWith(".m4a") || clean.endsWith(".wav") ||
                clean.endsWith(".ogg") || clean.endsWith(".opus") || clean.endsWith(".aac") ||
                clean.endsWith(".flac") || clean.endsWith(".weba") -> "audio"
            clean.endsWith(".mp4") || clean.endsWith(".webm") || clean.endsWith(".mkv") -> "video"
            clean.endsWith(".m3u8") || clean.endsWith(".mpd") -> "stream"
            url.contains("videoplayback", ignoreCase = true) -> "video"
            url.contains("mime=audio", ignoreCase = true) -> "audio"
            url.contains("mime=video", ignoreCase = true) -> "video"
            else -> null
        }
    }

    private fun recordMediaUrl(rawUrl: String, kind: String) {
        if (rawUrl.startsWith("blob:") || rawUrl.startsWith("data:")) return
        val url = rawUrl
            .replace(Regex("[&?]bytestart=\\d+&byteend=\\d+"), "")
            .replace(Regex("&range=\\d+-\\d+"), "")
        synchronized(seenUrls) {
            if (!seenUrls.add(url)) return
        }
        sniffedList.add(0, SniffedMedia(url, kind))
        runOnUiThread {
            downloadBtn.text = "⬇ DL (${sniffedList.size})"
            downloadBtn.setBackgroundColor(Color.parseColor("#16A34A"))
        }
    }

    private fun injectAdBlockerAndSnifferJs() {
        val js = """
            (function() {
                try {
                    var style = document.createElement('style');
                    style.innerHTML = 'ins.adsbygoogle, [id^="google_ads_"], [class*="ad-banner"], [class*="popup-ad"], iframe[src*="doubleclick"], iframe[src*="googlesyndication"] { display: none !important; visibility: hidden !important; height: 0 !important; }';
                    document.head && document.head.appendChild(style);
                } catch(e) {}

                function scanMedia() {
                    try {
                        document.querySelectorAll('audio, audio source').forEach(function(el) {
                            var s = el.currentSrc || el.src;
                            if (s && s.startsWith('http')) RVSniffer.onMediaFound(s, 'audio');
                        });
                        document.querySelectorAll('video, video source').forEach(function(el) {
                            var s = el.currentSrc || el.src;
                            if (s && s.startsWith('http')) RVSniffer.onMediaFound(s, 'video');
                        });
                    } catch(e) {}
                }
                scanMedia();
                setInterval(scanMedia, 2000);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun showDetectedMediaDialog() {
        val currentUrl = webView.url ?: intent.getStringExtra("url") ?: ""
        val currentTitle = webView.title ?: "Web Media"
        val cookies = CookieManager.getInstance().getCookie(currentUrl) ?: ""

        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        for (item in sniffedList) {
            val tag = when (item.kind) {
                "audio" -> "🎵 AUDIO"
                "video" -> "🎬 VIDEO"
                else -> "📡 STREAM"
            }
            val shortUrl = item.url.substringAfter("://").take(55)
            items.add("$tag • $shortUrl")
            actions.add {
                finishWithDownload(item.url, currentTitle, cookies, currentUrl, item.kind == "audio")
            }
        }

        items.add("🎵 Download Page as Audio (MP3)")
        actions.add {
            finishWithDownload(currentUrl, currentTitle, cookies, currentUrl, true)
        }

        items.add("🎬 Download Page as Video")
        actions.add {
            finishWithDownload(currentUrl, currentTitle, cookies, currentUrl, false)
        }

        AlertDialog.Builder(this)
            .setTitle(
                if (sniffedList.isEmpty()) "Download from Page"
                else "Detected Media (${sniffedList.size})"
            )
            .setItems(items.toTypedArray()) { _, which ->
                actions[which].invoke()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun finishWithDownload(
        mediaUrl: String,
        pageTitle: String,
        cookies: String,
        referer: String,
        isAudioOnly: Boolean
    ) {
        val data = Intent().apply {
            putExtra("media_url", mediaUrl)
            putExtra("page_title", pageTitle)
            putExtra("cookies", cookies)
            putExtra("referer", referer)
            putExtra("is_audio", isAudioOnly)
        }
        setResult(RESULT_OK, data)
        finish()
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }
}
