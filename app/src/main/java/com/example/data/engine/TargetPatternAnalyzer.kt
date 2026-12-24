package com.example.data.engine

import com.example.data.model.CrashColorCategory
import com.example.data.model.CrashRecord
import com.example.data.model.TargetObservationCycleEntity
import java.util.Locale

data class PatternObservation(
    val patternNumber: Int,
    val crashes: List<CrashRecord>
) {
    val isComplete: Boolean get() = crashes.isNotEmpty()
}

data class TargetObservationCycle(
    val id: Long = 0,
    val gameId: String,
    val gameName: String,
    val configuredTarget: Double,
    val cycleStatus: String, // "ACTIVE", "COMPLETED", "INCOMPLETE"
    val startTimestampMs: Long,
    val endTimestampMs: Long? = null,
    val startWinningAnchorMultiplier: Double,
    val startWinningAnchorColorHex: String,
    val startLossMultiplier: Double? = null,
    val endWinningMultiplier: Double? = null,
    val patterns: List<PatternObservation> = emptyList(),
    val verifiedWin: Boolean = false,
    val missedOrUnplaced: Boolean = false
) {
    fun serializePatterns(): String {
        return patterns.joinToString(";") { p ->
            p.crashes.joinToString(",") { c ->
                "${c.multiplier}|${c.detectedColorHex}|${c.crashTimestamp}"
            }
        }
    }

    companion object {
        fun deserializePatterns(raw: String): List<PatternObservation> {
            if (raw.isBlank()) return emptyList()
            val result = mutableListOf<PatternObservation>()
            raw.split(";").forEachIndexed { index, patStr ->
                if (patStr.isBlank()) return@forEachIndexed
                val crashes = mutableListOf<CrashRecord>()
                patStr.split(",").forEach { crashStr ->
                    val parts = crashStr.split("|")
                    if (parts.size >= 3) {
                        val mult = parts[0].toDoubleOrNull() ?: 1.0
                        val color = parts[1]
                        val ts = parts[2].toLongOrNull() ?: System.currentTimeMillis()
                        crashes += CrashRecord(
                            gameId = "game",
                            gameName = "Game",
                            multiplier = mult,
                            detectedColorHex = color,
                            colorCategory = CrashColorCategory.Blue,
                            crashTimestamp = ts,
                            hourStartTimestamp = ts,
                            dedupKey = "des_${ts}_$mult"
                        )
                    }
                }
                if (crashes.isNotEmpty()) {
                    result += PatternObservation(index + 1, crashes)
                }
            }
            return result
        }

        fun fromEntity(entity: TargetObservationCycleEntity): TargetObservationCycle {
            val pats = deserializePatterns(entity.serializedPatterns)
            return TargetObservationCycle(
                id = entity.id,
                gameId = entity.gameId,
                gameName = entity.gameName,
                configuredTarget = entity.configuredTarget,
                cycleStatus = entity.cycleStatus,
                startTimestampMs = entity.startTimestampMs,
                endTimestampMs = entity.endTimestampMs,
                startWinningAnchorMultiplier = entity.startWinningAnchorMultiplier,
                startWinningAnchorColorHex = entity.startWinningAnchorColorHex,
                startLossMultiplier = entity.startLossMultiplier,
                endWinningMultiplier = entity.endWinningMultiplier,
                patterns = pats,
                verifiedWin = entity.verifiedWin,
                missedOrUnplaced = entity.missedOrUnplaced
            )
        }
    }

    fun toEntity(sessionId: String = ""): TargetObservationCycleEntity {
        val serialized = serializePatterns()
        val occKey = TargetObservationCycleEntity.buildOccurrenceKey(gameId, configuredTarget, serialized)
        return TargetObservationCycleEntity(
            id = id,
            sessionId = sessionId,
            gameId = gameId,
            gameName = gameName,
            configuredTarget = configuredTarget,
            cycleStatus = cycleStatus,
            startTimestampMs = startTimestampMs,
            endTimestampMs = endTimestampMs,
            startWinningAnchorMultiplier = startWinningAnchorMultiplier,
            startWinningAnchorColorHex = startWinningAnchorColorHex,
            startLossMultiplier = startLossMultiplier,
            endWinningMultiplier = endWinningMultiplier,
            serializedPatterns = serialized,
            totalPatterns = patterns.size,
            verifiedWin = verifiedWin,
            missedOrUnplaced = missedOrUnplaced,
            occurrenceKey = occKey
        )
    }
}

object TargetPatternAnalyzer {
    fun segmentCrashesIntoPatterns(crashes: List<CrashRecord>, configuredTarget: Double): List<PatternObservation> {
        val sorted = crashes.sortedBy { it.crashTimestamp }
        val patterns = mutableListOf<PatternObservation>()
        var currentPatternCrashes = mutableListOf<CrashRecord>()
        var patternNum = 1

        for (crash in sorted) {
            currentPatternCrashes += crash
            if (crash.multiplier >= configuredTarget) {
                patterns += PatternObservation(patternNum++, currentPatternCrashes.toList())
                currentPatternCrashes = mutableListOf()
            }
        }
        if (currentPatternCrashes.isNotEmpty()) {
            patterns += PatternObservation(patternNum, currentPatternCrashes.toList())
        }
        return patterns
    }
}
