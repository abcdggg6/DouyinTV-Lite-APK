package com.tv.douyinlite

import android.content.ComponentCallbacks2
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError

data class WebUiState(
    val isMenuOpen: Boolean = false,
    val isLoginPage: Boolean = false,
    val isSubPage: Boolean = false,
    val isCaptchaVisible: Boolean = false,
    val hasActiveVideo: Boolean = false
)

class MainActivity : AppCompatActivity() {

    private lateinit var geckoView: GeckoView
    private lateinit var cursorOverlay: TvCursorOverlay
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingHint: TextView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorTitle: TextView
    private lateinit var errorDesc: TextView
    private lateinit var btnRetry: Button
    private lateinit var btnClearCache: Button

    private lateinit var geckoRuntime: GeckoRuntime
    private var geckoSession: GeckoSession? = null
    private var builtInExtension: WebExtension? = null
    private var activePort: WebExtension.Port? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var uiState = WebUiState()

    private var currentUrl: String = DOUYIN_HOME_URL
    private var lastBackPressTime = 0L
    private var lastSwitchKeyTime = 0L
    private var lastCookieResetTime = 0L
    private var pageLoadTimeoutRunnable: Runnable? = null

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            val obj = message as? JSONObject ?: return
            handleJsMessage(obj)
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (activePort == port) {
                activePort = null
            }
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            activePort = port
            port.setDelegate(portDelegate)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        initViews()
        applyImmersiveFullscreen()
        bootGeckoEngine()
    }

    private fun initViews() {
        geckoView = findViewById(R.id.gecko_view)
        cursorOverlay = findViewById(R.id.tv_cursor_overlay)
        loadingOverlay = findViewById(R.id.loading_overlay)
        loadingHint = findViewById(R.id.tv_loading_hint)
        errorOverlay = findViewById(R.id.error_overlay)
        errorTitle = findViewById(R.id.tv_error_title)
        errorDesc = findViewById(R.id.tv_error_desc)
        btnRetry = findViewById(R.id.btn_retry)
        btnClearCache = findViewById(R.id.btn_clear_cache)

        btnRetry.setOnClickListener {
            hideErrorOverlay()
            showLoadingOverlay("正在重新连接抖音...")
            if (geckoSession == null) {
                createAndOpenSession(DOUYIN_HOME_URL)
            } else {
                startPageTimeoutGuard()
                geckoSession?.loadUri(DOUYIN_HOME_URL)
            }
        }

        btnClearCache.setOnClickListener {
            clearCacheAndReload(clearCookies = false)
        }
    }

    private fun bootGeckoEngine() {
        geckoRuntime = (application as DouyinTvApp).getOrCreateGeckoRuntime()
        geckoRuntime.webExtensionController
            .ensureBuiltIn(EXTENSION_URI, EXTENSION_ID)
            .accept(
                { extension ->
                    builtInExtension = extension
                    mainHandler.post {
                        createAndOpenSession(DOUYIN_HOME_URL)
                    }
                },
                { err ->
                    Log.e(TAG, "Built-in extension load failed", err)
                    mainHandler.post {
                        createAndOpenSession(DOUYIN_HOME_URL)
                    }
                }
            )
    }

    private fun createAndOpenSession(targetUrl: String) {
        closeSessionSafely()

        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .useTrackingProtection(false)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .userAgentOverride(DESKTOP_FIREFOX_UA)
            .build()

        val session = GeckoSession(settings)

        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission
            ): GeckoResult<Int>? {
                return GeckoResult.fromValue(
                    GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                )
            }
        }

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny>? {
                val url = request.uri
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                if (url.contains("live.douyin.com") || url.contains("/webcast/")) {
                    showToast("已自动拦截直播间")
                    session.loadUri(DOUYIN_HOME_URL)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                if (url.contains("creator.douyin.com") || url.contains("douyin.com/download")) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                    session.loadUri(url)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                if (uri != null && uri.contains("douyin.com")) {
                    mainHandler.post {
                        cancelPageTimeoutGuard()
                        showErrorOverlay(
                            getString(R.string.network_error_title),
                            "网络错误码: ${error.code} — ${getString(R.string.network_error_desc)}"
                        )
                    }
                }
                return null
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                currentUrl = url
                mainHandler.post {
                    startPageTimeoutGuard()
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                mainHandler.post {
                    cancelPageTimeoutGuard()
                    if (success) {
                        mainHandler.postDelayed({ hideLoadingOverlay() }, 350L)
                    }
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) {
                Log.e(TAG, "Gecko content process crashed, auto recovering...")
                recoverSession()
            }

            override fun onKill(session: GeckoSession) {
                Log.e(TAG, "Gecko content process killed by low memory, auto recovering...")
                recoverSession()
            }
        }

        session.open(geckoRuntime)

        builtInExtension?.let { ext ->
            session.webExtensionController.setMessageDelegate(ext, messageDelegate, NATIVE_APP_ID)
        }

        geckoView.setSession(session)
        geckoSession = session

        startPageTimeoutGuard()
        session.loadUri(targetUrl)
    }

    private fun recoverSession() {
        val resumeUrl = currentUrl.takeIf { it.startsWith("https://www.douyin.com") } ?: DOUYIN_HOME_URL
        mainHandler.post {
            cursorOverlay.deactivate(null)
            showToast("播放器内核内存回收中，正在自动恢复...")
            showLoadingOverlay("正在自动恢复播放...")
            createAndOpenSession(resumeUrl)
        }
    }

    private fun closeSessionSafely() {
        activePort = null
        try {
            geckoView.releaseSession()
        } catch (_: Exception) {
        }
        try {
            geckoSession?.close()
        } catch (_: Exception) {
        }
        geckoSession = null
    }

    private fun handleJsMessage(obj: JSONObject) {
        when (obj.optString("type")) {
            "SYNC_STATE" -> {
                uiState = WebUiState(
                    isMenuOpen = obj.optBoolean("isMenuOpen", false),
                    isLoginPage = obj.optBoolean("isLoginPage", false),
                    isSubPage = obj.optBoolean("isSubPage", false),
                    isCaptchaVisible = obj.optBoolean("isCaptchaVisible", false),
                    hasActiveVideo = obj.optBoolean("hasActiveVideo", false)
                )
            }
            "TOAST" -> {
                val msg = obj.optString("msg", "")
                if (msg.isNotBlank()) showToast(msg)
            }
            "LOGIN_SUCCESS" -> {
                mainHandler.post {
                    if (cursorOverlay.isActive) {
                        cursorOverlay.deactivate(geckoView)
                    }
                    showToast("登录成功，已自动保存登录状态")
                }
            }
            "LOGIN_INVALID" -> {
                val now = System.currentTimeMillis()
                if (now - lastCookieResetTime >= 30_000L) {
                    lastCookieResetTime = now
                    clearCacheAndReload(clearCookies = true)
                }
            }
            "CAPTCHA_STATE" -> {
                val visible = obj.optBoolean("visible", false)
                val ratioX = obj.optDouble("ratioX", 0.42).toFloat()
                val ratioY = obj.optDouble("ratioY", 0.62).toFloat()
                val isSlider = obj.optBoolean("isSlider", true)
                mainHandler.post {
                    if (visible) {
                        if (!cursorOverlay.isActive) {
                            val mode = if (isSlider) {
                                TvCursorOverlay.CursorMode.DRAG_SLIDER
                            } else {
                                TvCursorOverlay.CursorMode.CLICK
                            }
                            val hint = if (isSlider) "检测到风控滑块验证" else "检测到安全点选验证"
                            cursorOverlay.activate(mode, ratioX, ratioY, hint)
                            showToast("已自动启用遥控器验证光标，按【确认】键操作")
                        }
                    } else if (cursorOverlay.isActive) {
                        cursorOverlay.deactivate(geckoView)
                        showToast("安全验证已通过")
                    }
                }
            }
            "TOGGLE_CURSOR" -> toggleVirtualCursor()
            "RELOAD" -> {
                mainHandler.post {
                    hideErrorOverlay()
                    showLoadingOverlay("正在重新加载...")
                    geckoSession?.reload() ?: createAndOpenSession(DOUYIN_HOME_URL)
                }
            }
            "CLEAR_CACHE" -> clearCacheAndReload(clearCookies = false)
            "EXIT" -> exitApp()
        }
    }

    private fun clearCacheAndReload(clearCookies: Boolean) {
        mainHandler.post {
            hideErrorOverlay()
            showLoadingOverlay(if (clearCookies) "登录状态已失效，正在重置..." else "正在清理缓存并刷新...")
            val flags = if (clearCookies) {
                StorageController.ClearFlags.ALL
            } else {
                StorageController.ClearFlags.ALL_CACHES
            }
            try {
                geckoRuntime.storageController.clearData(flags).accept(
                    {
                        mainHandler.post {
                            geckoSession?.loadUri(DOUYIN_HOME_URL) ?: createAndOpenSession(DOUYIN_HOME_URL)
                        }
                    },
                    {
                        mainHandler.post {
                            geckoSession?.loadUri(DOUYIN_HOME_URL) ?: createAndOpenSession(DOUYIN_HOME_URL)
                        }
                    }
                )
            } catch (_: Exception) {
                geckoSession?.loadUri(DOUYIN_HOME_URL) ?: createAndOpenSession(DOUYIN_HOME_URL)
            }
        }
    }

    private fun toggleVirtualCursor() {
        mainHandler.post {
            if (cursorOverlay.isActive) {
                cursorOverlay.deactivate(geckoView)
                showToast("已关闭虚拟光标")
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
            toggleVirtualCursor()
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
            KeyEvent.KEYCODE_DPAD_LEFT -> cursorOverlay.moveBy(-step, 0f, geckoView)
            KeyEvent.KEYCODE_DPAD_RIGHT -> cursorOverlay.moveBy(step, 0f, geckoView)
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!cursorOverlay.isHolding) cursorOverlay.moveBy(0f, -step, geckoView)
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!cursorOverlay.isHolding) cursorOverlay.moveBy(0f, step, geckoView)
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (repeat == 0) {
                    cursorOverlay.onOkPressed(geckoView)
                }
            }
            KeyEvent.KEYCODE_MENU -> {
                if (repeat == 0) {
                    cursorOverlay.toggleMode(geckoView)
                    val modeName = if (cursorOverlay.mode == TvCursorOverlay.CursorMode.DRAG_SLIDER) {
                        "已切换：滑块拖拽模式"
                    } else {
                        "已切换：点选点击模式"
                    }
                    showToast(modeName)
                }
            }
            KeyEvent.KEYCODE_BACK -> {
                if (repeat == 0) {
                    if (!cursorOverlay.cancelHoldIfNeeded(geckoView)) {
                        cursorOverlay.deactivate(geckoView)
                        showToast("已退出虚拟光标模式")
                    } else {
                        showToast("已取消当前滑块拖拽")
                    }
                }
            }
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    private fun dispatchKeyToJs(keyName: String) {
        try {
            val payload = JSONObject().put("type", "KEY").put("key", keyName)
            activePort?.postMessage(payload)
        } catch (e: Exception) {
            Log.e(TAG, "postMessage failed", e)
        }
    }

    private fun isKeyThrottled(intervalMs: Long): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastSwitchKeyTime < intervalMs) return true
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
            exitApp()
        } else {
            lastBackPressTime = now
            showToast(getString(R.string.press_back_again_exit))
        }
    }

    private fun exitApp() {
        mainHandler.post {
            closeSessionSafely()
            finish()
            Process.killProcess(Process.myPid())
        }
    }

    private fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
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
        try {
            activePort?.postMessage(JSONObject().put("type", "PURGE_MEMORY").put("aggressive", true))
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveFullscreen()
        geckoSession?.setActive(true)
    }

    override fun onPause() {
        super.onPause()
        geckoSession?.setActive(false)
    }

    override fun onDestroy() {
        cancelPageTimeoutGuard()
        closeSessionSafely()
        super.onDestroy()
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
                    "加载超时（超过 30 秒未响应），请按【确认】键重试"
                )
            }
        }
        pageLoadTimeoutRunnable = task
        mainHandler.postDelayed(task, 30_000L)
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
        private const val TAG = "DouyinTvGecko"
        private const val DOUYIN_HOME_URL = "https://www.douyin.com/?recommend=1"
        private const val EXTENSION_URI = "resource://android/assets/extensions/douyintv/"
        private const val EXTENSION_ID = "douyintv@tv.douyinlite"
        private const val NATIVE_APP_ID = "DouyinTVBridge"

        private const val DESKTOP_FIREFOX_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:120.0) Gecko/20100101 Firefox/120.0"
    }
}
