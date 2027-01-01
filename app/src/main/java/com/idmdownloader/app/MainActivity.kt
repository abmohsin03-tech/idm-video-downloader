package com.idmdownloader.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.idmdownloader.app.databinding.ActivityMainBinding
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val detectedVideos = CopyOnWriteArrayList<DetectedVideo>()
    private var currentPageTitle: String = "video"
    private var currentPageUrl: String = ""
    private var bannerDismissedForPage = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupWebView()
        setupControls()
        setupBackNavigation()

        val sharedUrl = extractSharedUrl(intent)
        loadInput(sharedUrl ?: "https://www.google.com")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val sharedUrl = extractSharedUrl(intent)
        if (!sharedUrl.isNullOrBlank()) {
            loadInput(sharedUrl)
        }
    }

    private fun extractSharedUrl(intent: Intent?): String? {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
            val urlMatch = Regex("https?://\\S+").find(text)
            return urlMatch?.value ?: text
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(binding.webView, true)

        with(binding.webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        binding.webView.addJavascriptInterface(VideoJsBridge(), "StreamCatchBridge")

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                binding.progressBar.progress = newProgress
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    currentPageTitle = title
                }
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) {
                    currentPageUrl = url
                    binding.etUrl.setText(url)
                    detectedVideos.clear()
                    bannerDismissedForPage = false
                    updateBanner()
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                injectVideoDetectorJs()
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString()
                if (!reqUrl.isNullOrBlank() && isLikelyVideoUrl(reqUrl)) {
                    val userAgent = request.requestHeaders["User-Agent"]
                        ?: binding.webView.settings.userAgentString
                    val referer = request.requestHeaders["Referer"] ?: currentPageUrl
                    val cookie = CookieManager.getInstance().getCookie(reqUrl)
                        ?: CookieManager.getInstance().getCookie(currentPageUrl)
                    registerDetectedVideo(reqUrl, cookie, userAgent, referer)
                }
                return super.shouldInterceptRequest(view, request)
            }
        }
    }

    private fun setupControls() {
        binding.etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                loadInput(binding.etUrl.text.toString().trim())
                true
            } else {
                false
            }
        }

        binding.btnBack.setOnClickListener {
            if (binding.webView.canGoBack()) binding.webView.goBack()
        }

        binding.btnRefresh.setOnClickListener {
            binding.webView.reload()
        }

        binding.btnDownloads.setOnClickListener {
            startActivity(Intent(this, DownloadsActivity::class.java))
        }

        binding.downloadBanner.setOnClickListener {
            if (detectedVideos.isNotEmpty()) {
                QualityBottomSheet.show(this, detectedVideos.toList())
            }
        }

        binding.btnCloseBanner.setOnClickListener {
            bannerDismissedForPage = true
            binding.downloadBanner.visibility = View.GONE
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun loadInput(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${URLEncoder.encode(trimmed, "UTF-8")}"
        }
        binding.webView.loadUrl(target)
    }

    private fun isLikelyVideoUrl(url: String): Boolean {
        val lower = url.lowercase().substringBefore("?")
        if (lower.endsWith(".m3u8") || lower.endsWith(".mp4") || lower.endsWith(".webm") ||
            lower.endsWith(".mov") || lower.endsWith(".m4v")
        ) {
            return true
        }
        return false
    }

    private fun registerDetectedVideo(
        url: String,
        cookie: String?,
        userAgent: String,
        referer: String?
    ) {
        if (detectedVideos.any { it.url == url }) return
        val isHls = url.lowercase().substringBefore("?").endsWith(".m3u8")
        detectedVideos.add(
            0,
            DetectedVideo(
                url = url,
                title = currentPageTitle.ifBlank { "video" },
                cookie = cookie,
                userAgent = userAgent,
                referer = referer,
                isHls = isHls
            )
        )
        runOnUiThread { updateBanner() }
    }

    private fun updateBanner() {
        if (detectedVideos.isEmpty() || bannerDismissedForPage) {
            binding.downloadBanner.visibility = View.GONE
            return
        }
        binding.tvBannerTitle.text = if (detectedVideos.size == 1) {
            getString(R.string.download_this_video)
        } else {
            "${getString(R.string.download_this_video)} (${detectedVideos.size})"
        }
        binding.downloadBanner.visibility = View.VISIBLE
    }

    private fun injectVideoDetectorJs() {
        val js = """
            (function() {
                function scan() {
                    var vids = document.querySelectorAll('video, source');
                    for (var i = 0; i < vids.length; i++) {
                        var src = vids[i].currentSrc || vids[i].src;
                        if (src && (src.startsWith('http://') || src.startsWith('https://'))) {
                            window.StreamCatchBridge.onVideoFound(src);
                        }
                    }
                }
                scan();
                setTimeout(scan, 2000);
            })();
        """.trimIndent()
        binding.webView.evaluateJavascript(js, null)
    }

    inner class VideoJsBridge {
        @JavascriptInterface
        fun onVideoFound(src: String) {
            if (isLikelyVideoUrl(src)) {
                val cookie = CookieManager.getInstance().getCookie(src)
                    ?: CookieManager.getInstance().getCookie(currentPageUrl)
                val ua = binding.webView.settings.userAgentString
                registerDetectedVideo(src, cookie, ua, currentPageUrl)
            }
        }
    }
}
