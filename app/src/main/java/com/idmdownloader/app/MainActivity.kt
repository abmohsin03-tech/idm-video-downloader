package com.idmdownloader.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.idmdownloader.app.databinding.ActivityMainBinding
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val detectedVideos = CopyOnWriteArrayList<DetectedVideo>()
    private var currentPageTitle: String = "video"
    private var currentPageUrl: String = ""
    private var bannerDismissedForPage = false

    private data class BrowserTab(
        val id: String = UUID.randomUUID().toString(),
        var title: String = "New Tab",
        var url: String = "https://www.google.com"
    )

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = 0

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val prefs by lazy {
        getSharedPreferences("bravio_prefs", Context.MODE_PRIVATE)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)

        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()
        setupWebView()
        setupControls()
        setupBackNavigation()

        val sharedUrl = extractSharedUrl(intent)
        val initialUrl = sharedUrl ?: "https://www.google.com"
        tabs.add(BrowserTab(title = "Google", url = initialUrl))
        activeTabIndex = 0
        updateTabCount()
        loadInput(initialUrl)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val sharedUrl = extractSharedUrl(intent)
        if (!sharedUrl.isNullOrBlank()) {
            tabs.add(BrowserTab(title = "Shared Link", url = sharedUrl))
            activeTabIndex = tabs.lastIndex
            updateTabCount()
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
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            userAgentString = userAgentString.replace("; wv", "")
        }

        binding.webView.addJavascriptInterface(VideoJsBridge(), "StreamCatchBridge")

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                val loading = newProgress < 100
                binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
                binding.progressBar.progress = newProgress
                binding.omniboxSpinner.visibility = if (loading) View.VISIBLE else View.GONE
                binding.ivSecurity.visibility = if (loading) View.GONE else View.VISIBLE
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    currentPageTitle = title
                    tabs.getOrNull(activeTabIndex)?.title = title
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val newWebView = WebView(this@MainActivity)
                newWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean {
                        val url = request?.url?.toString()
                        if (!url.isNullOrBlank()) {
                            binding.webView.loadUrl(url)
                        }
                        return true
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport
                transport?.webView = newWebView
                resultMsg?.sendToTarget()
                return true
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) {
                    currentPageUrl = url
                    tabs.getOrNull(activeTabIndex)?.url = url
                    binding.etUrl.setText(url)
                    detectedVideos.clear()
                    bannerDismissedForPage = false
                    updateBanner()
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                binding.swipeRefresh.isRefreshing = false
                CookieManager.getInstance().flush()
                injectVideoDetectorJs()
                val extJs = ExtensionsManager.buildInjectionScript(this@MainActivity)
                if (extJs.isNotBlank()) {
                    binding.webView.evaluateJavascript(extJs, null)
                }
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

        binding.btnClearUrl.setOnClickListener {
            binding.etUrl.text?.clear()
            binding.etUrl.requestFocus()
        }

        binding.btnHome.setOnClickListener {
            loadInput("https://www.google.com")
        }

        binding.btnTabs.setOnClickListener {
            showTabsSheet()
        }

        binding.swipeRefresh.setProgressBackgroundColorSchemeColor(android.graphics.Color.parseColor("#2B2B2B"))
        binding.swipeRefresh.setColorSchemeColors(android.graphics.Color.parseColor("#3B82F6"))
        binding.swipeRefresh.setOnRefreshListener {
            binding.webView.reload()
        }
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            binding.webView.scrollY > 0
        }

        binding.btnMenu.setOnClickListener { anchor ->
            showChromeMenuPopup(anchor)
        }

        binding.downloadBanner.setOnClickListener {
            val pageUrl = binding.webView.url ?: currentPageUrl
            if (YtDlpManager.isSupportedPageUrl(pageUrl)) {
                QualityBottomSheet.showYtDlp(this, pageUrl, currentPageTitle)
            } else if (detectedVideos.isNotEmpty()) {
                QualityBottomSheet.show(this, detectedVideos.toList())
            }
        }

        binding.btnCloseBanner.setOnClickListener {
            bannerDismissedForPage = true
            binding.downloadBanner.visibility = View.GONE
        }
    }

    private fun showChromeMenuPopup(anchor: View) {
        val popupView = LayoutInflater.from(this).inflate(R.layout.popup_chrome_menu, null)
        val popup = android.widget.PopupWindow(
            popupView,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popup.elevation = 20f
        popup.isOutsideTouchable = true

        val btnBack = popupView.findViewById<ImageButton>(R.id.menuBtnBack)
        val btnFwd = popupView.findViewById<ImageButton>(R.id.menuBtnForward)
        val btnRefresh = popupView.findViewById<ImageButton>(R.id.menuBtnRefresh)

        btnBack.alpha = if (binding.webView.canGoBack()) 1f else 0.4f
        btnFwd.alpha = if (binding.webView.canGoForward()) 1f else 0.4f

        btnBack.setOnClickListener {
            if (binding.webView.canGoBack()) binding.webView.goBack()
            popup.dismiss()
        }
        btnFwd.setOnClickListener {
            if (binding.webView.canGoForward()) binding.webView.goForward()
            popup.dismiss()
        }
        popupView.findViewById<ImageButton>(R.id.menuBtnDownloadsIcon).setOnClickListener {
            startActivity(Intent(this, DownloadsActivity::class.java))
            popup.dismiss()
        }
        popupView.findViewById<ImageButton>(R.id.menuBtnExtensionsIcon).setOnClickListener {
            ExtensionsBottomSheet.show(this) { binding.webView.reload() }
            popup.dismiss()
        }
        btnRefresh.setOnClickListener {
            if (binding.progressBar.visibility == View.VISIBLE) {
                binding.webView.stopLoading()
            } else {
                binding.webView.reload()
            }
            popup.dismiss()
        }

        popupView.findViewById<View>(R.id.menuItemNewTab).setOnClickListener {
            tabs.add(BrowserTab(title = "Google", url = "https://www.google.com"))
            activeTabIndex = tabs.lastIndex
            updateTabCount()
            loadInput("https://www.google.com")
            popup.dismiss()
        }
        popupView.findViewById<View>(R.id.menuItemTabs).setOnClickListener {
            showTabsSheet()
            popup.dismiss()
        }
        popupView.findViewById<View>(R.id.menuItemDownloads).setOnClickListener {
            startActivity(Intent(this, DownloadsActivity::class.java))
            popup.dismiss()
        }
        popupView.findViewById<View>(R.id.menuItemExtensions).setOnClickListener {
            ExtensionsBottomSheet.show(this) { binding.webView.reload() }
            popup.dismiss()
        }
        popupView.findViewById<View>(R.id.menuItemClearData).setOnClickListener {
            CookieManager.getInstance().removeAllCookies(null)
            binding.webView.clearCache(true)
            binding.webView.clearHistory()
            android.widget.Toast.makeText(this, "Browsing data cleared", android.widget.Toast.LENGTH_SHORT).show()
            popup.dismiss()
        }
        popupView.findViewById<View>(R.id.menuItemOpenChrome).setOnClickListener {
            val url = binding.webView.url ?: currentPageUrl
            if (url.isNotBlank()) {
                try {
                    val chromeIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                        setPackage("com.android.chrome")
                    }
                    startActivity(chromeIntent)
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                    } catch (_: Exception) {}
                }
            }
            popup.dismiss()
        }

        popup.showAsDropDown(anchor, -480, -anchor.height + 16)
    }

    private fun updateTabCount() {
        binding.tvTabCount.text = tabs.size.toString()
    }

    private fun showTabsSheet() {
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_tabs, null)
        dialog.setContentView(view)

        val rvTabs = view.findViewById<RecyclerView>(R.id.rvTabs)
        rvTabs.layoutManager = androidx.recyclerview.widget.GridLayoutManager(this, 2)

        lateinit var adapter: TabsAdapter
        adapter = TabsAdapter(
            tabs = tabs,
            activeIndex = activeTabIndex,
            onSelect = { index ->
                activeTabIndex = index
                loadInput(tabs[index].url)
                dialog.dismiss()
            },
            onClose = { index ->
                if (tabs.size <= 1) {
                    tabs[0].title = "Google"
                    tabs[0].url = "https://www.google.com"
                    activeTabIndex = 0
                    loadInput("https://www.google.com")
                } else {
                    tabs.removeAt(index)
                    if (activeTabIndex >= tabs.size) activeTabIndex = tabs.lastIndex
                    loadInput(tabs[activeTabIndex].url)
                }
                updateTabCount()
                adapter.updateActive(activeTabIndex)
                adapter.notifyDataSetChanged()
            }
        )
        rvTabs.adapter = adapter

        view.findViewById<MaterialButton>(R.id.btnOpenInChrome).setOnClickListener {
            val url = binding.webView.url ?: currentPageUrl
            if (url.isNotBlank()) {
                try {
                    val chromeIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                        setPackage("com.android.chrome")
                    }
                    startActivity(chromeIntent)
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                    } catch (_: Exception) {
                    }
                }
            }
            dialog.dismiss()
        }

        view.findViewById<MaterialButton>(R.id.btnNewTab).setOnClickListener {
            tabs.add(BrowserTab(title = "Google", url = "https://www.google.com"))
            activeTabIndex = tabs.lastIndex
            updateTabCount()
            loadInput("https://www.google.com")
            dialog.dismiss()
        }

        dialog.show()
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
        val lower = url.lowercase()
        val path = lower.substringBefore("?")
        if (path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".webm") ||
            path.endsWith(".mov") || path.endsWith(".m4v")
        ) {
            return true
        }
        return lower.contains("cdninstagram.com") && lower.contains(".mp4") ||
            lower.contains("fbcdn.net") && lower.contains(".mp4")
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

    private fun isLikelyHomeOrSearchPage(url: String): Boolean {
        return try {
            val uri = android.net.Uri.parse(url)
            val path = (uri.path ?: "").lowercase().trimEnd('/')
            path.isEmpty() || path == "/home" || path == "/trending" ||
                path == "/search" || path == "/results" || path == "/videos/trending" ||
                path == "/videos/recently-added"
        } catch (_: Exception) {
            false
        }
    }

    private fun updateBanner() {
        val pageUrl = binding.webView.url ?: currentPageUrl
        val hasYtDlp = YtDlpManager.isSupportedPageUrl(pageUrl)
        val isHomeOrSearch = isLikelyHomeOrSearchPage(pageUrl)
        if (isHomeOrSearch || (detectedVideos.isEmpty() && !hasYtDlp) || bannerDismissedForPage) {
            binding.downloadBanner.visibility = View.GONE
            return
        }
        binding.tvBannerTitle.text = getString(R.string.download_this_video)
        binding.tvBannerSubtitle.text = if (hasYtDlp) {
            "1080p • 720p • 480p • 360p • Audio (MP3)"
        } else {
            "Up to 1080p • Audio Only available"
        }
        binding.downloadBanner.visibility = View.VISIBLE
    }

    private fun injectVideoDetectorJs() {
        val js = """
            (function() {
                if (window.__bravioVidScan) return;
                window.__bravioVidScan = true;
                var lastHref = location.href;
                function report(src) {
                    if (!src) return;
                    if (src.startsWith('http://') || src.startsWith('https://')) {
                        window.StreamCatchBridge.onVideoFound(src);
                    }
                }
                function scan() {
                    if (location.href !== lastHref) {
                        lastHref = location.href;
                        window.StreamCatchBridge.onUrlChanged(lastHref);
                    }
                    var vids = document.querySelectorAll('video, source');
                    for (var i = 0; i < vids.length; i++) {
                        var v = vids[i];
                        report(v.currentSrc || v.src);
                        if (v.tagName === 'VIDEO' && !v.__bravioHooked) {
                            v.__bravioHooked = true;
                            v.addEventListener('play', function() {
                                report(this.currentSrc || this.src);
                            });
                            v.addEventListener('loadedmetadata', function() {
                                report(this.currentSrc || this.src);
                            });
                        }
                    }
                }
                scan();
                setInterval(scan, 1000);
            })();
        """.trimIndent()
        binding.webView.evaluateJavascript(js, null)
    }

    inner class VideoJsBridge {
        @JavascriptInterface
        fun onUrlChanged(newUrl: String) {
            runOnUiThread {
                if (newUrl.isNotBlank() && newUrl != currentPageUrl) {
                    currentPageUrl = newUrl
                    tabs.getOrNull(activeTabIndex)?.url = newUrl
                    binding.etUrl.setText(newUrl)
                    bannerDismissedForPage = false
                    updateBanner()
                }
            }
        }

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

    private class TabsAdapter(
        private val tabs: List<BrowserTab>,
        private var activeIndex: Int,
        private val onSelect: (Int) -> Unit,
        private val onClose: (Int) -> Unit
    ) : RecyclerView.Adapter<TabsAdapter.VH>() {

        fun updateActive(newIndex: Int) {
            activeIndex = newIndex
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.tvTabTitle)
            val url: TextView = v.findViewById(R.id.tvTabUrl)
            val close: ImageButton = v.findViewById(R.id.btnCloseTab)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tab, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tab = tabs[position]
            val prefix = if (position == activeIndex) "● " else ""
            holder.title.text = "$prefix${tab.title}"
            holder.url.text = tab.url
            holder.itemView.setOnClickListener { onSelect(position) }
            holder.close.setOnClickListener { onClose(position) }
        }

        override fun getItemCount(): Int = tabs.size
    }
}
