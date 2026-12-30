package com.mudah.gameoverlay.viewmodel

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mudah.gameoverlay.data.GameDumpsysParser
import com.mudah.gameoverlay.data.OverridePreferencesRepository
import com.mudah.gameoverlay.data.ShizukuManager
import com.mudah.gameoverlay.data.UnsupportedGameBridge
import com.mudah.gameoverlay.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppFilter(val label: String) {
    ALL("All"), GAMES("Games"), OVERRIDDEN("Overridden"), FORCE_SUPPORTED("Forced")
}

data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val icon: Bitmap?,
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
    val stage: GameManagerStage? = null,
    val targetPackage: String? = null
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
    companion object {
        private val iconCache = object : LruCache<String, Bitmap>(96) {}
    }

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
    private val saved = MutableStateFlow<Map<String, SavedGameOverride>>(emptyMap())

    private val visibleItems = combine(apps, query, filter, saved) { appItems, search, selectedFilter, savedMap ->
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
    }.distinctUntilChanged()

    private val baseUiState = combine(visibleItems, shizuku.status, loading, angle, logs) { items, status, busy, angleReady, entries ->
        MainUiState(
            shizukuStatus = status,
            angleAvailable = angleReady,
            isLoading = busy,
            searchQuery = query.value,
            filter = filter.value,
            items = items,
            logs = entries
        )
    }

    val uiState = combine(baseUiState, banner, selected) { state, message, selection ->
        state.copy(bannerMessage = message, selectedPackage = selection)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MainUiState())

    init {
        shizuku.start()
        refreshAll()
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

    private suspend fun reloadSavedOverrides() {
        saved.value = withContext(Dispatchers.IO) {
            prefs.getAll().associateBy { it.packageName }
        }
    }

    private suspend fun loadInstalledApps(dumpMap: Map<String, GameInterventionRecord>): List<InstalledAppItem> =
        withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            val pm = app.packageManager
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(android.content.pm.PackageManager.MATCH_ALL)
                .asSequence()
                .filter { info ->
                    info.packageName != app.packageName &&
                        runCatching { pm.getLaunchIntentForPackage(info.packageName) != null }.getOrDefault(false)
                }
                .map { info ->
                    val isGame = (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0 ||
                        info.category == ApplicationInfo.CATEGORY_GAME
                    val icon = iconCache.get(info.packageName) ?: runCatching {
                        pm.getApplicationIcon(info).toBitmap(96, 96).also { iconCache.put(info.packageName, it) }
                    }.getOrNull()
                    InstalledAppItem(
                        packageName = info.packageName,
                        label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName),
                        icon = icon,
                        isGame = isGame,
                        activeRecord = dumpMap[info.packageName],
                        savedOverride = saved.value[info.packageName]
                    )
                }
                .sortedBy { it.label.lowercase() }
                .toList()
        }

    fun refreshAll() {
        viewModelScope.launch {
            if (loading.value) return@launch
            loading.value = true
            try {
                // Load local cache first, then reconcile it against system state below.
                reloadSavedOverrides()
                // Populate the list first. Shell binding/dumpsys must never gate first paint or sheet opening.
                val initialApps = loadInstalledApps(emptyMap())
                apps.value = initialApps

                shizuku.refreshStatus()
                // ANGLE is unavailable on the tested MyOS 13 ROM; keep the control disabled.
                angle.value = false

                if (shizuku.status.value == ShizukuStatus.READY) {
                    val result = shizuku.execute("dumpsys game")
                    if (result.exitCode == 0) {
                        val records = GameDumpsysParser.parseAllInterventions(result.stdout)
                        val systemOverrides = bridge.readDeviceConfigOverrides(records)
                        if (systemOverrides != null) {
                            val activeOverrides = records.mapNotNull { (packageName, record) ->
                                val mode = record.modes.keys.maxOrNull() ?: return@mapNotNull null
                                val active = record.modes[mode] ?: return@mapNotNull null
                                packageName to SavedGameOverride(
                                    packageName = packageName,
                                    mode = mode,
                                    downscaleFactor = active.scaling,
                                    fps = active.fps?.takeIf { it.isNotBlank() },
                                    useAngle = active.useAngle == true,
                                    forceSupported = true,
                                    updatedAtEpochMs = System.currentTimeMillis()
                                )
                            }.toMap()
                            val restored = activeOverrides + systemOverrides
                            val localNonSystem = saved.value.filterValues { !it.forceSupported }
                            saved.value = localNonSystem + restored
                            withContext(Dispatchers.IO) {
                                restored.values.forEach { prefs.save(it) }
                            }
                        }
                        apps.value = loadInstalledApps(records)
                    }
                }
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
                    packageName, mode,
                    downscaleFactor.takeUnless { it == "disable" },
                    fps.takeUnless { it == "disable" },
                    useAngle && angle.value,
                    true
                )
                appendLog(
                    "Apply · $packageName",
                    "target=$packageName mode=$mode",
                    ShellResult(
                        stdout = "${report.stage}: ${report.summaryNote}",
                        stderr = "",
                        exitCode = -1
                    ),
                    report.stage,
                    targetPackage = packageName
                )
                if (forceStop && report.stage != GameManagerStage.FAILED) {
                    val result = shizuku.execute("cmd activity force-stop $packageName")
                    appendLog("Force stop", "am force-stop $packageName", result, report.stage, packageName)
                }
                val override = SavedGameOverride(
                    packageName, mode,
                    downscaleFactor.takeUnless { it == "disable" },
                    fps.takeUnless { it == "disable" },
                    useAngle && angle.value,
                    report.wasForceSupported,
                    System.currentTimeMillis()
                )
                withContext(Dispatchers.IO) { prefs.save(override) }
                saved.value = saved.value + (packageName to override)
                banner.value = "$packageName · ${report.stage}: ${report.summaryNote}"
            } catch (e: Exception) {
                banner.value = e.message ?: "Apply failed"
            } finally {
                loading.value = false
                refreshAll()
            }
        }
    }

    fun resetOverlay(packageName: String) {
        viewModelScope.launch {
            loading.value = true
            try {
                val success = bridge.reset(packageName)
                if (success) {
                    withContext(Dispatchers.IO) { prefs.remove(packageName) }
                    saved.value = saved.value - packageName
                    banner.value = "$packageName · Config reset confirmed"
                } else {
                    banner.value = "$packageName · Reset failed; system override was not confirmed deleted"
                }
            } catch (e: Exception) {
                banner.value = e.message ?: "Reset failed"
            } finally {
                loading.value = false
                refreshAll()
            }
        }
    }

    fun reapplyAllSaved() {
        viewModelScope.launch {
            loading.value = true
            try {
                val results = withContext(Dispatchers.IO) { prefs.reapplyAll(bridge) }
                val verified = results.count { (_, report) ->
                    report == null || report.stage == GameManagerStage.INTERVENTION_APPLIED
                }
                banner.value = "Reapply selesai: $verified/${results.size} terverifikasi"
            } catch (e: Exception) {
                banner.value = e.message ?: "Reapply failed"
            } finally {
                loading.value = false
                refreshAll()
            }
        }
    }

    private fun appendLog(
        title: String,
        command: String,
        result: ShellResult,
        stage: GameManagerStage? = null,
        targetPackage: String? = null
    ) {
        logs.value = (
            listOf(ConsoleLogEntry(title, command, result.exitCode, result.stdout, result.stderr, stage, targetPackage)) +
                logs.value
            ).take(40)
    }

    override fun onCleared() {
        shizuku.stop()
        super.onCleared()
    }
}
