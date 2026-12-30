package com.mudah.gameoverlay.data

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.mudah.gameoverlay.IShizukuShellService
import com.mudah.gameoverlay.ShellUserService
import com.mudah.gameoverlay.model.ShizukuStatus
import com.mudah.gameoverlay.model.ShellResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

class ShizukuManager(private val context: Context) {
    companion object {
        private const val REQUEST_CODE = 4107
        private const val BIND_TIMEOUT_MS = 10_000L
        private const val USER_SERVICE_VERSION = 2
    }

    private val _status = kotlinx.coroutines.flow.MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: kotlinx.coroutines.flow.StateFlow<ShizukuStatus> = _status

    private val executionMutex = Mutex()
    @Volatile private var remoteService: IShizukuShellService? = null
    @Volatile private var pendingConnection: CompletableDeferred<IShizukuShellService>? = null

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShellUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("gameoverlay")
            .debuggable(false)
            .version(USER_SERVICE_VERSION)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val api = service?.let { IShizukuShellService.Stub.asInterface(it) }
            if (api == null) {
                pendingConnection?.completeExceptionally(
                    IllegalStateException("Shizuku UserService returned an empty Binder")
                )
            } else {
                remoteService = api
                pendingConnection?.complete(api)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteService = null
            pendingConnection?.completeExceptionally(
                IllegalStateException("Shizuku UserService disconnected")
            )
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDead = Shizuku.OnBinderDeadListener {
        remoteService = null
        pendingConnection?.completeExceptionally(
            IllegalStateException("Shizuku binder died")
        )
        refreshStatus()
    }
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
        runCatching {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, false)
        }
        remoteService = null
        pendingConnection = null
    }

    fun refreshStatus() {
        _status.value = when {
            !runCatching { Shizuku.pingBinder() }.getOrDefault(false) ->
                ShizukuStatus.NOT_RUNNING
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

    private suspend fun connectUserService(): IShizukuShellService {
        remoteService?.let { if (runCatching { it.asBinder().isBinderAlive }.getOrDefault(false)) return it }

        val deferred = CompletableDeferred<IShizukuShellService>()
        pendingConnection = deferred
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
            return withTimeout(BIND_TIMEOUT_MS) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            runCatching {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, false)
            }
            throw IllegalStateException("Shizuku UserService binding timed out after 10 seconds", e)
        } finally {
            if (pendingConnection === deferred) pendingConnection = null
        }
    }

    suspend fun execute(command: String): ShellResult = executionMutex.withLock {
        withContext(Dispatchers.IO) {
            require(command.isNotBlank()) { "Command cannot be blank" }
            refreshStatus()
            if (status.value != ShizukuStatus.READY) {
                return@withContext ShellResult("", "Shizuku permission is not ready", -1)
            }

            try {
                val service = connectUserService()
                val result = service.exec(command)
                ShellResult(
                    stdout = result.getOrNull(0).orEmpty(),
                    stderr = result.getOrNull(1).orEmpty(),
                    exitCode = result.getOrNull(2)?.toIntOrNull() ?: -1
                )
            } catch (e: SecurityException) {
                refreshStatus()
                ShellResult("", e.message ?: "Shizuku permission denied", -1)
            } catch (e: Exception) {
                ShellResult("", e.message ?: e.javaClass.simpleName, -1)
            }
        }
    }
}
