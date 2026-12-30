package com.mudah.gameoverlay.data

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.mudah.gameoverlay.BuildConfig
import com.mudah.gameoverlay.IShizukuShellService
import com.mudah.gameoverlay.ShellUserService
import com.mudah.gameoverlay.model.ShizukuStatus
import com.mudah.gameoverlay.model.ShellResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

class ShizukuManager(private val context: Context) {
    companion object {
        private const val REQUEST_CODE = 4107
        private const val BIND_TIMEOUT_MS = 6_000L
        private const val USER_SERVICE_VERSION = 4
        private const val USER_SERVICE_TAG = "gameoverlay-shell"
    }

    private val _status = kotlinx.coroutines.flow.MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: kotlinx.coroutines.flow.StateFlow<ShizukuStatus> = _status
    private val executionMutex = Mutex()
    @Volatile private var remoteService: IShizukuShellService? = null
    @Volatile private var pendingConnection: CompletableDeferred<IShizukuShellService>? = null
    @Volatile private var started = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellUserService::class.java.name))
            .tag(USER_SERVICE_TAG)
            .daemon(false)
            .processNameSuffix("gameoverlay")
            .debuggable(BuildConfig.DEBUG)
            .version(USER_SERVICE_VERSION)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val api = service?.let { IShizukuShellService.Stub.asInterface(it) }
            if (api == null) {
                pendingConnection?.completeExceptionally(IllegalStateException("Shizuku UserService returned an empty Binder"))
            } else {
                remoteService = api
                pendingConnection?.complete(api)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteService = null
            pendingConnection?.completeExceptionally(IllegalStateException("Shizuku UserService disconnected"))
        }
    }

    // Shizuku callbacks may arrive from Binder-managed threads. Never allow an
    // exception to escape a callback and terminate the host application.
    private val binderReceived = Shizuku.OnBinderReceivedListener {
        runCatching { refreshStatus() }
    }
    private val binderDead = Shizuku.OnBinderDeadListener {
        remoteService = null
        pendingConnection?.let { pending ->
            runCatching { pending.completeExceptionally(IllegalStateException("Shizuku binder died")) }
        }
        _status.value = ShizukuStatus.NOT_RUNNING
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQUEST_CODE) {
            val next = runCatching {
                val alive = Shizuku.pingBinder()
                when {
                    !alive -> ShizukuStatus.NOT_RUNNING
                    grantResult == PackageManager.PERMISSION_GRANTED &&
                        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuStatus.READY
                    else -> ShizukuStatus.PERMISSION_DENIED
                }
            }.getOrDefault(ShizukuStatus.NOT_RUNNING)
            _status.value = next
        }
    }

    @Synchronized
    fun start() {
        if (started) return
        started = true
        runCatching { Shizuku.addBinderReceivedListenerSticky(binderReceived) }
        runCatching { Shizuku.addBinderDeadListener(binderDead) }
        runCatching { Shizuku.addRequestPermissionResultListener(permissionListener) }
        refreshStatus()
    }

    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        runCatching { Shizuku.removeBinderReceivedListener(binderReceived) }
        runCatching { Shizuku.removeBinderDeadListener(binderDead) }
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
        runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, false) }
        remoteService = null
        pendingConnection?.cancel()
        pendingConnection = null
    }

    fun refreshStatus() {
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val permissionGranted = binderAlive && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        _status.value = when {
            !binderAlive -> ShizukuStatus.NOT_RUNNING
            permissionGranted -> ShizukuStatus.READY
            else -> ShizukuStatus.PERMISSION_DENIED
        }
    }

    fun requestPermission() {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            _status.value = ShizukuStatus.NOT_RUNNING
            return
        }
        runCatching { Shizuku.requestPermission(REQUEST_CODE) }
            .onFailure { refreshStatus() }
    }

    private suspend fun connectUserService(): IShizukuShellService {
        remoteService?.let { existing ->
            if (runCatching { existing.asBinder().isBinderAlive }.getOrDefault(false)) return existing
        }

        var lastError: Exception? = null
        repeat(2) { attempt ->
            val deferred = CompletableDeferred<IShizukuShellService>()
            pendingConnection = deferred
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
                return withTimeout(BIND_TIMEOUT_MS) { deferred.await() }
            } catch (e: TimeoutCancellationException) {
                lastError = IllegalStateException("Shizuku UserService did not connect within 6s", e)
                runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
                if (attempt == 0) delay(350)
            } catch (e: Exception) {
                lastError = e
                runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
                if (attempt == 0) delay(350)
            } finally {
                if (pendingConnection === deferred) pendingConnection = null
            }
        }
        throw lastError ?: IllegalStateException("Unable to connect Shizuku UserService")
    }

    suspend fun execute(command: String): ShellResult = executionMutex.withLock {
        withContext(Dispatchers.IO) {
            require(command.isNotBlank()) { "Command cannot be blank" }
            refreshStatus()
            if (status.value != ShizukuStatus.READY) return@withContext ShellResult("", "Shizuku permission is not ready", -1)
            try {
                val result = connectUserService().exec(command)
                ShellResult(result.getOrNull(0).orEmpty(), result.getOrNull(1).orEmpty(), result.getOrNull(2)?.toIntOrNull() ?: -1)
            } catch (e: SecurityException) {
                refreshStatus()
                ShellResult("", e.message ?: "Shizuku permission denied", -1)
            } catch (e: Exception) {
                ShellResult("", e.message ?: e.javaClass.simpleName, -1)
            }
        }
    }
}
