package com.tv.douyinlite

import android.content.Context
import android.content.pm.PackageInfo
import androidx.webkit.WebViewCompat

data class WebViewInfo(
    val packageName: String,
    val versionName: String,
    val majorVersion: Int,
    val isSupported: Boolean,
    val isOptimal: Boolean
)

object WebViewVersionChecker {

    private const val MIN_WORKING_MAJOR = 70
    private const val OPTIMAL_MAJOR = 86

    fun inspect(context: Context): WebViewInfo {
        val pkgInfo: PackageInfo? = try {
            WebViewCompat.getCurrentWebViewPackage(context)
        } catch (e: Exception) {
            null
        } ?: fallbackFindWebViewPackage(context)

        if (pkgInfo == null) {
            return WebViewInfo("unknown", "0.0", 0, isSupported = false, isOptimal = false)
        }

        val verName = pkgInfo.versionName ?: "0.0"
        val major = verName.split(".").firstOrNull()?.toIntOrNull() ?: 0
        return WebViewInfo(
            packageName = pkgInfo.packageName,
            versionName = verName,
            majorVersion = major,
            isSupported = major >= MIN_WORKING_MAJOR,
            isOptimal = major >= OPTIMAL_MAJOR
        )
    }

    private fun fallbackFindWebViewPackage(context: Context): PackageInfo? {
        val pm = context.packageManager
        val candidates = listOf(
            "com.google.android.webview",
            "com.android.webview",
            "com.android.chrome"
        )
        for (pkg in candidates) {
            try {
                return pm.getPackageInfo(pkg, 0)
            } catch (_: Exception) {
            }
        }
        return null
    }
}
