package com.mudah.gameoverlay.data

import com.mudah.gameoverlay.model.GameInterventionRecord
import com.mudah.gameoverlay.model.GameManagerStage
import com.mudah.gameoverlay.model.OverlayApplyReport
import com.mudah.gameoverlay.model.SavedGameOverride
import com.mudah.gameoverlay.model.ShellResult
import kotlinx.coroutines.delay
import java.math.BigDecimal

class UnsupportedGameBridge(private val shizuku: ShizukuManager) {
    suspend fun hasAnglePackage(): Boolean = false

    suspend fun readAllInterventions(): Map<String, GameInterventionRecord> {
        val result = shizuku.execute("dumpsys game")
        if (result.exitCode != 0) return emptyMap()
        return GameDumpsysParser.parseAllInterventions(result.stdout)
    }

    suspend fun readDeviceConfigOverrides(
        activeRecords: Map<String, GameInterventionRecord>
    ): Map<String, SavedGameOverride>? {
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
        forceSupported: Boolean,
        forceStop: Boolean
    ): OverlayApplyReport {
        require(PACKAGE_REGEX.matches(packageName)) { "Invalid package name" }
        require(mode in 1..3) { "Mode must be 1, 2, or 3" }

        val requestedScale = downscaleFactor?.let(::validateScale)
        val scale = requestedScale?.takeUnless { it == "1" }
        val validatedFps = fps?.let(::validateFps)
        require((scale == null && validatedFps == null) || mode in 2..3) {
            "Android GameManager downscale/FPS requires Performance or Battery mode."
        }

        // The tested MyOS ROM has no usable ANGLE package.
        val requestedAngle = false
        val modeName = when (mode) {
            1 -> "standard"
            2 -> "performance"
            else -> "battery"
        }

        val commands = mutableListOf<String>()
        val output = mutableListOf<String>()
        val errors = mutableListOf<String>()

        suspend fun runStep(label: String, command: String): ShellResult {
            commands += command
            val result = shizuku.execute(command)
            output += "== $label ==\n$command\n" + result.stdout + "\n[exit=" + result.exitCode + "]"
            if (result.stderr.isNotBlank()) {
                errors += "== $label ==\n" + result.stderr + "\n[exit=" + result.exitCode + "]"
            }
            return result
        }

        // Match the package list extraction used by the known-working script.
        val beforeDump = runStep("Read GameManager package list", "dumpsys game")
        if (beforeDump.exitCode != 0) {
            return reportFailure(
                packageName, mode, forceSupported,
                commands, output, errors, beforeDump.exitCode,
                "Cannot read dumpsys game; no configuration command was run."
            )
        }

        val listedPackages = PACKAGE_FROM_DUMPSYS.findAll(beforeDump.stdout)
            .map { it.groupValues[1] }
            .toSet()
        if (packageName !in listedPackages) {
            output += "Target package is not present in the dumpsys game package list. No change was made."
            output += "Packages found:\n" + listedPackages.joinToString("\n")
            return reportFailure(
                packageName, mode, forceSupported,
                commands, output, errors, 40,
                "Target package is absent from dumpsys game. The tested shell loop would also skip it."
            )
        }

        // Exact command order from the user's working MyOS script, limited to one package.
        val modeWrite = runStep(
            "Write mode entry",
            "cmd device_config put game_overlay \"$packageName\" mode=$mode"
        )

        val setCommand = if (scale != null || validatedFps != null) {
            buildString {
                append("cmd game set --mode $mode")
                scale?.let { append(" --downscale $it") }
                validatedFps?.let { append(" --fps $it") }
                append(" \"$packageName\"")
            }
        } else null
        val setResult = setCommand?.let { runStep("Set GameManager intervention", it) }

        val modeResult = runStep(
            "Activate game mode",
            "cmd game mode $modeName \"$packageName\""
        )

        val shouldForceStop = forceStop || scale != null
        val forceStopResult = if (shouldForceStop) {
            runStep("Force-stop selected package", "cmd activity force-stop \"$packageName\"")
        } else null

        val configResult = runStep(
            "Verify DeviceConfig",
            "cmd device_config get game_overlay \"$packageName\""
        )
        val afterDump = runStep("Verify GameManager dump", "dumpsys game")
        val activeRecord = if (afterDump.exitCode == 0) {
            GameDumpsysParser.parsePackage(afterDump.stdout, packageName)
        } else null
        val active = activeRecord?.modes?.get(mode)
        val configText = configResult.stdout.trim()

        fun configField(name: String): String? =
            CONFIG_FIELD.findAll(configText).firstOrNull { it.groupValues[1] == name }
                ?.groupValues?.get(2)

        val configModeMatches = configField("mode")?.toIntOrNull() == mode
        val configScaleMatches = scale == null ||
            configField("downscaleFactor")?.let { sameNumber(it, scale) } == true
        val configFpsMatches = validatedFps == null ||
            configField("fps") == validatedFps
        val configConfirms = configResult.exitCode == 0 &&
            configText.isNotBlank() &&
            !configText.equals("null", ignoreCase = true) &&
            configModeMatches && configScaleMatches && configFpsMatches

        val dumpScaleMatches = scale == null ||
            active?.scaling?.let { sameNumber(it, scale) } == true
        val dumpFpsMatches = validatedFps == null || active?.fps == validatedFps
        val dumpConfirms = afterDump.exitCode == 0 &&
            active != null && dumpScaleMatches && dumpFpsMatches && !requestedAngle

        val commandsSucceeded = modeWrite.exitCode == 0 &&
            (setResult == null || setResult.exitCode == 0) &&
            modeResult.exitCode == 0 &&
            (forceStopResult == null || forceStopResult.exitCode == 0)
        val configApplied = commandsSucceeded && (configConfirms || dumpConfirms)

        val exitCode = listOfNotNull(
            modeWrite.exitCode,
            setResult?.exitCode,
            modeResult.exitCode,
            forceStopResult?.exitCode
        ).firstOrNull { it != 0 } ?: 0

        val stage = when {
            configApplied -> GameManagerStage.INTERVENTION_APPLIED
            commandsSucceeded -> GameManagerStage.COMMAND_ACCEPTED
            configResult.exitCode == 0 && configModeMatches -> GameManagerStage.OVERRIDE_SAVED_ONLY
            else -> GameManagerStage.FAILED
        }
        val note = when {
            configApplied ->
                "Selected package commands succeeded and the requested values were found in DeviceConfig or dumpsys game. Actual rendered resolution still requires visual device verification."
            stage == GameManagerStage.COMMAND_ACCEPTED ->
                "Commands returned success, but the requested values were not confirmed in DeviceConfig or dumpsys game."
            stage == GameManagerStage.OVERRIDE_SAVED_ONLY ->
                "The mode entry exists, but the requested intervention was not confirmed."
            else ->
                "At least one required command failed. Read each command's exit code and output in Console."
        }

        return OverlayApplyReport(
            packageName = packageName,
            targetMode = mode,
            stage = stage,
            wasForceSupported = forceSupported,
            activeRecord = activeRecord,
            fpsHonored = validatedFps == null ||
                active?.fps == validatedFps || configField("fps") == validatedFps,
            angleHonored = !requestedAngle,
            summaryNote = note,
            configApplied = configApplied,
            visualScalingConfirmed = false,
            commandText = commands.joinToString("\n"),
            executionResult = ShellResult(
                stdout = output.joinToString("\n\n"),
                stderr = errors.joinToString("\n\n"),
                exitCode = exitCode
            )
        )
    }

