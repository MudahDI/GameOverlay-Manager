package com.mudah.gameoverlay.model

enum class GameManagerStage {
    FAILED,
    OVERRIDE_SAVED_ONLY,
    COMMAND_ACCEPTED,
    DETECTED_BY_GAMEMANAGER,
    INTERVENTION_APPLIED
}

data class GameModeIntervention(
    val mode: Int,
    val scaling: String?,
    val useAngle: Boolean?,
    val fps: String?,
    val loadingBoostDuration: Int?
)

data class GameInterventionRecord(
    val packageName: String,
    val modes: Map<Int, GameModeIntervention>
)

data class SavedGameOverride(
    val packageName: String,
    val mode: Int,
    val downscaleFactor: String?,
    val fps: String?,
    val useAngle: Boolean,
    val forceSupported: Boolean,
    val updatedAtEpochMs: Long
)

data class OverlayApplyReport(
    val packageName: String,
    val targetMode: Int,
    val stage: GameManagerStage,
    val wasForceSupported: Boolean,
    val activeRecord: GameInterventionRecord?,
    val fpsHonored: Boolean,
    val angleHonored: Boolean,
    val summaryNote: String,
    val configApplied: Boolean = false,
    val visualScalingConfirmed: Boolean = false,
    val commandText: String = "",
    val executionResult: ShellResult? = null
)

data class ShellResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int
)

enum class ShizukuStatus { NOT_RUNNING, PERMISSION_DENIED, READY }
