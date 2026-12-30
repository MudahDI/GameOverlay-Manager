package com.mudah.gameoverlay

import android.app.Service
import android.content.Intent
import android.os.IBinder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Android Service hosted in Shizuku's user-service process.
 * The AIDL Binder is returned from onBind().
 */
class ShellUserService : Service() {
    private val shellBinder = object : IShizukuShellService.Stub() {
        override fun exec(command: String): Array<String> {
            if (command.isBlank()) return arrayOf("", "Command cannot be blank", "2")

            return try {
                val process = ProcessBuilder("/system/bin/sh", "-c", command)
                    .redirectErrorStream(false)
                    .start()

                val readers = Executors.newFixedThreadPool(2)
                try {
                    val stdout = readers.submit<String> {
                        process.inputStream.bufferedReader().use { it.readText() }
                    }
                    val stderr = readers.submit<String> {
                        process.errorStream.bufferedReader().use { it.readText() }
                    }

                    if (!process.waitFor(30, TimeUnit.SECONDS)) {
                        process.destroy()
                        if (!process.waitFor(500, TimeUnit.MILLISECONDS)) process.destroyForcibly()
                        arrayOf(
                            runCatching { stdout.get(2, TimeUnit.SECONDS) }.getOrDefault(""),
                            runCatching { stderr.get(2, TimeUnit.SECONDS) }.getOrDefault("Command timed out"),
                            "124"
                        )
                    } else {
                        arrayOf(
                            stdout.get(5, TimeUnit.SECONDS),
                            stderr.get(5, TimeUnit.SECONDS),
                            process.exitValue().toString()
                        )
                    }
                } finally {
                    readers.shutdownNow()
                }
            } catch (e: Exception) {
                arrayOf("", e.message ?: e.javaClass.simpleName, "1")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = shellBinder
}
