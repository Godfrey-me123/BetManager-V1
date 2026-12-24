package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.Locale

@Entity(tableName = "target_observation_cycles")
data class TargetObservationCycleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val sessionId: String = "",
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
    val serializedPatterns: String = "", // JSON or custom delimited list of patterns & crashes
    val totalPatterns: Int = 0,
    val verifiedWin: Boolean = false,
    val missedOrUnplaced: Boolean = false,
    val occurrenceKey: String
) {
    companion object {
        fun buildOccurrenceKey(gameId: String, configuredTarget: Double, serializedPatterns: String): String {
            val cleanGame = gameId.lowercase(Locale.US).replace(Regex("[^a-z0-9_]"), "_")
            val targetStr = String.format(Locale.US, "%.2f", configuredTarget)
            return "${cleanGame}_t_${targetStr}_pat_${serializedPatterns.hashCode()}"
        }
    }
}
