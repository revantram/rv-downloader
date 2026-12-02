package com.rvbhati.rvdownloader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList

class AdFreeWebViewActivity : Activity() {

    data class SniffedMedia(
        val url: String,
        val kind: String // "audio", "video", "stream"
    )

    data class BookmarkItem(
        val title: String,
        val url: String
    )

    private lateinit var webView: WebView
    private lateinit var urlBar: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var downloadBtn: Button
    private lateinit var starBtn: TextView
    private lateinit var desktopBtn: TextView
    private lateinit var accountBtn: TextView

    private val sniffedList = CopyOnWriteArrayList<SniffedMedia>()
    private val seenUrls = HashSet<String>()
    private var isDesktopMode = false

    private val mobileUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val desktopUserAgent =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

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

        @Suppress("DEPRECATION")
        window.statusBarColor = Color.parseColor("#111827")
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.parseColor("#111827")

        val initialUrl = intent.getStringExtra("url") ?: "https://www.google.com"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0D14"))
            fitsSystemWindows = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val sys = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
                insets
            }
        }

        // Top Browser Address Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        val urlBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1E293B"))
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), Color.parseColor("#334155"))
        }

        urlBar = EditText(this).apply {
            setText(initialUrl)
            hint = "Search Google or enter URL..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            background = urlBg
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                marginEnd = dp(6)
            }
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    navigateToInput(text.toString())
                    true
                } else {
                    false
                }
            }
        }

        starBtn = makeToolbarIcon("☆") { toggleCurrentBookmark() }

        downloadBtn = Button(this).apply {
            text = "⬇ DL"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundColor(Color.parseColor("#2563EB"))
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
            setOnClickListener { showDetectedMediaDialog() }
        }

        val closeBtn = makeToolbarIcon("✕") { finish() }

        topBar.addView(urlBar)
        topBar.addView(starBtn)
        topBar.addView(downloadBtn)
        topBar.addView(closeBtn)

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

        // Bottom Full Browser Navigation Bar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }

        val backBtn = makeBottomNavBtn("◀") {
            if (::webView.isInitialized && webView.canGoBack()) {
                webView.goBack()
            } else {
                Toast.makeText(this, "No previous page", Toast.LENGTH_SHORT).show()
            }
        }
        val forwardBtn = makeBottomNavBtn("▶") {
            if (::webView.isInitialized && webView.canGoForward()) {
                webView.goForward()
            }
        }
        val homeBtn = makeBottomNavBtn("🏠") {
            webView.loadUrl("https://www.google.com")
        }
        val reloadBtn = makeBottomNavBtn("↻") {
            webView.reload()
        }
        val bookmarksBtn = makeBottomNavBtn("★") {
            showBookmarksDialog()
        }
        desktopBtn = makeBottomNavBtn("📱") {
            toggleDesktopMode()
        }
        accountBtn = makeBottomNavBtn("👤") {
            showAccountDialog()
        }

        bottomBar.addView(backBtn)
        bottomBar.addView(forwardBtn)
        bottomBar.addView(homeBtn)
        bottomBar.addView(reloadBtn)
        bottomBar.addView(bookmarksBtn)
        bottomBar.addView(desktopBtn)
        bottomBar.addView(accountBtn)

        root.addView(topBar)
        root.addView(progressBar)
        root.addView(webView)
        root.addView(bottomBar)
        setContentView(root)

        seedDefaultBookmarksIfNeeded()
        configureWebView(initialUrl)
    }

    private fun makeToolbarIcon(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { onClick() }
        }
    }

    private fun makeBottomNavBtn(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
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

    private fun navigateToInput(rawInput: String) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(urlBar.windowToken, 0)
        urlBar.clearFocus()

        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return

        val target = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            !trimmed.contains(" ") && trimmed.contains(".") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${URLEncoder.encode(trimmed, "UTF-8")}"
        }
        webView.loadUrl(target)
    }

    private fun toggleDesktopMode() {
        isDesktopMode = !isDesktopMode
        webView.settings.userAgentString = if (isDesktopMode) desktopUserAgent else mobileUserAgent
        desktopBtn.text = if (isDesktopMode) "🖥️" else "📱"
        Toast.makeText(
            this,
            if (isDesktopMode) "Desktop Mode ON" else "Mobile Mode ON",
            Toast.LENGTH_SHORT
        ).show()
        webView.reload()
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
            userAgentString = mobileUserAgent
        }

        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onMediaFound(url: String?, kind: String?) {
                if (!url.isNullOrBlank()) {
                    recordMediaUrl(url, kind ?: "media")
                }
            }
        }, "RVSniffer")

        webView.setDownloadListener { dlUrl, _, _, mimeType, _ ->
            if (!dlUrl.isNullOrBlank() && dlUrl.startsWith("http")) {
                val currentUrl = webView.url ?: dlUrl
                val cookies = CookieManager.getInstance().getCookie(dlUrl)
                    ?: CookieManager.getInstance().getCookie(currentUrl)
                    ?: ""
                val isAudio = mimeType?.startsWith("audio/") == true ||
                    classifyMediaUrl(dlUrl) == "audio"
                finishWithDownload(dlUrl, webView.title ?: "Downloaded Media", cookies, currentUrl, isAudio)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                if (isAdUrl(u)) return true
                if (!u.startsWith("http://") && !u.startsWith("https://")) {
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrBlank() && !urlBar.hasFocus()) {
                    urlBar.setText(url)
                }
                updateStarButton(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank() && !urlBar.hasFocus()) {
                    urlBar.setText(url)
                }
                updateStarButton(url)
                CookieManager.getInstance().flush()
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

    // --- Bookmarks Storage (SharedPreferences) ---

    private fun getBookmarks(): MutableList<BookmarkItem> {
        val prefs = getSharedPreferences("rv_browser_prefs", Context.MODE_PRIVATE)
        val raw = prefs.getString("bookmarks_json", "[]") ?: "[]"
        val list = mutableListOf<BookmarkItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(BookmarkItem(obj.optString("title", "Bookmark"), obj.optString("url", "")))
            }
        } catch (_: Throwable) {}
        return list
    }

    private fun saveBookmarks(list: List<BookmarkItem>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("title", item.title)
                put("url", item.url)
            })
        }
        getSharedPreferences("rv_browser_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("bookmarks_json", arr.toString())
            .apply()
    }

    private fun seedDefaultBookmarksIfNeeded() {
        val prefs = getSharedPreferences("rv_browser_prefs", Context.MODE_PRIVATE)
        if (!prefs.contains("bookmarks_json")) {
            saveBookmarks(
                listOf(
                    BookmarkItem("Google", "https://www.google.com"),
                    BookmarkItem("Grabfy (Instagram)", "https://grabfy.com/hi/"),
                    BookmarkItem("YouTube", "https://m.youtube.com"),
                    BookmarkItem("Instagram", "https://www.instagram.com"),
                    BookmarkItem("Gmail", "https://mail.google.com"),
                    BookmarkItem("NotebookLM", "https://notebooklm.google.com")
                )
            )
        }
    }

    private fun isBookmarked(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return getBookmarks().any { it.url == url }
    }

    private fun updateStarButton(url: String?) {
        val saved = isBookmarked(url)
        starBtn.text = if (saved) "★" else "☆"
        starBtn.setTextColor(if (saved) Color.parseColor("#FBBF24") else Color.WHITE)
    }

    private fun toggleCurrentBookmark() {
        val currentUrl = webView.url ?: return
        val currentTitle = webView.title?.takeIf { it.isNotBlank() } ?: currentUrl
        val list = getBookmarks()
        val idx = list.indexOfFirst { it.url == currentUrl }
        if (idx >= 0) {
            list.removeAt(idx)
            saveBookmarks(list)
            Toast.makeText(this, "Bookmark removed", Toast.LENGTH_SHORT).show()
        } else {
            list.add(0, BookmarkItem(currentTitle, currentUrl))
            saveBookmarks(list)
            Toast.makeText(this, "Bookmark saved!", Toast.LENGTH_SHORT).show()
        }
        updateStarButton(currentUrl)
    }

    private fun showBookmarksDialog() {
        val list = getBookmarks()
        val items = ArrayList<String>()
        items.add("➕ Bookmark Current Page")
        for (b in list) {
            items.add("★ ${b.title}  (${b.url.substringAfter("://").take(35)})")
        }

        AlertDialog.Builder(this)
            .setTitle("Bookmarks (${list.size})")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    toggleCurrentBookmark()
                } else {
                    val selected = list[which - 1]
                    webView.loadUrl(selected.url)
                }
            }
            .setNeutralButton("Manage / Delete") { _, _ ->
                showDeleteBookmarksDialog()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showDeleteBookmarksDialog() {
        val list = getBookmarks()
        if (list.isEmpty()) {
            Toast.makeText(this, "No bookmarks to delete", Toast.LENGTH_SHORT).show()
            return
        }
        val names = list.map { "🗑 ${it.title}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Tap to Delete Bookmark")
            .setItems(names) { _, which ->
                list.removeAt(which)
                saveBookmarks(list)
                updateStarButton(webView.url)
                Toast.makeText(this, "Bookmark deleted", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Done", null)
            .show()
    }

    private fun showAccountDialog() {
        val googleCookies = CookieManager.getInstance().getCookie("https://accounts.google.com") ?: ""
        val isSignedIn = googleCookies.contains("SID=") || googleCookies.contains("SAPISID=")
        val statusText = if (isSignedIn) {
            "✅ Google / Gmail Session Active"
        } else {
            "Not signed in to Google / Gmail"
        }

        val options = arrayOf(
            "🔐 Sign in with Google / Gmail",
            "📧 Open Gmail",
            "📸 Login to Instagram",
            "🚪 Clear Browser Cookies / Sign Out"
        )

        AlertDialog.Builder(this)
            .setTitle("Account & Login\n$statusText")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> webView.loadUrl("https://accounts.google.com/ServiceLogin")
                    1 -> webView.loadUrl("https://mail.google.com")
                    2 -> webView.loadUrl("https://www.instagram.com/accounts/login/")
                    3 -> {
                        CookieManager.getInstance().removeAllCookies(null)
                        CookieManager.getInstance().flush()
                        Toast.makeText(this, "All browser cookies cleared", Toast.LENGTH_SHORT).show()
                        webView.reload()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // --- Ad-Blocker & Live Media Sniffer ---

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
                        document.querySelectorAll('button, div[role="button"]').forEach(function(b) {
                            var t = (b.innerText || '').trim().toLowerCase();
                            if (t === 'not now') b.click();
                        });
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

    override fun onPause() {
        super.onPause()
        try { CookieManager.getInstance().flush() } catch (_: Throwable) {}
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        try { CookieManager.getInstance().flush() } catch (_: Throwable) {}
        if (::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }
}
