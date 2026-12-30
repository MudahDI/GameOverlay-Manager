package com.mudah.gameoverlay

import com.mudah.gameoverlay.IShizukuShellService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Shizuku UserService must itself be an AIDL Binder, not an Android Service.
 * It is instantiated by Shizuku in the shell process.
 */
class ShellUserService : IShizukuShellService.Stub() {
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
