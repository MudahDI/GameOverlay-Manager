package com.mudah.gameoverlay.data

import com.mudah.gameoverlay.model.GameInterventionRecord
import com.mudah.gameoverlay.model.GameModeIntervention
import com.mudah.gameoverlay.model.SavedGameOverride

object GameDumpsysParser {
    // Android 13 emits one bracketed [Name:... Modes: {...}] record per package.
    // Keep each match on its own record; never scan lazily across package boundaries.
    private val recordRegex = Regex(
        """\[Name:([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+)\s+Modes:\s*\{([^}]*)\}\]"""
    )
    private val modeRegex = Regex("""(\d+)\s*=\s*\[([^]]*)]""")
    private val packageRegex = Regex("""[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+""")

    fun parseAllInterventions(dumpOutput: String): Map<String, GameInterventionRecord> {
        val records = linkedMapOf<String, GameInterventionRecord>()
        recordRegex.findAll(dumpOutput).forEach { match ->
            val packageName = match.groupValues[1]
            val modes = parseModes(match.groupValues[2])
            if (modes.isNotEmpty()) records[packageName] = GameInterventionRecord(packageName, modes)
        }
        return records
    }

    fun parsePackage(dumpOutput: String, packageName: String): GameInterventionRecord? =
        parseAllInterventions(dumpOutput)[packageName]

    /**
     * Parses: package.name=mode=2,downscaleFactor=0.70,useAngle=false,fps=
     * Returns null only when the command itself could not be trusted by the caller.
     */
    fun parseDeviceConfigOverrides(
        output: String,
        activeRecords: Map<String, GameInterventionRecord>
    ): Map<String, SavedGameOverride> {
        val result = linkedMapOf<String, SavedGameOverride>()
        output.lineSequence().forEach { line ->
            val separator = line.indexOf('=')
            if (separator <= 0) return@forEach
            val packageName = line.substring(0, separator).trim()
            if (!packageRegex.matches(packageName)) return@forEach
            val values = line.substring(separator + 1).split(',')
                .mapNotNull { part ->
                    val index = part.indexOf('=')
                    if (index <= 0) null
                    else part.substring(0, index).trim() to part.substring(index + 1).trim()
                }.toMap()
            val mode = values["mode"]?.toIntOrNull()
                ?: activeRecords[packageName]?.modes?.keys?.maxOrNull()
                ?: return@forEach
            if (mode !in 1..3) return@forEach
            val scale = values["downscaleFactor"] ?: values["scaling"]
            val fps = values["fps"]?.takeIf { it.isNotBlank() }
            val useAngle = values["useAngle"]?.toBooleanStrictOrNull() ?: false
            result[packageName] = SavedGameOverride(
                packageName = packageName,
                mode = mode,
                downscaleFactor = scale?.takeIf { it.isNotBlank() }?.let(::normalizeScaling),
                fps = fps,
                useAngle = useAngle,
                forceSupported = true,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        }
        return result
    }

    private fun normalizeScaling(value: String): String {
        val number = value.trim().toDoubleOrNull() ?: return value.trim()
        return java.math.BigDecimal.valueOf(number)
            .setScale(2, java.math.RoundingMode.HALF_UP)
            .toPlainString()
    }

    private fun parseModes(block: String): Map<Int, GameModeIntervention> {
        val result = linkedMapOf<Int, GameModeIntervention>()
        modeRegex.findAll(block).forEach { match ->
            val mode = match.groupValues[1].toIntOrNull() ?: return@forEach
            val fields = match.groupValues[2]
            fun field(name: String): String? {
                val raw = Regex("(?:^|,)\\s*" + Regex.escape(name) + "\\s*:\\s*([^,]*)")
                    .find(fields)?.groupValues?.get(1)?.trim()
                return raw?.takeIf { it.isNotEmpty() && it != "]" }
            }
            result[mode] = GameModeIntervention(
                mode = mode,
                scaling = field("Scaling")?.let(::normalizeScaling),
                useAngle = field("Use Angle")?.toBooleanStrictOrNull(),
                fps = field("Fps")?.takeIf { it.isNotBlank() },
                loadingBoostDuration = field("Loading Boost Duration")?.toIntOrNull()
            )
        }
        return result
    }
}
