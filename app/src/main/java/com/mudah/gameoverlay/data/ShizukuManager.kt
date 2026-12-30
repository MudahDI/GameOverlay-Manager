package com.mudah.gameoverlay.data

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import com.mudah.gameoverlay.IShizukuShellService
import com.mudah.gameoverlay.ShellUserService
import com.mudah.gameoverlay.model.ShizukuStatus
import com.mudah.gameoverlay.model.ShellResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

class ShizukuManager(private val context: Context) {
    companion object { private const val REQUEST_CODE = 4107 }

    private val _status = MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()
    private val bindMutex = Mutex()
    @Volatile private var shellService: IShizukuShellService? = null
    @Volatile private var bindDeferred: CompletableDeferred<IShizukuShellService>? = null

    private val binderReceived = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDead = Shizuku.OnBinderDeadListener {
        shellService = null
        bindDeferred?.cancel()
        bindDeferred = null
        refreshStatus()
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == REQUEST_CODE) refreshStatus()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = IShizukuShellService.Stub.asInterface(binder)
            shellService = service
            bindDeferred?.complete(service)
            refreshStatus()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            bindDeferred?.cancel()
            bindDeferred = null
            refreshStatus()
        }

        override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName?) = onServiceDisconnected(name)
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
        shellService = null
        bindDeferred?.cancel()
        bindDeferred = null
        runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
    }

    fun refreshStatus() {
        _status.value = when {
            !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> ShizukuStatus.NOT_RUNNING
            runCatching { Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED }
                .getOrDefault(false) -> ShizukuStatus.READY
            else -> ShizukuStatus.PERMISSION_DENIED
        }
    }

    fun requestPermission() {
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false) &&
            Shizuku.shouldShowRequestPermissionRationale() == false
        ) {
            runCatching { Shizuku.requestPermission(REQUEST_CODE) }
        }
        refreshStatus()
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context, ShellUserService::class.java))
            .processNameSuffix("shell")
            .debuggable(com.mudah.gameoverlay.BuildConfig.DEBUG)
            .version(1)
    }

    private suspend fun ensureServiceBound(): IShizukuShellService = bindMutex.withLock {
        shellService?.let { return@withLock it }
        check(status.value == ShizukuStatus.READY) { "Shizuku permission is not ready" }
        val deferred = CompletableDeferred<IShizukuShellService>()
        bindDeferred = deferred
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
            withTimeout(5_000L) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
            throw IllegalStateException("Shizuku UserService binding timed out", e)
        } finally {
            if (bindDeferred === deferred) bindDeferred = null
        }
    }

    suspend fun execute(command: String): ShellResult = withContext(Dispatchers.IO) {
        require(command.isNotBlank()) { "Command cannot be blank" }
        try {
            val service = ensureServiceBound()
            val result = service.exec(command)
            ShellResult(
                stdout = result.getOrNull(0).orEmpty(),
                stderr = result.getOrNull(1).orEmpty(),
                exitCode = result.getOrNull(2)?.toIntOrNull() ?: -1
            )
        } catch (e: RemoteException) {
            shellService = null
            refreshStatus()
            ShellResult("", e.message.orEmpty(), -1)
        } catch (e: Exception) {
            ShellResult("", e.message.orEmpty(), -1)
        }
    }
}