package com.mudah.gameoverlay.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mudah.gameoverlay.model.SavedGameOverride
import kotlinx.coroutines.flow.first

private val Context.overrideStore by preferencesDataStore(name = "game_overrides")

class OverridePreferencesRepository(private val context: Context) {
    private val entries = stringSetPreferencesKey("forced_overrides")

    suspend fun save(override: SavedGameOverride) {
        context.overrideStore.edit { prefs ->
            val updated = prefs[entries].orEmpty()
                .filterNot { it.substringBefore('|') == override.packageName }
                .toMutableSet()
            updated += listOf(
                override.packageName, override.mode.toString(),
                override.downscaleFactor.orEmpty(), override.fps.orEmpty(),
                override.useAngle.toString(), override.forceSupported.toString(),
                override.updatedAtEpochMs.toString()
            ).joinToString("|")
            prefs[entries] = updated
        }
    }

    suspend fun remove(packageName: String) {
        context.overrideStore.edit { prefs ->
            prefs[entries] = prefs[entries].orEmpty()
                .filterNot { it.substringBefore('|') == packageName }.toSet()
        }
    }

    suspend fun getAll(): List<SavedGameOverride> =
        context.overrideStore.data.first()[entries].orEmpty().mapNotNull(::decode)

    suspend fun reapplyAll(bridge: UnsupportedGameBridge): List<Pair<SavedGameOverride, com.mudah.gameoverlay.model.OverlayApplyReport?>> {
        val saved = getAll().filter { it.forceSupported }
        val current = bridge.readAllInterventions()
        return saved.map { item ->
            val active = current[item.packageName]?.modes?.get(item.mode)
            val scaleMatches = item.downscaleFactor == null ||
                active?.scaling?.toDoubleOrNull()?.let { actual ->
                    kotlin.math.abs(actual - (item.downscaleFactor.toDoubleOrNull() ?: return@let false)) < 0.001
                } == true
            val fpsMatches = item.fps == null || active?.fps == item.fps
            val angleMatches = !item.useAngle || active?.useAngle == true
            val alreadyApplied = active != null && scaleMatches && fpsMatches && angleMatches
            item to if (alreadyApplied) null else bridge.apply(
                item.packageName, item.mode, item.downscaleFactor, item.fps,
                item.useAngle, item.forceSupported, forceStop = true
            )
        }
    }

    private fun decode(raw: String): SavedGameOverride? {
        val p = raw.split('|')
        if (p.size != 7) return null
        return runCatching {
            SavedGameOverride(
                packageName = p[0], mode = p[1].toInt(),
                downscaleFactor = p[2].ifBlank { null }, fps = p[3].ifBlank { null },
                useAngle = p[4].toBooleanStrict(), forceSupported = p[5].toBooleanStrict(),
                updatedAtEpochMs = p[6].toLong()
            )
        }.getOrNull()
    }
}