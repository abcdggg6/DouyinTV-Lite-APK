package com.tv.douyinlite

import android.app.Application
import android.os.Process
import android.util.Log
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DouyinTvApp : Application() {

    private var runtime: GeckoRuntime? = null

    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
    }

    @Synchronized
    fun getOrCreateGeckoRuntime(): GeckoRuntime {
        val existing = runtime
        if (existing != null) return existing

        val settings = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .consoleOutput(BuildConfig.DEBUG)
            .build()

        val created = GeckoRuntime.create(applicationContext, settings)
        runtime = created
        return created
    }

    private fun installCrashHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                writeCrashLog(thread, throwable)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to write crash log", e)
            }
            if (defaultHandler != null && BuildConfig.DEBUG) {
                defaultHandler.uncaughtException(thread, throwable)
            } else {
                Process.killProcess(Process.myPid())
                System.exit(1)
            }
        }
    }

    private fun writeCrashLog(thread: Thread, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
        val logText = buildString {
            append("========== CRASH $timestamp ==========\n")
            append("Thread: ${thread.name}\n")
            append("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
            append(sw.toString())
            append("\n\n")
        }
        val logDir = getExternalFilesDir("logs") ?: filesDir
        if (!logDir.exists()) logDir.mkdirs()
        val logFile = File(logDir, "douyin_tv_crash.log")
        if (logFile.exists() && logFile.length() > 512 * 1024) {
            logFile.writeText(logText)
        } else {
            logFile.appendText(logText)
        }
        Log.e(TAG, logText)
    }

    companion object {
        private const val TAG = "DouyinTvApp"
    }
}
