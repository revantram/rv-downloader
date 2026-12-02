package com.rvbhati.rvdownloader

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.NonNull
import androidx.core.content.FileProvider
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoInfo
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

class MainActivity : FlutterActivity() {

    private val CHANNEL_NAME = "com.rvbhati.rvdownloader/engine"
    private val PROGRESS_EVENT_CHANNEL = "com.rvbhati.rvdownloader/progress_events"
    private val WEBVIEW_REQUEST_CODE = 7001
    private val BROWSER_USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pendingSharedText: String? = null

    private var eventSink: EventChannel.EventSink? = null
    private val activeTasks = ConcurrentHashMap<String, Boolean>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        ensureEngineReady(applicationContext)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val type = intent.type
        if (Intent.ACTION_SEND == action && type != null && "text/plain" == type) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                pendingSharedText = sharedText
            }
        }
    }

    @Synchronized
    private fun ensureEngineReady(context: Context) {
        if (!App.isYtDlpReady) {
            try {
                YoutubeDL.getInstance().init(context.applicationContext)
                App.isYtDlpReady = true
                Log.d("RVDownloader", "YoutubeDL initialized via ensureEngineReady")
            } catch (e: Throwable) {
                App.initErrorMessage = e.message ?: e.localizedMessage
                Log.e("RVDownloader", "Failed to init YoutubeDL in ensureEngineReady: ${e.message}", e)
            }
        }
    }

    override fun configureFlutterEngine(@NonNull flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // Inline Ad-Free WebView PlatformView
        flutterEngine.platformViewsController.registry.registerViewFactory(
            "com.rvbhati.rvdownloader/inline_webview",
            InlineWebViewFactory(this)
        )

        // EventChannel for real-time progress callbacks
        EventChannel(flutterEngine.dartExecutor.binaryMessenger, PROGRESS_EVENT_CHANNEL)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    eventSink = events
                }

                override fun onCancel(arguments: Any?) {
                    eventSink = null
                }
            })

        // MethodChannel for commands
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL_NAME)
            .setMethodCallHandler { call: MethodCall, result: MethodChannel.Result ->
                when (call.method) {
                    "initEngine" -> {
                        activityScope.launch(Dispatchers.IO) {
                            ensureEngineReady(applicationContext)
                            if (App.isYtDlpReady) {
                                val ver = try {
                                    YoutubeDL.getInstance().version(applicationContext) ?: "yt-dlp Core"
                                } catch (_: Throwable) {
                                    "yt-dlp Core"
                                }
                                withContext(Dispatchers.Main) {
                                    result.success(mapOf("success" to true, "version" to ver))
                                }
                            } else {
                                withContext(Dispatchers.Main) {
                                    result.error("INIT_ERROR", App.initErrorMessage ?: "Failed to initialize yt-dlp native environment", null)
                                }
                            }
                        }
                    }

                    "getEngineVersion" -> {
                        activityScope.launch(Dispatchers.IO) {
                            ensureEngineReady(applicationContext)
                            try {
                                val ver = YoutubeDL.getInstance().version(applicationContext) ?: "yt-dlp Embedded"
                                withContext(Dispatchers.Main) {
                                    result.success(ver)
                                }
                            } catch (e: Throwable) {
                                withContext(Dispatchers.Main) {
                                    result.success("yt-dlp Embedded")
                                }
                            }
                        }
                    }

                    "updateEngine" -> {
                        activityScope.launch(Dispatchers.IO) {
                            ensureEngineReady(applicationContext)
                            if (!App.isYtDlpReady) {
                                withContext(Dispatchers.Main) {
                                    result.error("UPDATE_FAILED", App.initErrorMessage ?: "Engine not initialized", null)
                                }
                                return@launch
                            }
                            try {
                                val updateStatus = YoutubeDL.getInstance().updateYoutubeDL(
                                    applicationContext,
                                    YoutubeDL.UpdateChannel.STABLE
                                )
                                val newVer = YoutubeDL.getInstance().version(applicationContext) ?: ""
                                withContext(Dispatchers.Main) {
                                    result.success(
                                        mapOf(
                                            "status" to (updateStatus?.name ?: "DONE"),
                                            "version" to newVer
                                        )
                                    )
                                }
                            } catch (e: Throwable) {
                                val errorMsg = e.message ?: e.localizedMessage ?: "Failed to update yt-dlp: Network timeout or rate limit"
                                Log.e("RVDownloader", "updateEngine error: $errorMsg", e)
                                withContext(Dispatchers.Main) {
                                    result.error("UPDATE_FAILED", errorMsg, Log.getStackTraceString(e))
                                }
                            }
                        }
                    }

                    "getPendingSharedText" -> {
                        val text = pendingSharedText
                        pendingSharedText = null
                        result.success(text)
                    }

                    "fetchInfo" -> {
                        val url = call.argument<String>("url")
                        if (url.isNullOrBlank()) {
                            result.error("INVALID_URL", "URL cannot be empty", null)
                            return@setMethodCallHandler
                        }

                        activityScope.launch(Dispatchers.IO) {
                            ensureEngineReady(applicationContext)
                            if (!App.isYtDlpReady) {
                                withContext(Dispatchers.Main) {
                                    result.error("FETCH_INFO_ERROR", App.initErrorMessage ?: "yt-dlp engine is not initialized yet. Please restart the app.", null)
                                }
                                return@launch
                            }

                            var infoTitle = "Online Media"
                            var infoThumbnail = ""
                            var infoUploader = ""
                            var infoDuration = 0
                            val formatsList = mutableListOf<Map<String, Any?>>()

                            try {
                                val request = YoutubeDLRequest(url)
                                request.addOption("--ignore-no-formats-error")
                                request.addOption("--no-check-certificates")
                                request.addOption("--no-warnings")
                                request.addOption("--user-agent", BROWSER_USER_AGENT)
                                val infoCookies = try { CookieManager.getInstance().getCookie(url) } catch (_: Throwable) { null }
                                val infoCookieFile = writeNetscapeCookieFile(url, infoCookies)
                                if (infoCookieFile != null) {
                                    request.addOption("--cookies", infoCookieFile.absolutePath)
                                }

                                val info: VideoInfo? = try {
                                    YoutubeDL.getInstance().getInfo(request)
                                } catch (e: Throwable) {
                                    Log.w("RVDownloader", "getInfo warning: ${e.message}")
                                    null
                                }

                                if (info != null) {
                                    infoTitle = info.title ?: infoTitle
                                    infoThumbnail = info.thumbnail ?: ""
                                    infoUploader = info.uploader ?: ""
                                    infoDuration = info.duration ?: 0

                                    info.formats?.forEach { f ->
                                        val fMap = mapOf(
                                            "formatId" to (f.formatId ?: ""),
                                            "formatNote" to (f.formatNote ?: ""),
                                            "ext" to (f.ext ?: ""),
                                            "vcodec" to (f.vcodec ?: ""),
                                            "acodec" to (f.acodec ?: ""),
                                            "filesize" to (f.fileSize ?: 0L),
                                            "fps" to (f.fps ?: 0),
                                            "height" to (f.height ?: 0),
                                            "width" to (f.width ?: 0),
                                            "tbr" to (f.tbr ?: 0)
                                        )
                                        formatsList.add(fMap)
                                    }
                                }
                            } catch (e: Throwable) {
                                Log.w("RVDownloader", "fetchInfo error: ${e.message}")
                            }

                            if (infoTitle == "Online Media" || infoTitle.isBlank()) {
                                infoTitle = when {
                                    url.contains("instagram.com") -> "Instagram Media"
                                    url.contains("youtube.com") || url.contains("youtu.be") -> "YouTube Video"
                                    url.contains("terabox") || url.contains("1024tera") -> "TeraBox Media"
                                    url.contains("tiktok.com") -> "TikTok Video"
                                    url.contains("facebook.com") || url.contains("fb.watch") -> "Facebook Video"
                                    url.contains("twitter.com") || url.contains("x.com") -> "X / Twitter Video"
                                    else -> "Online Media"
                                }
                            }

                            if (formatsList.isEmpty()) {
                                formatsList.addAll(listOf(
                                    mapOf("formatId" to "1080p", "formatNote" to "1080p (Full HD)", "ext" to "mp4", "height" to 1080, "width" to 1920),
                                    mapOf("formatId" to "720p", "formatNote" to "720p (HD)", "ext" to "mp4", "height" to 720, "width" to 1280),
                                    mapOf("formatId" to "480p", "formatNote" to "480p (SD)", "ext" to "mp4", "height" to 480, "width" to 854),
                                    mapOf("formatId" to "360p", "formatNote" to "360p (Low)", "ext" to "mp4", "height" to 360, "width" to 640)
                                ))
                            }

                            val resultMap = mapOf(
                                "id" to "media_${System.currentTimeMillis()}",
                                "title" to infoTitle,
                                "duration" to infoDuration,
                                "thumbnail" to infoThumbnail,
                                "uploader" to (if (infoUploader.isNotBlank()) infoUploader else infoTitle),
                                "webpageUrl" to url,
                                "description" to "",
                                "formats" to formatsList
                            )

                            withContext(Dispatchers.Main) {
                                result.success(resultMap)
                            }
                        }
                    }

                    "startDownload" -> {
                        val taskId = call.argument<String>("taskId") ?: System.currentTimeMillis().toString()
                        val url = call.argument<String>("url") ?: ""
                        val quality = call.argument<String>("quality") ?: "best"
                        val isAudioOnly = call.argument<Boolean>("isAudioOnly") ?: false
                        val customTitle = call.argument<String>("customTitle")
                        val passedCookies = call.argument<String>("cookies")
                        val cookies = if (!passedCookies.isNullOrBlank()) {
                            passedCookies
                        } else {
                            try {
                                CookieManager.getInstance().getCookie(url)
                            } catch (_: Throwable) {
                                null
                            }
                        }
                        val referer = call.argument<String>("referer")
                        val targetDir = call.argument<String>("targetDir") ?: getPublicDownloadDir()

                        if (url.isBlank()) {
                            result.error("INVALID_URL", "Target URL is required", null)
                            return@setMethodCallHandler
                        }

                        activeTasks[taskId] = true
                        result.success(taskId)

                        activityScope.launch(Dispatchers.IO) {
                            ensureEngineReady(applicationContext)
                            if (!App.isYtDlpReady) {
                                activeTasks.remove(taskId)
                                val msg = App.initErrorMessage ?: "yt-dlp engine is not ready. Please restart the app."
                                sendProgressEvent(mapOf(
                                    "taskId" to taskId,
                                    "status" to "failed",
                                    "error" to msg,
                                    "line" to msg
                                ))
                                return@launch
                            }
                            val startTime = System.currentTimeMillis()
                            val outDir = File(targetDir)
                            try {
                                if (!outDir.exists()) {
                                    outDir.mkdirs()
                                }

                                val request = YoutubeDLRequest(url)
                                request.addOption("--no-mtime")
                                request.addOption("-i")
                                request.addOption("--ignore-no-formats-error")
                                request.addOption("--no-check-certificates")
                                request.addOption("--no-warnings")
                                request.addOption("--user-agent", BROWSER_USER_AGENT)
                                val cookieFile = writeNetscapeCookieFile(url, cookies)
                                if (cookieFile != null) {
                                    request.addOption("--cookies", cookieFile.absolutePath)
                                }
                                if (!referer.isNullOrBlank()) {
                                    request.addOption("--add-header", "Referer:$referer")
                                }

                                val outputTemplate = if (!customTitle.isNullOrBlank() && 
                                    !customTitle.contains("Downloading media", ignoreCase = true) && 
                                    !customTitle.contains("Online Media", ignoreCase = true)) {
                                    val safeName = customTitle.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                                    "${outDir.absolutePath}/$safeName-%(id)s.%(ext)s"
                                } else {
                                    "${outDir.absolutePath}/%(title).100s-%(id)s.%(ext)s"
                                }
                                request.addOption("-o", outputTemplate)

                                if (isAudioOnly) {
                                    // Direct native high quality audio stream (m4a, mp3, aac, opus)
                                    request.addOption("-f", "bestaudio/best")
                                } else {
                                    // Direct progressive MP4 stream (Instagram, TeraBox, TikTok, YouTube 720p/360p)
                                    when (quality.lowercase()) {
                                        "1080p" -> request.addOption("-f", "best[height<=1080][ext=mp4]/best[height<=1080]/best[ext=mp4]/best")
                                        "720p" -> request.addOption("-f", "best[height<=720][ext=mp4]/best[height<=720]/best[ext=mp4]/best")
                                        "480p" -> request.addOption("-f", "best[height<=480][ext=mp4]/best[height<=480]/best[ext=mp4]/best")
                                        "360p" -> request.addOption("-f", "best[height<=360][ext=mp4]/best[height<=360]/best[ext=mp4]/best")
                                        else -> request.addOption("-f", "best[ext=mp4]/best")
                                    }
                                }

                                sendProgressEvent(mapOf(
                                    "taskId" to taskId,
                                    "status" to "starting",
                                    "progress" to 0.0,
                                    "eta" to 0L,
                                    "line" to "Starting download engine..."
                                ))

                                val response = YoutubeDL.getInstance().execute(request, taskId) { progress, etaInSeconds, line ->
                                    sendProgressEvent(mapOf(
                                        "taskId" to taskId,
                                        "status" to "downloading",
                                        "progress" to progress.toDouble(),
                                        "eta" to etaInSeconds,
                                        "line" to (line ?: "")
                                    ))
                                }

                                activeTasks.remove(taskId)

                                val recentFiles = scanRecentFiles(outDir, startTime)
                                for (f in recentFiles) {
                                    scanMediaFile(f.absolutePath)
                                }
                                val downloadedFile = recentFiles.maxByOrNull { it.lastModified() } ?: scanAndFindNewestFile(outDir)

                                sendProgressEvent(mapOf(
                                    "taskId" to taskId,
                                    "status" to "completed",
                                    "progress" to 100.0,
                                    "filePath" to (downloadedFile?.absolutePath ?: ""),
                                    "line" to (response.out ?: "Download finished successfully")
                                ))

                            } catch (e: Throwable) {
                                activeTasks.remove(taskId)
                                val isCancelled = e.message?.contains("destroy", ignoreCase = true) == true
                                        || e.message?.contains("cancel", ignoreCase = true) == true
                                        || e.message?.contains("interrupted", ignoreCase = true) == true

                                if (isCancelled) {
                                    sendProgressEvent(mapOf(
                                        "taskId" to taskId,
                                        "status" to "cancelled",
                                        "error" to "Download cancelled",
                                        "line" to "Download cancelled"
                                    ))
                                    return@launch
                                }

                                // Check if media files were actually downloaded during this task
                                val recentFiles = scanRecentFiles(outDir, startTime)
                                for (f in recentFiles) {
                                    scanMediaFile(f.absolutePath)
                                }
                                val downloadedFile = recentFiles.maxByOrNull { it.lastModified() }

                                if (downloadedFile != null && downloadedFile.exists() && downloadedFile.length() > 1024) {
                                    Log.i("RVDownloader", "File downloaded successfully despite yt-dlp exit status: ${downloadedFile.absolutePath} (${downloadedFile.length()} bytes)")
                                    sendProgressEvent(mapOf(
                                        "taskId" to taskId,
                                        "status" to "completed",
                                        "progress" to 100.0,
                                        "filePath" to downloadedFile.absolutePath,
                                        "line" to "Download finished successfully"
                                    ))
                                    return@launch
                                }

                                val errorMsg = e.message ?: e.localizedMessage ?: "Download failed: Unknown error"
                                Log.e("RVDownloader", "startDownload failed: $errorMsg", e)

                                // Universal Web Audio / Media + Headless WebView Sniffer Fallback for ANY failing URL
                                sendProgressEvent(mapOf(
                                    "taskId" to taskId,
                                    "status" to "downloading",
                                    "progress" to 5.0,
                                    "eta" to 0L,
                                    "line" to "Trying universal web media extractor..."
                                ))
                                val fallbackFile = tryUniversalWebFallbackDownload(
                                    taskId = taskId,
                                    url = url,
                                    outDir = outDir,
                                    customTitle = customTitle,
                                    isAudioOnly = isAudioOnly,
                                    cookies = cookies,
                                    referer = referer
                                )
                                if (fallbackFile != null && fallbackFile.exists() && fallbackFile.length() > 1024) {
                                    scanMediaFile(fallbackFile.absolutePath)
                                    sendProgressEvent(mapOf(
                                        "taskId" to taskId,
                                        "status" to "completed",
                                        "progress" to 100.0,
                                        "filePath" to fallbackFile.absolutePath,
                                        "line" to "Downloaded via Universal Web Extractor"
                                    ))
                                    return@launch
                                }

                                var userFriendlyError = errorMsg
                                if (errorMsg.contains("Unsupported URL", ignoreCase = true) && (url.contains("terabox") || url.contains("1024tera"))) {
                                    userFriendlyError = "TeraBox verification required. Tap 'Open in Browser' to view or download directly."
                                } else if (errorMsg.contains("Unsupported URL", ignoreCase = true)) {
                                    userFriendlyError = if (isAudioOnly) {
                                        "Could not extract direct audio from this page (may require login or JS playback). Tap 'Open in Browser'."
                                    } else {
                                        "Unsupported URL: Please check the link or open directly in browser."
                                    }
                                } else if (errorMsg.contains("older than 90 days", ignoreCase = true) || errorMsg.contains("extractor", ignoreCase = true)) {
                                    userFriendlyError = "yt-dlp extractor is outdated. Tap 'Update yt-dlp Extractor' in Settings."
                                    try {
                                        YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                                    } catch (_: Throwable) {}
                                } else if (errorMsg.contains("empty media response", ignoreCase = true)) {
                                    userFriendlyError = "Instagram login zaroori hai: 'Ad-Free WebView' par tap karke Instagram me 1 baar login karein, phir ⬇ DL dabayein!"
                                }

                                sendProgressEvent(mapOf(
                                    "taskId" to taskId,
                                    "status" to "failed",
                                    "error" to userFriendlyError,
                                    "line" to userFriendlyError
                                ))
                            }
                        }
                    }

                    "cancelDownload" -> {
                        val taskId = call.argument<String>("taskId")
                        if (!taskId.isNullOrBlank()) {
                            activityScope.launch(Dispatchers.IO) {
                                try {
                                    YoutubeDL.getInstance().destroyProcessById(taskId)
                                    activeTasks.remove(taskId)
                                    withContext(Dispatchers.Main) {
                                        result.success(true)
                                    }
                                } catch (e: Throwable) {
                                    withContext(Dispatchers.Main) {
                                        result.success(false)
                                    }
                                }
                            }
                        } else {
                            result.success(false)
                        }
                    }

                    "scanMedia" -> {
                        val path = call.argument<String>("path")
                        if (!path.isNullOrBlank()) {
                            scanMediaFile(path)
                            result.success(true)
                        } else {
                            result.success(false)
                        }
                    }

                    "openFile" -> {
                        val path = call.argument<String>("path")
                        if (!path.isNullOrBlank()) {
                            val success = openMediaFile(path)
                            result.success(success)
                        } else {
                            result.error("INVALID_PATH", "Path is empty", null)
                        }
                    }

                    "shareFile" -> {
                        val path = call.argument<String>("path")
                        if (!path.isNullOrBlank()) {
                            val success = shareMediaFile(path)
                            result.success(success)
                        } else {
                            result.error("INVALID_PATH", "Path is empty", null)
                        }
                    }

                    "openWebView" -> {
                        val url = call.argument<String>("url")
                        val title = call.argument<String>("title") ?: "Ad-Free Browser"
                        if (!url.isNullOrBlank()) {
                            try {
                                val intent = Intent(this, AdFreeWebViewActivity::class.java).apply {
                                    putExtra("url", url)
                                    putExtra("title", title)
                                }
                                @Suppress("DEPRECATION")
                                startActivityForResult(intent, WEBVIEW_REQUEST_CODE)
                                result.success(true)
                            } catch (e: Throwable) {
                                Log.e("RVDownloader", "Failed to open AdFreeWebView: ${e.message}")
                                result.success(false)
                            }
                        } else {
                            result.error("INVALID_URL", "URL is empty", null)
                        }
                    }

                    "openUrl" -> {
                        val url = call.argument<String>("url")
                        if (!url.isNullOrBlank()) {
                            try {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                startActivity(intent)
                                result.success(true)
                            } catch (e: Throwable) {
                                Log.e("RVDownloader", "Failed to open URL: ${e.message}")
                                result.success(false)
                            }
                        } else {
                            result.error("INVALID_URL", "URL is empty", null)
                        }
                    }

                    "installApk" -> {
                        val path = call.argument<String>("path")
                        if (!path.isNullOrBlank()) {
                            val success = installApkFile(path)
                            result.success(success)
                        } else {
                            result.error("INVALID_PATH", "Path is empty", null)
                        }
                    }

                    else -> result.notImplemented()
                }
            }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == WEBVIEW_REQUEST_CODE && resultCode == RESULT_OK && data != null) {
            val mediaUrl = data.getStringExtra("media_url") ?: return
            val pageTitle = data.getStringExtra("page_title") ?: "Web Media"
            val cookies = data.getStringExtra("cookies") ?: ""
            val referer = data.getStringExtra("referer") ?: ""
            val isAudio = data.getBooleanExtra("is_audio", false)
            sendProgressEvent(mapOf(
                "type" to "webview_download",
                "url" to mediaUrl,
                "title" to pageTitle,
                "cookies" to cookies,
                "referer" to referer,
                "isAudioOnly" to isAudio
            ))
        }
    }

    private fun sendProgressEvent(data: Map<String, Any?>) {
        activityScope.launch(Dispatchers.Main) {
            try {
                eventSink?.success(data)
            } catch (_: Throwable) {}
        }
    }

    private fun getPublicDownloadDir(): String {
        val publicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "RV-Downloader")
        if (!publicDir.exists()) {
            publicDir.mkdirs()
        }
        return publicDir.absolutePath
    }

    private fun isSupportedMediaFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 1024) return false
        val name = file.name.lowercase()
        return name.endsWith(".mp4") ||
            name.endsWith(".mp3") ||
            name.endsWith(".mkv") ||
            name.endsWith(".webm") ||
            name.endsWith(".m4a") ||
            name.endsWith(".wav") ||
            name.endsWith(".ogg") ||
            name.endsWith(".opus") ||
            name.endsWith(".aac") ||
            name.endsWith(".flac")
    }

    private fun scanRecentFiles(dir: File, minModifiedTime: Long = 0L): List<File> {
        return try {
            dir.listFiles()
                ?.filter {
                    isSupportedMediaFile(it) &&
                    (minModifiedTime == 0L || it.lastModified() >= (minModifiedTime - 15000L))
                } ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun scanAndFindNewestFile(dir: File, minModifiedTime: Long = 0L): File? {
        val files = scanRecentFiles(dir, minModifiedTime)
        if (files.isNotEmpty()) {
            return files.maxByOrNull { it.lastModified() }
        }
        return try {
            dir.listFiles()
                ?.filter { isSupportedMediaFile(it) }
                ?.maxByOrNull { it.lastModified() }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun tryUniversalWebFallbackDownload(
        taskId: String,
        url: String,
        outDir: File,
        customTitle: String?,
        isAudioOnly: Boolean,
        cookies: String? = null,
        referer: String? = null
    ): File? {
        var conn: HttpURLConnection? = null
        try {
            // Rewrite Google Drive share links to direct download
            val driveMatch = Regex("""drive\.google\.com/file/d/([a-zA-Z0-9_-]+)""").find(url)
            // Rewrite Instagram reel/p/tv links to public embed endpoint as fallback
            val igMatch = Regex("""instagram\.com/(?:reel|p|tv)/([A-Za-z0-9_-]+)""").find(url)
            val effectiveUrl = when {
                driveMatch != null -> "https://drive.google.com/uc?export=download&id=${driveMatch.groupValues[1]}"
                igMatch != null -> "https://www.instagram.com/p/${igMatch.groupValues[1]}/embed/captioned/"
                else -> url
            }

            val (finalUrl, connection) = openFollowingRedirects(effectiveUrl, referer, cookies) ?: Pair(effectiveUrl, null)
            conn = connection
            if (conn != null && conn.responseCode in 200..299) {

            val contentType = (conn.contentType ?: "").lowercase()
            val disposition = conn.getHeaderField("Content-Disposition") ?: ""

            // Case 1: URL directly serves an audio/video stream
            val isDirectMedia = contentType.startsWith("audio/") ||
                contentType.startsWith("video/") ||
                contentType.contains("application/ogg") ||
                (contentType.contains("application/octet-stream") && hasMediaExtension(finalUrl))

            if (isDirectMedia) {
                val ext = guessExtension(finalUrl, contentType, isAudioOnly)
                val baseName = resolveSafeBaseName(customTitle, disposition, finalUrl, null)
                val outFile = File(outDir, "$baseName-$taskId.$ext")
                return downloadStreamToFile(taskId, conn, outFile)
            }

            // Case 2: HTML or JSON page — inspect for embedded audio/video URLs
            if (contentType.contains("text/html") || contentType.contains("application/json") || contentType.contains("text/plain") || contentType.isBlank()) {
                val body = conn.inputStream.bufferedReader().use { reader ->
                    val sb = StringBuilder()
                    val buf = CharArray(8192)
                    var total = 0
                    while (total < 2 * 1024 * 1024) {
                        val read = reader.read(buf)
                        if (read == -1) break
                        sb.append(buf, 0, read)
                        total += read
                    }
                    sb.toString()
                }
                conn.disconnect()
                conn = null

                val pageTitle = extractHtmlTitle(body)
                val candidates = extractMediaCandidatesFromHtml(body, finalUrl, isAudioOnly)
                for (candidate in candidates) {
                    // If HLS playlist, hand back to yt-dlp
                    if (candidate.contains(".m3u8", ignoreCase = true)) {
                        try {
                            val hlsReq = YoutubeDLRequest(candidate)
                            hlsReq.addOption("--no-check-certificates")
                            hlsReq.addOption("--user-agent", BROWSER_USER_AGENT)
                            hlsReq.addOption("--add-header", "Referer:$finalUrl")
                            val safeName = resolveSafeBaseName(customTitle, "", candidate, pageTitle)
                            hlsReq.addOption("-o", "${outDir.absolutePath}/$safeName-%(id)s.%(ext)s")
                            if (isAudioOnly) {
                                hlsReq.addOption("-f", "bestaudio/best")
                            }
                            val hlsStart = System.currentTimeMillis()
                            YoutubeDL.getInstance().execute(hlsReq, "${taskId}_hls") { progress, etaInSeconds, line ->
                                sendProgressEvent(mapOf(
                                    "taskId" to taskId,
                                    "status" to "downloading",
                                    "progress" to progress.toDouble(),
                                    "eta" to etaInSeconds,
                                    "line" to (line ?: "")
                                ))
                            }
                            val downloaded = scanRecentFiles(outDir, hlsStart).maxByOrNull { it.lastModified() }
                            if (downloaded != null) return downloaded
                        } catch (_: Throwable) {}
                        continue
                    }

                    val dlPair = openFollowingRedirects(candidate, finalUrl, cookies) ?: continue
                    val mediaConn = dlPair.second
                    try {
                        if (mediaConn.responseCode in 200..299) {
                            val mType = (mediaConn.contentType ?: "").lowercase()
                            if (!mType.contains("text/html")) {
                                val mDisp = mediaConn.getHeaderField("Content-Disposition") ?: ""
                                val ext = guessExtension(dlPair.first, mType, isAudioOnly)
                                val baseName = resolveSafeBaseName(customTitle, mDisp, dlPair.first, pageTitle)
                                val outFile = File(outDir, "$baseName-$taskId.$ext")
                                val saved = downloadStreamToFile(taskId, mediaConn, outFile)
                                if (saved != null) return saved
                            }
                        }
                    } finally {
                        try { mediaConn.disconnect() } catch (_: Throwable) {}
                    }
                }
            }
            }
        } catch (e: Throwable) {
            Log.w("RVDownloader", "Universal web fallback warning: ${e.message}")
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }

        // Stage 3: Headless WebView Sniffer (executes JS & sniffs real audio/video streams)
        try {
            sendProgressEvent(mapOf(
                "taskId" to taskId,
                "status" to "downloading",
                "progress" to 12.0,
                "eta" to 0L,
                "line" to "Sniffing media in headless browser..."
            ))
            val sniffedUrl = tryHeadlessWebViewSniff(url, isAudioOnly)
            if (!sniffedUrl.isNullOrBlank()) {
                val webCookies = try { CookieManager.getInstance().getCookie(sniffedUrl) ?: CookieManager.getInstance().getCookie(url) } catch (_: Throwable) { cookies }
                val dlPair = openFollowingRedirects(sniffedUrl, url, webCookies)
                if (dlPair != null) {
                    val mConn = dlPair.second
                    try {
                        if (mConn.responseCode in 200..299) {
                            val mType = (mConn.contentType ?: "").lowercase()
                            if (!mType.contains("text/html")) {
                                val mDisp = mConn.getHeaderField("Content-Disposition") ?: ""
                                val ext = guessExtension(dlPair.first, mType, isAudioOnly)
                                val baseName = resolveSafeBaseName(customTitle, mDisp, dlPair.first, null)
                                val outFile = File(outDir, "$baseName-$taskId.$ext")
                                val saved = downloadStreamToFile(taskId, mConn, outFile)
                                if (saved != null) return saved
                            }
                        }
                    } finally {
                        try { mConn.disconnect() } catch (_: Throwable) {}
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w("RVDownloader", "Headless WebView sniff warning: ${e.message}")
        }
        return null
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private suspend fun tryHeadlessWebViewSniff(targetUrl: String, isAudioOnly: Boolean): String? {
        val deferred = CompletableDeferred<String?>()
        var webView: WebView? = null
        var decorGroup: android.view.ViewGroup? = null
        try {
            withContext(Dispatchers.Main) {
                val wv = WebView(this@MainActivity).apply {
                    alpha = 0.01f
                    layoutParams = android.widget.FrameLayout.LayoutParams(1, 1)
                }
                webView = wv
                decorGroup = window.decorView as? android.view.ViewGroup
                decorGroup?.addView(wv)
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(wv, true)
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    userAgentString = BROWSER_USER_AGENT
                }
                wv.addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onFound(u: String?) {
                        if (!u.isNullOrBlank() && u.startsWith("http") && !deferred.isCompleted) {
                            deferred.complete(u)
                        }
                    }
                }, "RVHeadlessSniffer")

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        val reqUrl = request?.url?.toString() ?: return null
                        val clean = reqUrl.substringBefore('?').lowercase()
                        val isMedia = clean.endsWith(".mp3") || clean.endsWith(".m4a") || clean.endsWith(".wav") ||
                            clean.endsWith(".ogg") || clean.endsWith(".opus") || clean.endsWith(".aac") ||
                            clean.endsWith(".mp4") || clean.endsWith(".webm") || clean.endsWith(".m3u8") ||
                            reqUrl.contains("videoplayback", ignoreCase = true) ||
                            (reqUrl.contains("cdninstagram.com") && reqUrl.contains(".mp4")) ||
                            (reqUrl.contains("fbcdn.net") && reqUrl.contains(".mp4"))
                        if (isMedia && !deferred.isCompleted) {
                            val isAudioUrl = clean.endsWith(".mp3") || clean.endsWith(".m4a") || clean.endsWith(".wav") || clean.endsWith(".ogg") || clean.endsWith(".opus") || clean.endsWith(".aac")
                            if (!isAudioOnly || isAudioUrl || clean.endsWith(".mp4") || clean.endsWith(".m3u8")) {
                                val unchunked = reqUrl
                                    .replace(Regex("[&?]bytestart=\\d+&byteend=\\d+"), "")
                                    .replace(Regex("&range=\\d+-\\d+"), "")
                                deferred.complete(unchunked)
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        view?.evaluateJavascript("""
                            (function(){
                                function dismissModals(){
                                    try {
                                        document.querySelectorAll('button, a, div[role="button"]').forEach(function(b){
                                            var t = (b.innerText || '').trim().toLowerCase();
                                            if(t === 'not now' || t === 'close' || t === 'dismiss') b.click();
                                        });
                                    } catch(e) {}
                                }
                                function scan(){
                                    dismissModals();
                                    document.querySelectorAll('audio,audio source,video,video source').forEach(function(e){
                                        try { if(e.play) e.play(); } catch(_) {}
                                        var s = e.currentSrc || e.src;
                                        if(s && s.startsWith('http')) RVHeadlessSniffer.onFound(s);
                                    });
                                }
                                scan();
                                setTimeout(scan, 1500);
                                setTimeout(scan, 3500);
                                setTimeout(scan, 6500);
                            })();
                        """.trimIndent(), null)
                    }
                }
                wv.loadUrl(targetUrl)
            }
            return withTimeoutOrNull(12000L) { deferred.await() }
        } finally {
            withContext(Dispatchers.Main) {
                try { decorGroup?.removeView(webView) } catch (_: Throwable) {}
                try { webView?.destroy() } catch (_: Throwable) {}
            }
        }
    }

    private fun writeNetscapeCookieFile(url: String, rawCookies: String?): File? {
        if (rawCookies.isNullOrBlank()) return null
        return try {
            val host = Uri.parse(url).host?.lowercase() ?: return null
            val domain = when {
                host.contains("instagram.com") -> ".instagram.com"
                host.contains("youtube.com") || host.contains("youtu.be") -> ".youtube.com"
                host.contains("facebook.com") || host.contains("fb.watch") -> ".facebook.com"
                host.contains("google.com") -> ".google.com"
                host.contains("terabox") -> ".terabox.com"
                else -> ".$host"
            }
            val file = File(cacheDir, "ytdlp_cookies_${System.currentTimeMillis()}.txt")
            val sb = StringBuilder("# Netscape HTTP Cookie File\n")
            for (pair in rawCookies.split(";")) {
                val trimmed = pair.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    val name = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (name.isNotEmpty()) {
                        sb.append("$domain\tTRUE\t/\tTRUE\t1893456000\t$name\t$value\n")
                    }
                }
            }
            file.writeText(sb.toString())
            file
        } catch (_: Throwable) {
            null
        }
    }

    private fun openFollowingRedirects(startUrl: String, referer: String?, cookies: String? = null): Pair<String, HttpURLConnection>? {
        var currentUrl = startUrl
        for (i in 0 until 8) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", BROWSER_USER_AGENT)
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                if (!referer.isNullOrBlank()) {
                    setRequestProperty("Referer", referer)
                }
                if (!cookies.isNullOrBlank()) {
                    setRequestProperty("Cookie", cookies)
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) return null
                currentUrl = URL(URL(currentUrl), loc).toString()
                continue
            }
            return Pair(currentUrl, conn)
        }
        return null
    }

    private fun downloadStreamToFile(taskId: String, conn: HttpURLConnection, outFile: File): File? {
        val totalBytes = conn.contentLengthLong
        var downloaded = 0L
        val startMs = System.currentTimeMillis()
        var lastEmitMs = 0L

        conn.inputStream.use { input ->
            FileOutputStream(outFile).use { output ->
                val buffer = ByteArray(16384)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    downloaded += read

                    val now = System.currentTimeMillis()
                    if (now - lastEmitMs >= 350L) {
                        lastEmitMs = now
                        val pct = if (totalBytes > 0) (downloaded * 100.0 / totalBytes).coerceIn(0.0, 99.9) else 50.0
                        val elapsedSec = ((now - startMs) / 1000.0).coerceAtLeast(0.5)
                        val speedBytes = downloaded / elapsedSec
                        val etaSec = if (totalBytes > 0 && speedBytes > 0) ((totalBytes - downloaded) / speedBytes).toLong() else 0L
                        sendProgressEvent(mapOf(
                            "taskId" to taskId,
                            "status" to "downloading",
                            "progress" to pct,
                            "eta" to etaSec,
                            "line" to "Downloading media..."
                        ))
                    }
                }
            }
        }

        return if (outFile.exists() && outFile.length() > 1024) {
            outFile
        } else {
            outFile.delete()
            null
        }
    }

    private fun extractHtmlTitle(html: String): String? {
        val ogTitle = Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.getOrNull(1)
        if (!ogTitle.isNullOrBlank()) return ogTitle.trim()
        val title = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.getOrNull(1)
        return title?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractMediaCandidatesFromHtml(html: String, baseUrl: String, isAudioOnly: Boolean): List<String> {
        val unescaped = html
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\/", "/")
            .replace("&amp;", "&")

        val results = LinkedHashSet<String>()
        fun addCandidate(raw: String?) {
            if (raw.isNullOrBlank()) return
            val trimmed = raw.trim()
            if (trimmed.startsWith("data:") || trimmed.startsWith("blob:")) return
            try {
                val resolved = URL(URL(baseUrl), trimmed).toString()
                if (resolved.startsWith("http://") || resolved.startsWith("https://")) {
                    results.add(resolved)
                }
            } catch (_: Throwable) {}
        }

        val audioPatterns = listOf(
            Regex("""<meta[^>]+property=["']og:audio(?::url|:secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<audio[^>]+(?:src|data-src|data-audio)=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<source[^>]+(?:src|data-src)=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""["'](?:audioUrl|audio_url|streamUrl|stream_url|contentUrl|file)["']\s*:\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""https?://[^\s"'<>\\]+\.(?:mp3|m4a|wav|ogg|opus|aac|flac|weba)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
        )

        val videoPatterns = listOf(
            Regex("""<meta[^>]+property=["']og:video(?::url|:secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<video[^>]+(?:src|data-src|data-video)=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""["'](?:video_url|videoUrl|playbackUrl|hd_src|sd_src)["']\s*:\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""https?://[^\s"'<>\\]+\.(?:mp4|webm|m3u8)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
        )

        val orderedPatterns = if (isAudioOnly) audioPatterns + videoPatterns else videoPatterns + audioPatterns
        for (pattern in orderedPatterns) {
            for (match in pattern.findAll(unescaped)) {
                val value = if (match.groupValues.size > 1) match.groupValues[1] else match.value
                addCandidate(value)
                if (results.size >= 12) break
            }
            if (results.size >= 12) break
        }
        return results.toList()
    }

    private fun hasMediaExtension(url: String): Boolean {
        val clean = url.substringBefore('?').lowercase()
        return clean.endsWith(".mp3") || clean.endsWith(".m4a") || clean.endsWith(".wav") ||
            clean.endsWith(".ogg") || clean.endsWith(".opus") || clean.endsWith(".aac") ||
            clean.endsWith(".flac") || clean.endsWith(".mp4") || clean.endsWith(".webm")
    }

    private fun guessExtension(url: String, contentType: String, isAudioOnly: Boolean): String {
        val clean = url.substringBefore('?').lowercase()
        for (ext in listOf("mp3", "m4a", "wav", "ogg", "opus", "aac", "flac", "weba", "mp4", "webm")) {
            if (clean.endsWith(".$ext")) return ext
        }
        return when {
            contentType.contains("mpeg") || contentType.contains("mp3") -> "mp3"
            contentType.contains("mp4") && isAudioOnly -> "m4a"
            contentType.contains("aac") -> "aac"
            contentType.contains("wav") -> "wav"
            contentType.contains("ogg") -> "ogg"
            contentType.contains("opus") -> "opus"
            contentType.contains("flac") -> "flac"
            contentType.contains("webm") -> "webm"
            contentType.contains("mp4") -> "mp4"
            isAudioOnly -> "mp3"
            else -> "mp4"
        }
    }

    private fun resolveSafeBaseName(customTitle: String?, disposition: String, url: String, pageTitle: String?): String {
        val fromCustom = customTitle?.trim()?.takeIf {
            it.isNotBlank() &&
            !it.contains("Downloading media", ignoreCase = true) &&
            !it.contains("Online Media", ignoreCase = true) &&
            !it.contains("Web Media", ignoreCase = true)
        }
        val fromDisp = Regex("""filename\*?=(?:UTF-8'')?["']?([^"';]+)["']?""", RegexOption.IGNORE_CASE)
            .find(disposition)?.groupValues?.getOrNull(1)?.substringBeforeLast('.')
        val fromUrl = url.substringBefore('?').substringAfterLast('/').substringBeforeLast('.')
            .takeIf { it.isNotBlank() && it.length in 2..80 }
        val raw = fromCustom ?: fromDisp ?: pageTitle ?: fromUrl ?: "RV_Media"
        return raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").take(80).ifBlank { "RV_Media" }
    }

    private fun scanMediaFile(filePath: String) {
        try {
            MediaScannerConnection.scanFile(
                applicationContext,
                arrayOf(filePath),
                null
            ) { path, uri ->
                Log.d("RVDownloader", "Scanned media: $path -> $uri")
            }
        } catch (e: Throwable) {
            Log.e("RVDownloader", "Media scan failed: ${e.message}")
        }
    }

    private fun openMediaFile(filePath: String): Boolean {
        return try {
            val file = File(filePath)
            if (!file.exists()) return false

            val uri = FileProvider.getUriForFile(
                this,
                "${applicationContext.packageName}.fileprovider",
                file
            )

            val ext = MimeTypeMap.getFileExtensionFromUrl(Uri.fromFile(file).toString())
            val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
                ?: if (filePath.endsWith(".mp3") || filePath.endsWith(".m4a")) "audio/*" else "video/*"

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        } catch (e: Throwable) {
            Log.e("RVDownloader", "Failed to open file: ${e.message}")
            false
        }
    }

    private fun shareMediaFile(filePath: String): Boolean {
        return try {
            val file = File(filePath)
            if (!file.exists()) return false

            val uri = FileProvider.getUriForFile(
                this,
                "${applicationContext.packageName}.fileprovider",
                file
            )

            val ext = MimeTypeMap.getFileExtensionFromUrl(Uri.fromFile(file).toString())
            val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
                ?: if (filePath.endsWith(".mp3") || filePath.endsWith(".m4a")) "audio/*" else "video/*"

            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share Media"))
            true
        } catch (e: Throwable) {
            Log.e("RVDownloader", "Failed to share file: ${e.message}")
            false
        }
    }

    private fun installApkFile(filePath: String): Boolean {
        return try {
            val file = File(filePath)
            if (!file.exists()) return false

            val uri = FileProvider.getUriForFile(
                this,
                "${applicationContext.packageName}.fileprovider",
                file
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        } catch (e: Throwable) {
            Log.e("RVDownloader", "Failed to install APK: ${e.message}")
            false
        }
    }

    internal fun onInlineWebViewDownload(
        mediaUrl: String,
        pageTitle: String,
        cookies: String,
        referer: String,
        isAudioOnly: Boolean
    ) {
        sendProgressEvent(mapOf(
            "type" to "webview_download",
            "url" to mediaUrl,
            "title" to pageTitle,
            "cookies" to cookies,
            "referer" to referer,
            "isAudioOnly" to isAudioOnly
        ))
    }
}

private class InlineWebViewFactory(private val activity: MainActivity) :
    PlatformViewFactory(StandardMessageCodec.INSTANCE) {
    override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
        @Suppress("UNCHECKED_CAST")
        val params = args as? Map<String, Any?>
        val url = params?.get("url")?.toString() ?: "https://grabfy.com/hi/"
        return InlineBrowserView(activity, url)
    }
}

@SuppressLint("SetJavaScriptEnabled")
private class InlineBrowserView(
    private val activity: MainActivity,
    initialUrl: String
) : PlatformView {

    private val adHosts = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google", "pagead2.googlesyndication.com", "adnxs.com",
        "popads.net", "popcash.net", "propellerads.com", "exoclick.com",
        "juicyads.com", "taboola.com", "outbrain.com", "mgid.com",
        "adsterra.com", "hilltopads.net", "clickadu.com", "admaven.com",
        "amazon-adsystem.com", "moatads.com", "scorecardresearch.com",
        "criteo.com", "pubmatic.com", "rubiconproject.com", "openx.net",
        "smartadserver.com", "yieldmo.com", "adroll.com", "2mdn.net"
    )

    private val webView: WebView = WebView(activity).apply {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(this, true)

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }

        setDownloadListener { dlUrl, _, _, mimeType, _ ->
            if (!dlUrl.isNullOrBlank() && dlUrl.startsWith("http")) {
                val current = url ?: dlUrl
                val cookies = CookieManager.getInstance().getCookie(dlUrl)
                    ?: CookieManager.getInstance().getCookie(current)
                    ?: ""
                val isAudio = mimeType?.startsWith("audio/") == true ||
                    dlUrl.substringBefore('?').lowercase().let {
                        it.endsWith(".mp3") || it.endsWith(".m4a") || it.endsWith(".wav")
                    }
                activity.onInlineWebViewDownload(
                    dlUrl,
                    title ?: "Instagram Media",
                    cookies,
                    current,
                    isAudio
                )
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                val lower = u.lowercase()
                if (adHosts.any { lower.contains(it) }) return true
                if (!u.startsWith("http://") && !u.startsWith("https://")) return true
                return false
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val reqUrl = request?.url?.toString()?.lowercase() ?: return null
                if (adHosts.any { reqUrl.contains(it) }) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                CookieManager.getInstance().flush()
                view?.evaluateJavascript(
                    "(function(){try{var s=document.createElement('style');s.innerHTML='ins.adsbygoogle,[id^=\"google_ads_\"],[class*=\"ad-banner\"],iframe[src*=\"doubleclick\"]{display:none!important;}';document.head&&document.head.appendChild(s);}catch(e){}})();",
                    null
                )
            }
        }

        loadUrl(initialUrl)
    }

    override fun getView(): View = webView

    override fun dispose() {
        try { webView.destroy() } catch (_: Throwable) {}
    }
}
