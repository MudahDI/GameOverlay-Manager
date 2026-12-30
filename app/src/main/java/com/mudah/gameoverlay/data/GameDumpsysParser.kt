package com.mudah.gameoverlay.data

import com.mudah.gameoverlay.model.GameInterventionRecord
import com.mudah.gameoverlay.model.GameModeIntervention

object GameDumpsysParser {
    private val recordRegex = Regex(
        """(?ms)(?:Package\\s*:\\s*|^\\s*)([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)\\s*:? .*?Modes\\s*:\\s*\\{([^}]*)}"""
    )
    private val modeRegex = Regex("""(\\d+)\\s*=\\s*\\[([^]]*)]""")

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

    private fun parseModes(block: String): Map<Int, GameModeIntervention> {
        val result = linkedMapOf<Int, GameModeIntervention>()
        modeRegex.findAll(block).forEach { match ->
            val mode = match.groupValues[1].toIntOrNull() ?: return@forEach
            val fields = match.groupValues[2]
            fun field(name: String): String? {
                val raw = Regex("""(?:^|,)\\s*${Regex.escape(name)}\\s*:\\s*([^,]*)""")
                    .find(fields)?.groupValues?.get(1)?.trim()
                return raw?.takeIf { it.isNotEmpty() && it != "]" }
            }
            result[mode] = GameModeIntervention(
                mode = mode,
                scaling = field("Scaling"),
                useAngle = field("Use Angle")?.toBooleanStrictOrNull(),
                fps = field("Fps")?.takeIf { it.isNotBlank() },
                loadingBoostDuration = field("Loading Boost Duration")?.toIntOrNull()
            )
        }
        return result
    }
}
