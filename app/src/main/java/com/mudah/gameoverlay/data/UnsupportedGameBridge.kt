package com.mudah.gameoverlay.data

import com.mudah.gameoverlay.model.GameInterventionRecord
import com.mudah.gameoverlay.model.GameManagerStage
import com.mudah.gameoverlay.model.OverlayApplyReport

class UnsupportedGameBridge(private val shizuku: ShizukuManager) {
    suspend fun hasAnglePackage(): Boolean {
        val result = shizuku.execute("pm list packages | grep -i angle")
        return result.exitCode == 0 && result.stdout.lineSequence().any { it.contains("angle", true) }
    }

    suspend fun readAllInterventions(): Map<String, GameInterventionRecord> {
        val result = shizuku.execute("dumpsys game")
        if (result.exitCode != 0) return emptyMap()
        return GameDumpsysParser.parseAllInterventions(result.stdout)
    }

    suspend fun readDeviceConfigOverrides(
        activeRecords: Map<String, GameInterventionRecord>
    ): Map<String, com.mudah.gameoverlay.model.SavedGameOverride>? {
        val result = shizuku.execute("device_config list game_overlay")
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
        val scaling = downscaleFactor?.let(::validateScale)
        val validatedFps = fps?.let(::validateFps)
        // Avoid an extra shell process on the common path when ANGLE is not requested.
        val requestedAngle = useAngle && hasAnglePackage()

        val values = mutableListOf("mode=$mode")
        scaling?.let { values += "downscaleFactor=$it" }
        validatedFps?.let { values += "fps=$it" }
        values += "useAngle=$requestedAngle"

        var configExit = -1
        if (forceSupported) {
            val config = values.joinToString(",")
            val configResult = shizuku.execute(
                "device_config put game_overlay $packageName '$config'"
            )
            configExit = configResult.exitCode
        }

        val command = shizuku.execute("cmd game mode $mode $packageName")
        val dumpResult = shizuku.execute("dumpsys game")
        val record = if (dumpResult.exitCode == 0) {
            GameDumpsysParser.parseAllInterventions(dumpResult.stdout)[packageName]
        } else null
        val active = record?.modes?.get(mode)
        val scaleMatches = scaling == null || active?.scaling?.let { sameNumber(it, scaling) } == true
        val fpsHonored = validatedFps == null || active?.fps == validatedFps
        val angleHonored = !requestedAngle || active?.useAngle == true
        val applied = active != null && scaleMatches && fpsHonored && angleHonored

        val stage = when {
            applied -> GameManagerStage.INTERVENTION_APPLIED
            record != null -> GameManagerStage.DETECTED_BY_GAMEMANAGER
            command.exitCode == 0 -> GameManagerStage.COMMAND_ACCEPTED
            forceSupported && configExit == 0 -> GameManagerStage.OVERRIDE_SAVED_ONLY
            else -> GameManagerStage.FAILED
        }
        val note = when {
            stage == GameManagerStage.INTERVENTION_APPLIED && validatedFps == null ->
                "Intervensi terdeteksi; FPS dikontrol game/OEM."
            stage == GameManagerStage.INTERVENTION_APPLIED -> "Parameter target terverifikasi di dumpsys game."
            stage == GameManagerStage.DETECTED_BY_GAMEMANAGER -> "Paket terdeteksi, tetapi parameter target belum cocok."
            stage == GameManagerStage.COMMAND_ACCEPTED -> "Perintah diterima, tetapi record belum muncul di dumpsys game. Coba jalankan game target lalu Refresh; status belum terverifikasi."
            stage == GameManagerStage.OVERRIDE_SAVED_ONLY -> "Override tersimpan; GameManager belum mengonfirmasi intervensi."
            else -> "Perintah gagal atau hasil tidak dapat diverifikasi."
        }

        return OverlayApplyReport(
            packageName, mode, stage, forceSupported, record,
            fpsHonored, angleHonored, note
        )
    }

    suspend fun reset(packageName: String): Boolean {
        require(PACKAGE_REGEX.matches(packageName)) { "Invalid package name" }
        val result = shizuku.execute("device_config delete game_overlay $packageName")
        return result.exitCode == 0
    }

    private fun validateScale(value: String): String {
        require(value.matches(Regex("""(?:0\.[3-9]\d*|1(?:\.0+)?)"""))) {
            "downscaleFactor must be a decimal between 0.3 and 1.0"
        }
        val number = value.toDouble()
        require(number in 0.3..1.0)
        return value
    }

    private fun validateFps(value: String): String {
        require(value in setOf("30", "40", "45", "60", "90", "120")) { "Unsupported FPS value" }
        return value
    }

    private fun sameNumber(a: String, b: String): Boolean =
        a.toDoubleOrNull() != null && b.toDoubleOrNull() != null &&
            kotlin.math.abs(a.toDouble() - b.toDouble()) < 0.001

    companion object {
        private val PACKAGE_REGEX = Regex("""[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+""")
    }
}