    private fun reportFailure(
        packageName: String,
        mode: Int,
        forceSupported: Boolean,
        commands: List<String>,
        output: List<String>,
        errors: List<String>,
        exitCode: Int,
        note: String
    ): OverlayApplyReport = OverlayApplyReport(
        packageName = packageName,
        targetMode = mode,
        stage = GameManagerStage.FAILED,
        wasForceSupported = forceSupported,
        activeRecord = null,
        fpsHonored = false,
        angleHonored = true,
        summaryNote = note,
        configApplied = false,
        visualScalingConfirmed = false,
        commandText = commands.joinToString("\n"),
        executionResult = ShellResult(
            stdout = output.joinToString("\n\n"),
            stderr = errors.joinToString("\n\n"),
            exitCode = exitCode
        )
    )

    suspend fun reset(packageName: String): Boolean {
        require(PACKAGE_REGEX.matches(packageName)) { "Invalid package name" }
        var deleteResult = shizuku.execute("cmd device_config delete game_overlay \"$packageName\"")
        if (deleteResult.exitCode != 0) {
            delay(180)
            deleteResult = shizuku.execute("cmd device_config delete game_overlay \"$packageName\"")
        }
        if (deleteResult.exitCode != 0) {
            delay(320)
            deleteResult = shizuku.execute("cmd device_config delete game_overlay \"$packageName\"")
        }
        if (deleteResult.exitCode != 0) return false

        // MyOS 13 can return 0 from cmd game reset without deleting the DeviceConfig key.
        shizuku.execute("cmd game reset \"$packageName\"")
        shizuku.execute("cmd activity force-stop \"$packageName\"")
        return true
    }

    private fun validateScale(value: String): String {
        val number = value.toDoubleOrNull()
            ?: throw IllegalArgumentException("downscaleFactor must be numeric")
        require(number in 0.3..1.0) { "downscaleFactor must be between 0.30 and 1.00" }
        val canonical = BigDecimal.valueOf(number).stripTrailingZeros().toPlainString()
        val supported = setOf(
            "0.3", "0.35", "0.4", "0.45", "0.5", "0.55", "0.6",
            "0.65", "0.7", "0.75", "0.8", "0.85", "0.9", "1"
        )
        require(canonical in supported) {
            "Unsupported scale. Use Android GameManager values from 0.30 to 0.90 in 0.05 steps."
        }
        return canonical
    }

    private fun validateFps(value: String): String {
        require(value in setOf("30", "45", "60", "90", "120")) {
            "Unsupported FPS value for Android GameManager"
        }
        return value
    }

    private fun sameNumber(a: String, b: String): Boolean {
        val first = a.toDoubleOrNull() ?: return false
        val second = b.toDoubleOrNull() ?: return false
        return kotlin.math.abs(first - second) < 0.001
    }

    companion object {
        private val PACKAGE_REGEX = Regex("""[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+""")
        private val PACKAGE_FROM_DUMPSYS = Regex("""(?:package |Name:)([^\s]+)""")
        private val CONFIG_FIELD = Regex("""(?:^|[, ])([A-Za-z][A-Za-z0-9]*)=([^,\s]+)""")
    }
}
