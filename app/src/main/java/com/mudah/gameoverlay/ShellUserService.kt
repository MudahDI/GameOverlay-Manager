package com.mudah.gameoverlay

import android.app.Service
import android.content.Intent
import android.os.IBinder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

class ShellUserService : Service() {
    private val binder = object : IShizukuShellService.Stub() {
        override fun exec(command: String): Array<String> {
            val process = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(false)
                .start()
            val stdout = process.inputStream.bufferedReader().use(BufferedReader::readText)
            val stderr = process.errorStream.bufferedReader().use(BufferedReader::readText)
            val finished = process.waitFor(30, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return arrayOf(stdout, "$stderr\nCommand timed out", "124")
            }
            return arrayOf(stdout, stderr, process.exitValue().toString())
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
}