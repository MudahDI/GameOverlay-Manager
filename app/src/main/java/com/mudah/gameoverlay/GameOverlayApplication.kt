package com.mudah.gameoverlay

import android.app.Application
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.system.exitProcess

class GameOverlayApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val stack = StringWriter().also { writer ->
                    PrintWriter(writer).use { it.println(throwable.stackTraceToString()) }
                }.toString()
                val timestamp = SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss z",
                    Locale.US
                ).format(Date())

                val report = buildString {
                    appendLine("GameOverlay Manager crash report")
                    appendLine("Time: $timestamp")
                    appendLine("App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
                    appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                    appendLine("Thread: ${thread.name}")
                    appendLine()
                    append(stack)
                }

                FileOutputStream(File(filesDir, CRASH_REPORT_FILE), false).use {
                    it.write(report.toByteArray(Charsets.UTF_8))
                    it.fd.sync()
                }
            }

            if (previousHandler != null) {
                previousHandler.uncaughtException(thread, throwable)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
        }
    }

    companion object {
        const val CRASH_REPORT_FILE = "last_crash.txt"
    }
}
