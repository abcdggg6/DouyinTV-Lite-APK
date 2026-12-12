package com.tv.douyinlite

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayInputStream

class MainActivity : AppCompatActivity(), TvBridgeHost {

    private lateinit var webViewContainer: FrameLayout
    private lateinit var cursorOverlay: TvCursorOverlay
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingHint: TextView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorTitle: TextView
    private lateinit var errorDesc: TextView
    private lateinit var btnRetry: Button
    private lateinit var btnToggleHw: Button

    private var webView: WebView? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var uiState = WebUiState()

    private var cachedInjectCssB64: String = ""
    private var cachedInjectJs: String = ""

    private var lastBackPressTime = 0L
    private var lastSwitchKeyTime = 0L
    private var lastCookieInvalidResetTime = 0L
    private var pageLoadTimeoutRunnable: Runnable? = null

    private val prefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        initViews()
        applyImmersiveFullscreen()
        preloadAssets()
        checkWebViewAndBoot()
    }

    private fun initViews() {
        webViewContainer = findViewById(R.id.webview_container)
        cursorOverlay = findViewById(R.id.tv_cursor_overlay)
        loadingOverlay = findViewById(R.id.loading_overlay)
        loadingHint = findViewById(R.id.tv_loading_hint)
        errorOverlay = findViewById(R.id.error_overlay)
        errorTitle = findViewById(R.id.tv_error_title)
        errorDesc = findViewById(R.id.tv_error_desc)
        btnRetry = findViewById(R.id.btn_retry)
        btnToggleHw = findViewById(R.id.btn_toggle_hw)

        btnRetry.setOnClickListener {
            hideErrorOverlay()
            showLoadingOverlay("正在重新连接抖音...")
            if (webView == null) {
                createAndAttachWebView(DOUYIN_HOME_URL)
            } else {
                webView?.loadUrl(DOUYIN_HOME_URL)
            }
        }

        btnToggleHw.setOnClickListener {
            onToggleHardwareAcceleration()
        }
    }

    private fun preloadAssets() {
        try {
            val cssRaw = assets.open("tv_inject.css").bufferedReader(Charsets.UTF_8).use { it.readText() }
            cachedInjectCssB64 = Base64.encodeToString(cssRaw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            cachedInjectJs = assets.open("tv_inject.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load assets", e)
        }
    }

    private fun checkWebViewAndBoot() {
        val info = WebViewVersionChecker.inspect(this)
        Log.i(TAG, "Detected WebView: ${info.packageName} v${info.versionName} (major=${info.majorVersion})")

        if (!info.isSupported) {
            AlertDialog.Builder(this)
                .setTitle("系统 WebView 内核版本过低")
                .setMessage(
                    "检测到当前电视内置 WebView 版本为 ${info.versionName}（${info.packageName}），" +
                        "版本过低会导致抖音网页白屏或脚本无法运行。\n\n" +
                        "建议方案：\n" +
                        "1. 在电脑下载 Android System WebView（armeabi-v7a / Chrome 95~109 版本）APK；\n" +
                        "2. 通过 U盘 或 ADB 安装到电视后重启本应用。"
                )
                .setCancelable(false)
                .setPositiveButton("仍然尝试运行") { dialog, _ ->
                    dialog.dismiss()
                    createAndAttachWebView(DOUYIN_HOME_URL)
                }
                .setNegativeButton("退出应用") { _, _ ->
                    onRequestExit()
                }
                .show()
        } else {
            if (!info.isOptimal) {
                Toast.makeText(
                    this,
                    "当前 WebView 版本(${info.majorVersion})较旧，如遇卡顿建议升级系统 WebView",
                    Toast.LENGTH_LONG
                ).show()
            }
            createAndAttachWebView(DOUYIN_HOME_URL)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createAndAttachWebView(targetUrl: String) {
        destroyWebViewSafely()
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        val wv = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isHorizontalScrollBarEnabled = false
            isVerticalScrollBarEnabled = false

            val hwEnabled = isHardwareAccelerationEnabled()
            setLayerType(
                if (hwEnabled) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_SOFTWARE,
                null
            )
        }

        configureWebSettings(wv)
        configureCookies(wv)

        wv.addJavascriptInterface(TvJsBridge(this), "TVBridge")
        wv.webViewClient = createWebViewClient()
        wv.webChromeClient = createWebChromeClient()

        webViewContainer.addView(wv)
        webView = wv

        startPageTimeoutGuard()
        wv.loadUrl(targetUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebSettings(wv: WebView) {
        val settings = wv.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.userAgentString = DESKTOP_CHROME_UA

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.safeBrowsingEnabled = false
        }
    }

    private fun configureCookies(wv: WebView) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)
    }

    private fun createWebViewClient(): WebViewClient {
        return object : WebViewClient() {

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    Log.d(TAG, "Blocked custom scheme: $url")
                    return true
                }
                if (url.contains("live.douyin.com") || url.contains("/webcast/")) {
                    onShowToast("已自动拦截直播间")
                    view?.loadUrl(DOUYIN_HOME_URL)
                    return true
                }
                if (url.contains("creator.douyin.com") || url.contains("douyin.com/download")) {
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (isBlockedUrl(url)) {
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                startPageTimeoutGuard()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                cancelPageTimeoutGuard()
                injectTvScripts(view)
                mainHandler.postDelayed({
                    hideLoadingOverlay()
                }, 400)
                CookieManager.getInstance().flush()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    cancelPageTimeoutGuard()
                    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error?.errorCode else -1
                    showErrorOverlay(
                        getString(R.string.network_error_title),
                        "错误码: $code — ${getString(R.string.network_error_desc)}"
                    )
                }
            }

            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                val crashed = detail?.didCrash() ?: true
                Log.e(TAG, "WebView render process gone! didCrash=$crashed")
                val lastUrl = view?.url?.takeIf { it.startsWith("https://www.douyin.com") } ?: DOUYIN_HOME_URL
                mainHandler.post {
                    cursorOverlay.deactivate(null)
                    onShowToast("播放器内核内存回收中，正在自动恢复...")
                    showLoadingOverlay("正在自动恢复播放...")
                    createAndAttachWebView(lastUrl)
                }
                return true
            }
        }
    }

    private fun createWebChromeClient(): WebChromeClient {
        return object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (BuildConfig.DEBUG && consoleMessage != null) {
                    Log.d("WebConsole", "[${consoleMessage.messageLevel()}] ${consoleMessage.message()}")
                }
                return true
            }
        }
    }

    private fun isBlockedUrl(url: String): Boolean {
        val lower = url.lowercase()
        return BLOCKED_URL_KEYWORDS.any { lower.contains(it) }
    }

    private fun injectTvScripts(view: WebView?) {
        if (view == null || cachedInjectCssB64.isEmpty() || cachedInjectJs.isEmpty()) return
        val bootstrapJs = """
            (function() {
                try {
                    var styleId = 'douyin-tv-inject-css';
                    var existing = document.getElementById(styleId);
                    var cssText = decodeURIComponent(escape(window.atob('$cachedInjectCssB64')));
                    if (!existing) {
                        var style = document.createElement('style');
                        style.id = styleId;
                        style.type = 'text/css';
                        style.appendChild(document.createTextNode(cssText));
                        (document.head || document.documentElement).appendChild(style);
                    } else {
                        existing.textContent = cssText;
                    }
                } catch (e) {
                    console.error('CSS inject error', e);
                }
            })();
        """.trimIndent()

        view.evaluateJavascript(bootstrapJs, null)
        view.evaluateJavascript(cachedInjectJs, null)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (errorOverlay.visibility == View.VISIBLE) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) {
                handleExitConfirm()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (cursorOverlay.isActive) {
            return handleCursorOverlayKey(event)
        }

        val keyCode = event.keyCode
        val isHandledKey = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_BACK -> true
            else -> false
        }

        if (!isHandledKey) {
            return super.dispatchKeyEvent(event)
        }

        if (event.action != KeyEvent.ACTION_DOWN) {
            return true
        }

        if (uiState.isLoginPage && keyCode == KeyEvent.KEYCODE_MENU) {
            onToggleVirtualCursor()
            return true
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!uiState.isMenuOpen && !uiState.isSubPage && isKeyThrottled(320L)) return true
                dispatchKeyToJs("UP")
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!uiState.isMenuOpen && !uiState.isSubPage && isKeyThrottled(320L)) return true
                dispatchKeyToJs("DOWN")
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> dispatchKeyToJs("LEFT")
            KeyEvent.KEYCODE_DPAD_RIGHT -> dispatchKeyToJs("RIGHT")
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> dispatchKeyToJs("OK")
            KeyEvent.KEYCODE_MENU -> dispatchKeyToJs("MENU")
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> dispatchKeyToJs("PLAY_PAUSE")
            KeyEvent.KEYCODE_BACK -> handleBackKey()
        }
        return true
    }

    private fun handleCursorOverlayKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) {
            return true
        }
        val repeat = event.repeatCount
        val step = if (cursorOverlay.isHolding) {
            when {
                repeat == 0 -> 8f
                repeat < 4 -> 18f
                else -> 28f
            }
        } else {
            when {
                repeat == 0 -> 14f
                repeat < 4 -> 26f
                else -> 44f
            }
        }

        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> cursorOverlay.moveBy(-step, 0f, webView)
            KeyEvent.KEYCODE_DPAD_RIGHT -> cursorOverlay.moveBy(step, 0f, webView)
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!cursorOverlay.isHolding) cursorOverlay.moveBy(0f, -step, webView)
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!cursorOverlay.isHolding) cursorOverlay.moveBy(0f, step, webView)
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (repeat == 0) {
                    cursorOverlay.onOkPressed(webView)
                }
            }
            KeyEvent.KEYCODE_MENU -> {
                if (repeat == 0) {
                    cursorOverlay.toggleMode(webView)
                    val modeName = if (cursorOverlay.mode == TvCursorOverlay.CursorMode.DRAG_SLIDER) {
                        "已切换：滑块拖拽模式"
                    } else {
                        "已切换：点选点击模式"
                    }
                    onShowToast(modeName)
                }
            }
            KeyEvent.KEYCODE_BACK -> {
                if (repeat == 0) {
                    if (!cursorOverlay.cancelHoldIfNeeded(webView)) {
                        cursorOverlay.deactivate(webView)
                        onShowToast("已退出虚拟光标模式")
                    } else {
                        onShowToast("已取消当前滑块拖拽")
                    }
                }
            }
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    private fun isKeyThrottled(intervalMs: Long): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastSwitchKeyTime < intervalMs) {
            return true
        }
        lastSwitchKeyTime = now
        return false
    }

    private fun handleBackKey() {
        if (uiState.isMenuOpen || uiState.isSubPage) {
            dispatchKeyToJs("BACK")
            return
        }
        handleExitConfirm()
    }

    private fun handleExitConfirm() {
        val now = System.currentTimeMillis()
        if (now - lastBackPressTime < 2000L) {
            onRequestExit()
        } else {
            lastBackPressTime = now
            onShowToast(getString(R.string.press_back_again_exit))
        }
    }

    private fun dispatchKeyToJs(keyName: String) {
        val wv = webView ?: return
        wv.evaluateJavascript("window.__TV_ENGINE__ && window.__TV_ENGINE__.onKey('$keyName');", null)
    }

    override fun onWebStateChanged(state: WebUiState) {
        uiState = state
    }

    override fun onLoginDetected() {
        mainHandler.post {
            if (cursorOverlay.isActive) {
                cursorOverlay.deactivate(webView)
            }
            CookieManager.getInstance().flush()
            Toast.makeText(this, "登录成功，状态已保存", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onLoginInvalidDetected() {
        val now = System.currentTimeMillis()
        if (now - lastCookieInvalidResetTime < 30_000L) {
            Log.w(TAG, "Login reset suppressed by circuit breaker")
            return
        }
        lastCookieInvalidResetTime = now
        mainHandler.post {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies {
                cm.flush()
                Toast.makeText(this, "登录状态已失效，请重新扫码登录", Toast.LENGTH_LONG).show()
                webView?.loadUrl(DOUYIN_HOME_URL)
            }
        }
    }

    override fun onCaptchaStateChanged(
        visible: Boolean,
        sliderRatioX: Float,
        sliderRatioY: Float,
        isSlider: Boolean
    ) {
        mainHandler.post {
            if (visible) {
                if (!cursorOverlay.isActive) {
                    val mode = if (isSlider) {
                        TvCursorOverlay.CursorMode.DRAG_SLIDER
                    } else {
                        TvCursorOverlay.CursorMode.CLICK
                    }
                    val hint = if (isSlider) "检测到风控滑块验证" else "检测到安全点选验证"
                    cursorOverlay.activate(mode, sliderRatioX, sliderRatioY, hint)
                    Toast.makeText(this, "已自动启用遥控器验证光标，按【确认】键操作", Toast.LENGTH_LONG).show()
                }
            } else {
                if (cursorOverlay.isActive) {
                    cursorOverlay.deactivate(webView)
                    CookieManager.getInstance().flush()
                    Toast.makeText(this, "安全验证已通过", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onToggleVirtualCursor() {
        mainHandler.post {
            if (cursorOverlay.isActive) {
                cursorOverlay.deactivate(webView)
                Toast.makeText(this, "已关闭虚拟光标", Toast.LENGTH_SHORT).show()
            } else {
                cursorOverlay.activate(
                    TvCursorOverlay.CursorMode.DRAG_SLIDER,
                    0.42f,
                    0.62f,
                    "手动虚拟光标"
                )
            }
        }
    }

    override fun onShowToast(message: String) {
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onToggleHardwareAcceleration() {
        val next = !isHardwareAccelerationEnabled()
        prefs.edit().putBoolean(KEY_HW_ACCEL, next).apply()
        mainHandler.post {
            val modeText = if (next) "硬件加速渲染" else "软件兼容渲染（防花屏）"
            Toast.makeText(this, "已切换为$modeText，正在刷新...", Toast.LENGTH_SHORT).show()
            hideErrorOverlay()
            showLoadingOverlay("正在应用渲染配置...")
            val currentUrl = webView?.url ?: DOUYIN_HOME_URL
            createAndAttachWebView(currentUrl)
        }
    }

    override fun isHardwareAccelerationEnabled(): Boolean {
        return prefs.getBoolean(KEY_HW_ACCEL, true)
    }

    override fun onRequestReload() {
        mainHandler.post {
            hideErrorOverlay()
            showLoadingOverlay("正在重新加载...")
            webView?.reload() ?: createAndAttachWebView(DOUYIN_HOME_URL)
        }
    }

    override fun onRequestExit() {
        mainHandler.post {
            CookieManager.getInstance().flush()
            destroyWebViewSafely()
            finish()
            Process.killProcess(Process.myPid())
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            triggerMemoryCleanup()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        triggerMemoryCleanup()
    }

    private fun triggerMemoryCleanup() {
        mainHandler.post {
            webView?.clearCache(false)
            webView?.evaluateJavascript(
                "window.__TV_ENGINE__ && window.__TV_ENGINE__.purgeMemory(true);",
                null
            )
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        webView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveFullscreen()
        webView?.onResume()
    }

    override fun onStop() {
        super.onStop()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        cancelPageTimeoutGuard()
        CookieManager.getInstance().flush()
        destroyWebViewSafely()
        super.onDestroy()
    }

    private fun destroyWebViewSafely() {
        webView?.let { wv ->
            try {
                wv.stopLoading()
                wv.removeJavascriptInterface("TVBridge")
                wv.loadUrl("about:blank")
                wv.clearHistory()
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            } catch (_: Exception) {
            }
        }
        webView = null
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveFullscreen() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
            )
    }

    private fun startPageTimeoutGuard() {
        cancelPageTimeoutGuard()
        val task = Runnable {
            if (loadingOverlay.visibility == View.VISIBLE) {
                showErrorOverlay(
                    getString(R.string.network_error_title),
                    "加载超时（超过 20 秒未响应），请按【确认】键重试"
                )
            }
        }
        pageLoadTimeoutRunnable = task
        mainHandler.postDelayed(task, 20_000L)
    }

    private fun cancelPageTimeoutGuard() {
        pageLoadTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        pageLoadTimeoutRunnable = null
    }

    private fun showLoadingOverlay(hint: String) {
        loadingHint.text = hint
        loadingOverlay.visibility = View.VISIBLE
    }

    private fun hideLoadingOverlay() {
        loadingOverlay.visibility = View.GONE
    }

    private fun showErrorOverlay(title: String, desc: String) {
        hideLoadingOverlay()
        errorTitle.text = title
        errorDesc.text = desc
        errorOverlay.visibility = View.VISIBLE
        btnRetry.requestFocus()
    }

    private fun hideErrorOverlay() {
        errorOverlay.visibility = View.GONE
    }

    companion object {
        private const val TAG = "DouyinTvMain"
        private const val PREFS_NAME = "douyin_tv_prefs"
        private const val KEY_HW_ACCEL = "hw_accel_enabled"
        private const val DOUYIN_HOME_URL = "https://www.douyin.com/?recommend=1"

        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        private val BLOCKED_URL_KEYWORDS = listOf(
            "mon.zijieapi.com",
            "mcs.snssdk.com",
            "log.snssdk.com",
            "webcast.amemv.com",
            "live.douyin.com",
            "download.douyin.com",
            "/aweme/v1/web/im/",
            "doubao.com",
            "pangle-ads"
        )
    }
}
