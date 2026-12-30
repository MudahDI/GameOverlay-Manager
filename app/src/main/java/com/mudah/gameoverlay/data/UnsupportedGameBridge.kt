package com.mudah.gameoverlay.data

import com.mudah.gameoverlay.model.GameInterventionRecord
import com.mudah.gameoverlay.model.GameManagerStage
import com.mudah.gameoverlay.model.OverlayApplyReport
import com.mudah.gameoverlay.model.SavedGameOverride
import kotlinx.coroutines.delay
import java.math.BigDecimal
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
        // 1.0 means native resolution, not an Android downscale intervention.
        val scale = requestedScale?.takeUnless { it == "1" }
        val validatedFps = fps?.let(::validateFps)
        require((scale == null && validatedFps == null) || mode in 2..3) {
            "Android 13 GameManager accepts downscale/FPS overrides only for Performance or Battery mode."
        }

        // MyOS 13 on the target device reports ANGLE unavailable. Never enable it.
        val requestedAngle = false
        val modeName = when (mode) {
            1 -> "standard"
            2 -> "performance"
            else -> "battery"
        }

        val script = buildApplyScript(
            packageName = packageName,
            mode = mode,
            modeName = modeName,
            scale = scale,
            fps = validatedFps,
            forceStop = forceStop || scale != null
        )
        val execution = shizuku.execute(script)

        val configResult = shizuku.execute("cmd device_config get game_overlay \"$packageName\"")
        val dumpResult = shizuku.execute("dumpsys game")
        val record = if (dumpResult.exitCode == 0) {
            GameDumpsysParser.parsePackage(dumpResult.stdout, packageName)
        } else null

        val configText = configResult.stdout.trim()
        val configPresent = configResult.exitCode == 0 &&
            configText.isNotBlank() && !configText.equals("null", ignoreCase = true)
        val active = record?.modes?.get(mode)
        val scaleMatches = scale == null ||
            active?.scaling?.let { sameNumber(it, scale) } == true ||
            configText.contains("downscaleFactor=$scale")
        val fpsMatches = validatedFps == null ||
            active?.fps == validatedFps ||
            configText.contains("fps=$validatedFps")
        val modeMatches = configText.contains("mode=$mode") || active != null
        val configConfirms = configPresent && modeMatches && scaleMatches && fpsMatches
        val dumpConfirms = active != null &&
            (scale == null || active.scaling?.let { sameNumber(it, scale) } == true) &&
            (validatedFps == null || active.fps == validatedFps) &&
            !requestedAngle
        val targetListed = execution.stdout.contains("Target found: $packageName") &&
            !execution.stdout.contains(TARGET_NOT_LISTED_MARKER)
        val sequenceCompleted = execution.exitCode == 0 &&
            execution.stdout.contains(APPLY_SCRIPT_COMPLETE_MARKER)
        val applied = targetListed && sequenceCompleted && (configConfirms || dumpConfirms)

        val stage = when {
            !targetListed -> GameManagerStage.FAILED
            applied -> GameManagerStage.INTERVENTION_APPLIED
            targetListed && sequenceCompleted -> GameManagerStage.COMMAND_ACCEPTED
            configPresent && configText.contains("mode=$mode") -> GameManagerStage.OVERRIDE_SAVED_ONLY
            else -> GameManagerStage.FAILED
        }
        val note = when {
            !targetListed ->
                "Target package is absent from the package list extracted from dumpsys game. No overlay command was applied."
            applied ->
                "GameManager configuration confirmed. Visual scaling itself cannot be proven from shell output; reopen the game to check the rendered resolution."
            stage == GameManagerStage.COMMAND_ACCEPTED ->
                "The command sequence finished, but the requested downscale/FPS values were not found in device_config or dumpsys game."
            stage == GameManagerStage.OVERRIDE_SAVED_ONLY ->
                "The mode entry exists, but the requested intervention values are not confirmed."
            else ->
                "Apply failed. See the raw command output in Console, including each command's exit code."
        }

        return OverlayApplyReport(
            packageName = packageName,
            targetMode = mode,
            stage = stage,
            wasForceSupported = forceSupported,
            activeRecord = record,
            fpsHonored = validatedFps == null || active?.fps == validatedFps ||
                configText.contains("fps=$validatedFps"),
            angleHonored = !requestedAngle,
            summaryNote = note,
            configApplied = applied,
            visualScalingConfirmed = false,
            commandText = script,
            executionResult = execution
        )
    }

    private fun buildApplyScript(
        packageName: String,
        mode: Int,
        modeName: String,
        scale: String?,
        fps: String?,
        forceStop: Boolean
    ): String {
        val interventionArgs = buildList {
            scale?.let { add("--downscale '$it'") }
            fps?.let { add("--fps '$it'") }
        }.joinToString(" ")
        val legacyValues = buildList {
            add("mode=$mode")
            scale?.let { add("downscaleFactor=$it") }
            fps?.let { add("fps=$it") }
            add("useAngle=false")
        }.joinToString(",")

        return """
            set +e
            target='$packageName'
            echo '== Target package check =='
            dump_output="${"$"}(dumpsys game 2>&1)"
            package_list="${"$"}(printf '%s\n' "${"$"}dump_output" | grep -Eo 'package [^ ]+|Name:[^ ]+' | sed 's/.* //;s/Name://')"
            if ! printf '%s\n' "${"$"}package_list" | grep -Fxq "${"$"}target"; then
                echo '$TARGET_NOT_LISTED_MARKER'
                echo "Target: ${"$"}target"
                echo 'Packages extracted from dumpsys game:'
                printf '%s\n' "${"$"}package_list"
                exit 40
            fi
            echo "Target found: ${"$"}target"

            run_step() {
                step_label="${"$"}1"
                shift
                printf '\n== %s ==\n' "${"$"}step_label"
                "${"$"}@" 2>&1
                LAST_RC=${"$"}?
                printf '[exit=%s]\n' "${"$"}LAST_RC"
                return 0
            }

            run_step 'Write mode entry' cmd device_config put game_overlay "${"$"}target" 'mode=$mode'
            mode_write_rc=${"$"}LAST_RC

            set_rc=0
            fallback_rc=0
            has_intervention=1
            if [ -n '$interventionArgs' ]; then
                run_step 'Set GameManager intervention' cmd game set --mode $mode $interventionArgs "${"$"}target"
                set_rc=${"$"}LAST_RC

                config_after_set="$(cmd device_config get game_overlay "${"$"}target" 2>&1)"
                printf '\n== DeviceConfig after cmd game set ==\n%s\n' "${"$"}config_after_set"

                has_intervention=1
                if [ -n '$scale' ]; then
                    case "${"$"}config_after_set" in
                        *"downscaleFactor=$scale"*) ;;
                        *) has_intervention=0 ;;
                    esac
                fi
                if [ -n '$fps' ]; then
                    case "${"$"}config_after_set" in
                        *"fps=$fps"*) ;;
                        *) has_intervention=0 ;;
                    esac
                fi

                if [ "${"$"}set_rc" -ne 0 ] || [ "${"$"}has_intervention" -eq 0 ]; then
                    run_step 'Legacy DeviceConfig fallback' cmd device_config put game_overlay "${"$"}target" '$legacyValues'
                    fallback_rc=${"$"}LAST_RC
                fi
            fi

            run_step 'Activate requested game mode' cmd game mode $modeName "${"$"}target"
            mode_rc=${"$"}LAST_RC

            force_rc=0
            if [ '$forceStop' = 'true' ]; then
                run_step 'Force-stop target package' cmd activity force-stop "${"$"}target"
                force_rc=${"$"}LAST_RC
            else
                echo 'Force-stop skipped by user setting.'
            fi

            echo '\n== Apply sequence summary =='
            echo "mode-write=${"$"}mode_write_rc set=${"$"}set_rc fallback=${"$"}fallback_rc mode=${"$"}mode_rc force-stop=${"$"}force_rc"
            if [ "${"$"}mode_write_rc" -ne 0 ] || [ "${"$"}mode_rc" -ne 0 ] ||
               [ "${"$"}force_rc" -ne 0 ] ||
               { [ "${"$"}set_rc" -ne 0 ] && [ "${"$"}fallback_rc" -ne 0 ]; }; then
                exit 41
            fi
            echo '$APPLY_SCRIPT_COMPLETE_MARKER'
            exit 0
        """.trimIndent()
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
        val canonical = BigDecimal.valueOf(number).stripTrailingZeros().toPlainString()
        val supported = setOf(
            "0.3", "0.35", "0.4", "0.45", "0.5", "0.55", "0.6",
            "0.65", "0.7", "0.75", "0.8", "0.85", "0.9", "1"
        )
        require(canonical in supported) {
            "Unsupported downscale factor. Android 13 GameManager supports 0.30–0.90 in 0.05 steps, or 1.00 (native)."
        }
        return canonical
    }

    private fun validateFps(value: String): String {
        require(value in setOf("30", "45", "60", "90", "120")) {
            "Unsupported FPS value for Android 13 GameManager"
        }
        return value
    }

    private fun sameNumber(a: String, b: String): Boolean {
        val first = a.toDoubleOrNull() ?: return false
        val second = b.toDoubleOrNull() ?: return false
        return kotlin.math.abs(first - second) < 0.001
    }

    companion object {
        private const val TARGET_NOT_LISTED_MARKER = "TARGET_NOT_IN_DUMPSYS_GAME"
        private const val APPLY_SCRIPT_COMPLETE_MARKER = "APPLY_SCRIPT_COMPLETE"
        private val PACKAGE_REGEX = Regex("""[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+""")
    }
}
