package com.mudah.gameoverlay.viewmodel

import android.app.Application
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
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppFilter(val label: String) { ALL("All"), GAMES("Games"), OVERRIDDEN("Overridden"), FORCE_SUPPORTED("Force-Supported") }

data class InstalledAppItem(val packageName:String,val label:String,val icon:Drawable?,val isGame:Boolean,val activeRecord:GameInterventionRecord?,val savedOverride:SavedGameOverride?)
data class ConsoleLogEntry(val title:String,val command:String,val exitCode:Int,val stdout:String,val stderr:String,val stage:GameManagerStage?=null)
data class MainUiState(val shizukuStatus:ShizukuStatus=ShizukuStatus.NOT_RUNNING,val angleAvailable:Boolean=false,val isLoading:Boolean=false,val searchQuery:String="",val filter:AppFilter=AppFilter.ALL,val items:List<InstalledAppItem> = emptyList(),val selectedPackage:String?=null,val logs:List<ConsoleLogEntry> = emptyList(),val bannerMessage:String?=null)

class MainViewModel(app:Application):AndroidViewModel(app) {
    private val shizuku=ShizukuManager(app)
    private val bridge=UnsupportedGameBridge(shizuku)
    private val prefs=OverridePreferencesRepository(app)
    private val apps=MutableStateFlow<List<InstalledAppItem>>(emptyList())
    private val query=MutableStateFlow("")
    private val filter=MutableStateFlow(AppFilter.ALL)
    private val selected=MutableStateFlow<String?>(null)
    private val loading=MutableStateFlow(false)
    private val angle=MutableStateFlow(false)
    private val logs=MutableStateFlow<List<ConsoleLogEntry>>(emptyList())
    private val banner=MutableStateFlow<String?>(null)
    private val saved=prefsFlow()

    private fun prefsFlow()=flow { while(true) { emit(prefs.getAll().associateBy { it.packageName }); kotlinx.coroutines.delay(1500) } }
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000), emptyMap())

    val uiState:StateFlow<MainUiState> = combine(apps,shizuku.status,query,filter,selected,loading,angle,logs,banner,saved) { a,s,q,f,sel,l,ang,log,b,sv ->
        val merged=a.map { it.copy(savedOverride=sv[it.packageName]) }.filter { item ->
            (q.isBlank() || item.label.contains(q,true) || item.packageName.contains(q,true)) && when(f) {
                AppFilter.ALL -> true
                AppFilter.GAMES -> item.isGame
                AppFilter.OVERRIDDEN -> item.activeRecord!=null || item.savedOverride!=null
                AppFilter.FORCE_SUPPORTED -> item.savedOverride?.forceSupported==true
            }
        }
        MainUiState(s,ang,l,q,f,merged,sel,log,b)
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),MainUiState())

    init { shizuku.start(); refreshAll() }
    fun requestShizukuPermission()=shizuku.requestPermission()
    fun setSearchQuery(value:String){query.value=value}
    fun setFilter(value:AppFilter){filter.value=value}
    fun selectPackage(value:String?){selected.value=value}
    fun clearBanner(){banner.value=null}
    fun openShizukuApp(){ getApplication<Application>().packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let { it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK); getApplication<Application>().startActivity(it) } }

    fun refreshAll() { viewModelScope.launch {
        loading.value=true
        try {
            shizuku.refreshStatus()
            val dump=if(shizuku.status.value==ShizukuStatus.READY) {
                angle.value=bridge.hasAnglePackage()
                val r=shizuku.execute("dumpsys game"); log("Refresh","dumpsys game",r)
                if(r.exitCode==0) GameDumpsysParser.parseAllInterventions(r.stdout) else emptyMap()
            } else { angle.value=false; emptyMap() }
            val pm=getApplication<Application>().packageManager
            apps.value=withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(android.content.pm.PackageManager.MATCH_ALL)
                    .filter { it.packageName!=getApplication<Application>().packageName && pm.getLaunchIntentForPackage(it.packageName)!=null }
                    .map { info -> InstalledAppItem(info.packageName,pm.getApplicationLabel(info).toString(),runCatching { pm.getApplicationIcon(info) }.getOrNull(),(info.flags and ApplicationInfo.FLAG_IS_GAME)!=0 || info.category==ApplicationInfo.CATEGORY_GAME,dump[info.packageName],null) }
                    .sortedBy { it.label.lowercase() }
            }
        } finally { loading.value=false }
    } }

    fun applyOverlay(pkg:String,mode:Int,scale:String,fps:String,useAngle:Boolean,forceStop:Boolean) { viewModelScope.launch {
        loading.value=true
        try {
            val report=bridge.apply(pkg,mode,scale.takeUnless { it=="disable" },fps.takeUnless { it=="disable" },useAngle, true)
            banner.value="${report.stage}: ${report.summaryNote}"
            if(forceStop && report.stage!=GameManagerStage.FAILED) { val r=shizuku.execute("am force-stop $pkg"); log("Force stop","am force-stop $pkg",r,report.stage) }
            prefs.save(SavedGameOverride(pkg,mode,scale.takeUnless { it=="disable" },fps.takeUnless { it=="disable" },useAngle && angle.value,true,System.currentTimeMillis()))
            refreshAll()
        } catch(e:Exception) { banner.value=e.message ?: "Apply failed" }
        finally { loading.value=false }
    } }

    fun resetOverlay(pkg:String) { viewModelScope.launch {
        loading.value=true
        try { val ok=bridge.reset(pkg); prefs.remove(pkg); banner.value=if(ok) "Override dihapus" else "Reset command gagal"; refreshAll() }
        catch(e:Exception){banner.value=e.message ?: "Reset failed"} finally{loading.value=false}
    } }

    fun reapplyAllSaved(){viewModelScope.launch {
        loading.value=true
        try { val results=prefs.reapplyAll(bridge); banner.value="Reapply selesai: ${results.count { it.second?.stage==GameManagerStage.INTERVENTION_APPLIED || it.second==null }}/${results.size} terverifikasi"; refreshAll() }
        catch(e:Exception){banner.value=e.message ?: "Reapply failed"} finally{loading.value=false}
    }}

    private fun log(title:String,cmd:String,r:ShellResult,stage:GameManagerStage?=null){logs.value=(listOf(ConsoleLogEntry(title,cmd,r.exitCode,r.stdout,r.stderr,stage))+logs.value).take(80)}
    override fun onCleared(){shizuku.stop();super.onCleared()}
}
