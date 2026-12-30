package com.mudah.gameoverlay.data

import com.mudah.gameoverlay.model.GameInterventionRecord
import com.mudah.gameoverlay.model.GameManagerStage
import com.mudah.gameoverlay.model.OverlayApplyReport
import kotlinx.coroutines.delay
import java.util.Locale

class UnsupportedGameBridge(private val shizuku: ShizukuManager) {
    suspend fun hasAnglePackage(): Boolean = false

    suspend fun readAllInterventions(): Map<String, GameInterventionRecord> {
        val result = shizuku.execute("dumpsys game")
        if (result.exitCode != 0) return emptyMap()
        return GameDumpsysParser.parseAllInterventions(result.stdout)
    }

    suspend fun readDeviceConfigOverrides(
        activeRecords: Map<String, GameInterventionRecord>
    ): Map<String, com.mudah.gameoverlay.model.SavedGameOverride>? {
        val result = shizuku.execute("cmd device_config list game_overlay")
        if (result.exitCode != 0) return null
        return GameDumpsysParser.parseDeviceConfigOverrides(result.stdout, activeRecords)
    }

    suspend fun apply(
        packageName: String,
        mode: Int,
        downscaleFactor: String?,
        fps: String?,
        useAngle: Boolean,
        forceSupported: Boolean
    ): OverlayApplyReport {
        require(PACKAGE_REGEX.matches(packageName)) { "Invalid package name" }
        require(mode in 1..3) { "Mode must be 1, 2, or 3" }
        val scale = downscaleFactor?.let(::validateScale)
        val validatedFps = fps?.let(::validateFps)
        // This MyOS 13 build reports ANGLE unavailable. Never enable it.
        val requestedAngle = false
        val modeName = when (mode) {
            1 -> "standard"
            2 -> "performance"
            else -> "battery"
        }

        // Match the command order proven on the target MyOS 13 device:
        // write only the mode first, then apply downscale through GameManager.
        val initialConfig = shizuku.execute(
            "cmd device_config put game_overlay $packageName 'mode=$mode'"
        )
        var applyResult = initialConfig
        var usedLegacyFallback = false

        if (scale != null) {
            val setResult = shizuku.execute(
                "cmd game set --mode $mode --downscale $scale $packageName"
            )
            if (setResult.exitCode != 0) {
                usedLegacyFallback = true
                val legacyValues = buildList {
                    add("mode=$mode")
                    add("downscaleFactor=$scale")
                    validatedFps?.let { add("fps=$it") }
                    add("useAngle=false")
                }.joinToString(",")
                applyResult = shizuku.execute(
                    "cmd device_config put game_overlay $packageName '$legacyValues'"
                )
            } else {
                applyResult = setResult
            }
        } else if (validatedFps != null) {
            applyResult = shizuku.execute(
                "cmd device_config put game_overlay $packageName 'mode=$mode,fps=$validatedFps,useAngle=false'"
            )
        }

        val modeResult = shizuku.execute("cmd game mode $modeName $packageName")
        // Downscale needs the target app process restarted to pick up the new buffer size.
        if (scale != null) {
            shizuku.execute("cmd activity force-stop $packageName")
        }
        val configResult = shizuku.execute("cmd device_config get game_overlay $packageName")
        val dumpResult = shizuku.execute("dumpsys game")
        val record = if (dumpResult.exitCode == 0) {
            GameDumpsysParser.parsePackage(dumpResult.stdout, packageName)
        } else null

        val configText = configResult.stdout.trim()
        val configPresent = configResult.exitCode == 0 &&
            configText.isNotBlank() && !configText.equals("null", ignoreCase = true)
        val active = record?.modes?.get(mode)
        val scaleMatches = scale == null || active?.scaling?.let { sameNumber(it, scale) } == true
        val fpsMatches = validatedFps == null || active?.fps == validatedFps
        val dumpConfirms = active != null && scaleMatches && fpsMatches && !requestedAngle
        val configConfirms = configPresent && configText.contains("mode=$mode") &&
            (scale == null || configText.contains("downscaleFactor=$scale") ||
                (active?.scaling?.let { sameNumber(it, scale) } == true))
        val applied = dumpConfirms || configConfirms

        val stage = when {
            applied -> GameManagerStage.INTERVENTION_APPLIED
            applyResult.exitCode == 0 || modeResult.exitCode == 0 -> GameManagerStage.COMMAND_ACCEPTED
            initialConfig.exitCode == 0 -> GameManagerStage.OVERRIDE_SAVED_ONLY
            else -> GameManagerStage.FAILED
        }
        val note = when {
            stage == GameManagerStage.INTERVENTION_APPLIED ->
                "Config Applied. Visual Scaling Unconfirmed: restart the game and check the rendered image; SurfaceFlinger may retain an old buffer."
            stage == GameManagerStage.COMMAND_ACCEPTED ->
                "Command accepted, but package configuration is not confirmed. Check again after launching the target game."
            stage == GameManagerStage.OVERRIDE_SAVED_ONLY ->
                "Device config was written, but GameManager has not confirmed the override."
            else -> "Apply failed. Check command output and Shizuku permission."
        } + if (usedLegacyFallback) " Legacy device_config fallback used." else ""

        return OverlayApplyReport(
            packageName, mode, stage, forceSupported, record,
            fpsHonored = validatedFps == null || active?.fps == validatedFps,
            angleHonored = true,
            summaryNote = note,
            configApplied = applied,
            // SurfaceFlinger buffer replacement cannot be inferred from shell output.
            visualScalingConfirmed = false
        )
    }

    suspend fun reset(packageName: String): Boolean {
        require(PACKAGE_REGEX.matches(packageName)) { "Invalid package name" }
        var deleteResult = shizuku.execute("cmd device_config delete game_overlay $packageName")
        if (deleteResult.exitCode != 0) {
            delay(180)
            deleteResult = shizuku.execute("cmd device_config delete game_overlay $packageName")
        }
        if (deleteResult.exitCode != 0) {
            delay(320)
            deleteResult = shizuku.execute("cmd device_config delete game_overlay $packageName")
        }
        if (deleteResult.exitCode != 0) return false

        // MyOS 13 may return exit 0 without deleting state; deletion above is authoritative.
        shizuku.execute("cmd game reset $packageName")
        shizuku.execute("cmd activity force-stop $packageName")
        return true
    }

    private fun validateScale(value: String): String {
        val number = value.toDoubleOrNull()
            ?: throw IllegalArgumentException("downscaleFactor must be numeric")
        require(number in 0.3..1.0) { "downscaleFactor must be between 0.30 and 1.00" }
        return String.format(Locale.US, "%.2f", number)
    }

    private fun validateFps(value: String): String {
        require(value in setOf("30", "40", "45", "60", "90", "120")) { "Unsupported FPS value" }
        return value
    }

    private fun sameNumber(a: String, b: String): Boolean {
        val first = a.toDoubleOrNull() ?: return false
        val second = b.toDoubleOrNull() ?: return false
        return kotlin.math.abs(first - second) < 0.001
    }

    companion object {
        private val PACKAGE_REGEX = Regex("""[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+""")
    }
}
