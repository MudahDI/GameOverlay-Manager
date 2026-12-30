package com.mudah.gameoverlay.data

import android.content.Context
import android.content.pm.PackageManager
import com.mudah.gameoverlay.model.ShizukuStatus
import com.mudah.gameoverlay.model.ShellResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

class ShizukuManager(private val context: Context) {
    companion object { private const val REQUEST_CODE = 4107 }

    private val _status = MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()
    private val executionMutex = Mutex()

    private val binderReceived = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDead = Shizuku.OnBinderDeadListener { refreshStatus() }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == REQUEST_CODE) refreshStatus()
    }

    fun start() {
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        refreshStatus()
    }

    fun stop() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionListener)
    }

    fun refreshStatus() {
        _status.value = when {
            !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> ShizukuStatus.NOT_RUNNING
            runCatching {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false) -> ShizukuStatus.READY
            else -> ShizukuStatus.PERMISSION_DENIED
        }
    }

    fun requestPermission() {
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            runCatching { Shizuku.requestPermission(REQUEST_CODE) }
        }
        refreshStatus()
    }

    suspend fun execute(command: String): ShellResult = executionMutex.withLock {
        withContext(Dispatchers.IO) {
            require(command.isNotBlank()) { "Command cannot be blank" }
            refreshStatus()
            if (status.value != ShizukuStatus.READY) {
                return@withContext ShellResult("", "Shizuku permission is not ready", -1)
            }

            try {
                val process = Shizuku.newProcess(
                    arrayOf("/system/bin/sh", "-c", command),
                    null,
                    null
                )

                coroutineScope {
                    val stdoutTask = async(Dispatchers.IO) {
                        process.inputStream.bufferedReader().use { it.readText() }
                    }
                    val stderrTask = async(Dispatchers.IO) {
                        process.errorStream.bufferedReader().use { it.readText() }
                    }

                    val finished = process.waitFor(30, TimeUnit.SECONDS)
                    if (!finished) {
                        process.destroyForcibly()
                        return@coroutineScope ShellResult(
                            stdoutTask.await(),
                            stderrTask.await().ifBlank { "Command timed out after 30 seconds" },
                            124
                        )
                    }

                    ShellResult(
                        stdoutTask.await(),
                        stderrTask.await(),
                        process.exitValue()
                    )
                }
            } catch (e: SecurityException) {
                refreshStatus()
                ShellResult("", e.message ?: "Shizuku permission denied", -1)
            } catch (e: Exception) {
                refreshStatus()
                ShellResult("", e.message ?: e.javaClass.simpleName, -1)
            }
        }
    }
}
