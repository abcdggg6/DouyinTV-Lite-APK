package com.tv.douyinlite

import android.webkit.JavascriptInterface
import org.json.JSONObject

data class WebUiState(
    val isMenuOpen: Boolean = false,
    val isLoginPage: Boolean = false,
    val isSubPage: Boolean = false,
    val isCaptchaVisible: Boolean = false,
    val hasActiveVideo: Boolean = false
)

interface TvBridgeHost {
    fun onWebStateChanged(state: WebUiState)
    fun onLoginDetected()
    fun onLoginInvalidDetected()
    fun onCaptchaStateChanged(visible: Boolean, sliderRatioX: Float, sliderRatioY: Float, isSlider: Boolean)
    fun onToggleVirtualCursor()
    fun onShowToast(message: String)
    fun onToggleHardwareAcceleration()
    fun onRequestReload()
    fun onRequestExit()
    fun isHardwareAccelerationEnabled(): Boolean
}

class TvJsBridge(private val host: TvBridgeHost) {

    @JavascriptInterface
    fun syncState(jsonStr: String) {
        try {
            val obj = JSONObject(jsonStr)
            val state = WebUiState(
                isMenuOpen = obj.optBoolean("isMenuOpen", false),
                isLoginPage = obj.optBoolean("isLoginPage", false),
                isSubPage = obj.optBoolean("isSubPage", false),
                isCaptchaVisible = obj.optBoolean("isCaptchaVisible", false),
                hasActiveVideo = obj.optBoolean("hasActiveVideo", false)
            )
            host.onWebStateChanged(state)
        } catch (_: Exception) {
        }
    }

    @JavascriptInterface
    fun onLoginSuccess() {
        host.onLoginDetected()
    }

    @JavascriptInterface
    fun onLoginInvalid() {
        host.onLoginInvalidDetected()
    }

    @JavascriptInterface
    fun onCaptchaState(visible: Boolean, ratioX: Float, ratioY: Float, isSlider: Boolean) {
        host.onCaptchaStateChanged(visible, ratioX, ratioY, isSlider)
    }

    @JavascriptInterface
    fun toggleVirtualCursor() {
        host.onToggleVirtualCursor()
    }

    @JavascriptInterface
    fun showToast(msg: String) {
        if (msg.isNotBlank()) {
            host.onShowToast(msg)
        }
    }

    @JavascriptInterface
    fun toggleHardwareAccel() {
        host.onToggleHardwareAcceleration()
    }

    @JavascriptInterface
    fun isHwAccelEnabled(): Boolean {
        return host.isHardwareAccelerationEnabled()
    }

    @JavascriptInterface
    fun reloadPage() {
        host.onRequestReload()
    }

    @JavascriptInterface
    fun exitApp() {
        host.onRequestExit()
    }
}
