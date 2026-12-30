package com.mudah.gameoverlay.viewmodel

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mudah.gameoverlay.data.GameDumpsysParser
import com.mudah.gameoverlay.data.OverridePreferencesRepository
import com.mudah.gameoverlay.data.ShizukuManager
import com.mudah.gameoverlay.data.UnsupportedGameBridge
import com.mudah.gameoverlay.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppFilter(val label: String) {
    ALL("All"), GAMES("Games"), OVERRIDDEN("Overridden"), FORCE_SUPPORTED("Force-Supported")
}

data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val isGame: Boolean,
    val activeRecord: GameInterventionRecord?,
    val savedOverride: SavedGameOverride?
)

data class ConsoleLogEntry(
    val title: String,
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val stage: GameManagerStage? = null
)

data class MainUiState(
    val shizukuStatus: ShizukuStatus = ShizukuStatus.NOT_RUNNING,
    val angleAvailable: Boolean = false,
    val isLoading: Boolean = false,
    val searchQuery: String = "",
    val filter: AppFilter = AppFilter.ALL,
    val items: List<InstalledAppItem> = emptyList(),
    val selectedPackage: String? = null,
    val logs: List<ConsoleLogEntry> = emptyList(),
    val bannerMessage: String? = null
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val shizuku = ShizukuManager(app)
    private val bridge = UnsupportedGameBridge(shizuku)
    private val prefs = OverridePreferencesRepository(app)

    private val apps = MutableStateFlow<List<InstalledAppItem>>(emptyList())
    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(AppFilter.ALL)
    private val selected = MutableStateFlow<String?>(null)
    private val loading = MutableStateFlow(false)
    private val angle = MutableStateFlow(false)
    private val logs = MutableStateFlow<List<ConsoleLogEntry>>(emptyList())
    private val banner = MutableStateFlow<String?>(null)

    // Repository currently exposes suspend getAll(); refresh this small preference set periodically.
    private val saved: StateFlow<Map<String, SavedGameOverride>> = flow {
        while (true) {
            emit(prefs.getAll().associateBy { it.packageName })
            delay(1_500)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val visibleItems: Flow<List<InstalledAppItem>> =
        combine(apps, query, filter, saved) { appItems, search, selectedFilter, savedMap ->
            appItems.map { it.copy(savedOverride = savedMap[it.packageName]) }.filter { item ->
                val matchesQuery = search.isBlank() ||
                    item.label.contains(search, ignoreCase = true) ||
                    item.packageName.contains(search, ignoreCase = true)
                val matchesFilter = when (selectedFilter) {
                    AppFilter.ALL -> true
                    AppFilter.GAMES -> item.isGame
                    AppFilter.OVERRIDDEN -> item.activeRecord != null || item.savedOverride != null
                    AppFilter.FORCE_SUPPORTED -> item.savedOverride?.forceSupported == true
                }
                matchesQuery && matchesFilter
            }
        }

    private val baseUiState: Flow<MainUiState> =
        combine(visibleItems, shizuku.status, loading, angle, logs) { items, status, busy, angleReady, entries ->
            MainUiState(
                shizukuStatus = status,
                angleAvailable = angleReady,
                isLoading = busy,
                searchQuery = query.value,
                filter = filter.value,
                items = items,
                selectedPackage = selected.value,
                logs = entries
            )
        }

    val uiState: StateFlow<MainUiState> = combine(baseUiState, banner) { state, message ->
        state.copy(bannerMessage = message)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MainUiState())

    init {
        shizuku.start()
        refreshAll()
        viewModelScope.launch {
            shizuku.status.collect { status ->
                if (status == ShizukuStatus.READY) refreshAll()
            }
        }
    }

    fun requestShizukuPermission() = shizuku.requestPermission()
    fun setSearchQuery(value: String) { query.value = value }
    fun setFilter(value: AppFilter) { filter.value = value }
    fun selectPackage(value: String?) { selected.value = value }
    fun clearBanner() { banner.value = null }

    fun openShizukuApp() {
        val intent: Intent? = getApplication<Application>().packageManager
            .getLaunchIntentForPackage("moe.shizuku.privileged.api")
        intent?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            getApplication<Application>().startActivity(it)
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            if (loading.value) return@launch
            loading.value = true
            try {
                shizuku.refreshStatus()
                val dumpMap = if (shizuku.status.value == ShizukuStatus.READY) {
                    angle.value = bridge.hasAnglePackage()
                    val result = shizuku.execute("dumpsys game")
                    appendLog("Refresh", "dumpsys game", result)
                    if (result.exitCode == 0) GameDumpsysParser.parseAllInterventions(result.stdout)
                    else emptyMap()
                } else {
                    angle.value = false
                    emptyMap()
                }

                val pm = getApplication<Application>().packageManager
                val loaded = withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    pm.getInstalledApplications(android.content.pm.PackageManager.MATCH_ALL)
                        .filter { info ->
                            info.packageName != getApplication<Application>().packageName &&
                                pm.getLaunchIntentForPackage(info.packageName) != null
                        }
                        .map { info ->
                            val isGame = (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0 ||
                                info.category == ApplicationInfo.CATEGORY_GAME
                            InstalledAppItem(
                                packageName = info.packageName,
                                label = pm.getApplicationLabel(info).toString(),
                                icon = runCatching { pm.getApplicationIcon(info) }.getOrNull(),
                                isGame = isGame,
                                activeRecord = dumpMap[info.packageName],
                                savedOverride = null
                            )
                        }
                        .sortedBy { it.label.lowercase() }
                }
                apps.value = loaded
            } catch (e: Exception) {
                banner.value = e.message ?: "Refresh failed"
            } finally {
                loading.value = false
            }
        }
    }

    fun applyOverlay(
        packageName: String,
        mode: Int,
        downscaleFactor: String,
        fps: String,
        useAngle: Boolean,
        forceStop: Boolean
    ) {
        viewModelScope.launch {
            loading.value = true
            try {
                val report = bridge.apply(
                    packageName,
                    mode,
                    downscaleFactor.takeUnless { it == "disable" },
                    fps.takeUnless { it == "disable" },
                    useAngle && angle.value,
                    true
                )
                report.logs.forEach { (command, result) -> appendLog("Apply $packageName", command, result, report.stage) }
                if (forceStop && report.stage != GameManagerStage.FAILED) {
                    val result = shizuku.execute("am force-stop $packageName")
                    appendLog("Force stop", "am force-stop $packageName", result, report.stage)
                }
                prefs.save(
                    SavedGameOverride(
                        packageName = packageName,
                        mode = mode,
                        downscaleFactor = downscaleFactor.takeUnless { it == "disable" },
                        fps = fps.takeUnless { it == "disable" },
                        useAngle = useAngle && angle.value,
                        forceSupported = report.wasForceSupported,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
                banner.value = "$packageName · ${report.stage}: ${report.summaryNote}"
                refreshAll()
            } catch (e: Exception) {
                banner.value = e.message ?: "Apply failed"
            } finally {
                loading.value = false
            }
        }
    }

    fun resetOverlay(packageName: String) {
        viewModelScope.launch {
            loading.value = true
            try {
                val success = bridge.reset(packageName)
                prefs.remove(packageName)
                banner.value = if (success) "Override dihapus" else "Reset command gagal"
                refreshAll()
            } catch (e: Exception) {
                banner.value = e.message ?: "Reset failed"
            } finally {
                loading.value = false
            }
        }
    }

    fun reapplyAllSaved() {
        viewModelScope.launch {
            loading.value = true
            try {
                val results = prefs.reapplyAll(bridge)
                val verified = results.count { it.second == null || it.second.stage == GameManagerStage.INTERVENTION_APPLIED }
                banner.value = "Reapply selesai: $verified/${results.size} terverifikasi"
                refreshAll()
            } catch (e: Exception) {
                banner.value = e.message ?: "Reapply failed"
            } finally {
                loading.value = false
            }
        }
    }

    private fun appendLog(title: String, command: String, result: ShellResult, stage: GameManagerStage? = null) {
        logs.value = (listOf(ConsoleLogEntry(title, command, result.exitCode, result.stdout, result.stderr, stage)) + logs.value).take(80)
    }

    override fun onCleared() {
        shizuku.stop()
        super.onCleared()
    }
}
