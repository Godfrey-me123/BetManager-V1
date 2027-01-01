package com.example.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.AlarmProfileEntity
import com.example.data.model.CrashRecord
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.DiagnosticLogEntry
import com.example.data.model.MultiplierRecord
import com.example.data.model.NotificationHistoryRecord
import com.example.data.model.NotificationInteractionStatus
import com.example.data.model.NotificationSettings
import com.example.data.model.PatternOccurrenceRecord
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyRule
import com.example.data.model.TargetObservationCycleEntity
import kotlinx.coroutines.flow.Flow

data class DailyOutcomeSummary(
    val confirmedWins: Int = 0,
    val confirmedLosses: Int = 0,
    val confirmedProfit: Double = 0.0,
    val pendingOrUnverifiedCount: Int = 0,
    val observationOnlyCount: Int = 0
)

enum class RoundWriteStatus {
    INSERTED,
    PROMOTED_TO_CONFIRMED,
    PROMOTED_TO_NO_BET,
    PROMOTED_UNVERIFIED_DETAILS,
    DUPLICATE_CONFIRMED_SKIPPED,
    DUPLICATE_UNVERIFIED_SKIPPED
}

data class RoundWriteResult(
    val rowId: Long,
    val status: RoundWriteStatus,
    val previousWon: Boolean? = null,
    val previousStake: Double? = null,
    val newWon: Boolean? = null,
    val newStake: Double? = null
)

@Dao
interface BetManagerDao {
    @Query("SELECT * FROM strategy_configs WHERE id = 1")
    fun observeConfig(): Flow<StrategyConfig?>

    @Query("SELECT * FROM strategy_configs WHERE id = 1")
    suspend fun getConfig(): StrategyConfig?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConfig(config: StrategyConfig)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConfigIfAbsent(config: StrategyConfig)

    @Query("SELECT * FROM strategy_rules ORDER BY priority ASC, id ASC")
    fun observeRules(): Flow<List<StrategyRule>>

    @Query("SELECT * FROM strategy_rules ORDER BY priority ASC, id ASC")
    suspend fun getRules(): List<StrategyRule>

    @Query("SELECT COUNT(*) FROM strategy_rules")
    suspend fun countRules(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRule(rule: StrategyRule): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRules(rules: List<StrategyRule>)

    @Update
    suspend fun updateRule(rule: StrategyRule)

    @Delete
    suspend fun deleteRule(rule: StrategyRule)

    @Query("DELETE FROM strategy_rules WHERE name IN (:names)")
    suspend fun deleteRulesByNames(names: List<String>)

    @Query("SELECT * FROM round_records ORDER BY timestampMs DESC, id DESC LIMIT 200")
    fun observeRecentRounds(): Flow<List<RoundRecord>>

    @Query("SELECT * FROM round_records WHERE stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NOT NULL ORDER BY timestampMs DESC, id DESC LIMIT 5")
    fun observeLastFiveBetResults(): Flow<List<RoundRecord>>

    @Query("SELECT * FROM round_records WHERE stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NULL ORDER BY timestampMs DESC, id DESC LIMIT 20")
    fun observeRecentUnverifiedBets(): Flow<List<RoundRecord>>

    @Query("SELECT * FROM round_records ORDER BY timestampMs DESC, id DESC LIMIT 200")
    suspend fun getRecentRoundsOnce(): List<RoundRecord>

    @Query("SELECT * FROM round_records WHERE timestampMs >= :dayStartMs AND timestampMs < :dayEndMs ORDER BY timestampMs ASC, id ASC")
    suspend fun getRoundsInRangeOnce(dayStartMs: Long, dayEndMs: Long): List<RoundRecord>

    @Query("SELECT roundId FROM round_records WHERE roundId LIKE :prefixLike")
    suspend fun getRoundIdsWithPrefix(prefixLike: String): List<String>

    @Query("SELECT * FROM round_records WHERE roundId = :roundId ORDER BY id DESC LIMIT 1")
    suspend fun findRoundByRoundId(roundId: String): RoundRecord?

    @Query("SELECT COALESCE(SUM(profitDelta), 0.0) FROM round_records WHERE timestampMs >= :dayStartMs AND timestampMs < :dayEndMs AND stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NOT NULL")
    fun observeTodayProfitInRange(dayStartMs: Long, dayEndMs: Long): Flow<Double>

    @Query("SELECT COALESCE(SUM(profitDelta), 0.0) FROM round_records WHERE timestampMs >= :dayStartMs AND timestampMs < :dayEndMs AND stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NOT NULL")
    suspend fun getTodayProfitInRangeOnce(dayStartMs: Long, dayEndMs: Long): Double

    @Query("""
        SELECT
            COALESCE(SUM(CASE WHEN stakePlaced IS NOT NULL AND stakePlaced > 0 AND won = 1 THEN 1 ELSE 0 END), 0) AS confirmedWins,
            COALESCE(SUM(CASE WHEN stakePlaced IS NOT NULL AND stakePlaced > 0 AND won = 0 THEN 1 ELSE 0 END), 0) AS confirmedLosses,
            COALESCE(SUM(CASE WHEN stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NOT NULL THEN profitDelta ELSE 0.0 END), 0.0) AS confirmedProfit,
            COALESCE(SUM(CASE WHEN stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NULL THEN 1 ELSE 0 END), 0) AS pendingOrUnverifiedCount,
            COALESCE(SUM(CASE WHEN stakePlaced IS NULL OR stakePlaced <= 0 THEN 1 ELSE 0 END), 0) AS observationOnlyCount
        FROM round_records
        WHERE timestampMs >= :dayStartMs AND timestampMs < :dayEndMs
    """)
    fun observeDailyOutcomeSummary(dayStartMs: Long, dayEndMs: Long): Flow<DailyOutcomeSummary>

    @Query("""
        SELECT
            COALESCE(SUM(CASE WHEN stakePlaced IS NOT NULL AND stakePlaced > 0 AND won = 1 THEN 1 ELSE 0 END), 0) AS confirmedWins,
            COALESCE(SUM(CASE WHEN stakePlaced IS NOT NULL AND stakePlaced > 0 AND won = 0 THEN 1 ELSE 0 END), 0) AS confirmedLosses,
            COALESCE(SUM(CASE WHEN stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NOT NULL THEN profitDelta ELSE 0.0 END), 0.0) AS confirmedProfit,
            COALESCE(SUM(CASE WHEN stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NULL THEN 1 ELSE 0 END), 0) AS pendingOrUnverifiedCount,
            COALESCE(SUM(CASE WHEN stakePlaced IS NULL OR stakePlaced <= 0 THEN 1 ELSE 0 END), 0) AS observationOnlyCount
        FROM round_records
        WHERE timestampMs >= :dayStartMs AND timestampMs < :dayEndMs
    """)
    suspend fun getDailyOutcomeSummaryOnce(dayStartMs: Long, dayEndMs: Long): DailyOutcomeSummary

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRound(round: RoundRecord): Long

    @Update
    suspend fun updateRound(round: RoundRecord)

    /**
     * Atomic, duplicate-safe round write. A confirmed row is immutable: later unverified, NO BET or
     * conflicting writes can never overwrite or duplicate it. When a pending row is promoted its
     * original event timestamp is kept so a result confirmed after midnight stays in the day the
     * round actually happened instead of jumping into the next day's totals.
     */
    @Transaction
    suspend fun insertRoundSafelyWithStatus(round: RoundRecord): RoundWriteResult {
        val cleanId = round.roundId.trim()
        if (cleanId.isNotEmpty()) {
            val existing = findRoundByRoundId(cleanId)
            if (existing != null) {
                val eventTimestampMs = existing.timestampMs.takeIf { it > 0L } ?: round.timestampMs
                val resolvedSiteName = round.siteName.takeIf { it.isNotBlank() } ?: existing.siteName
                if (existing.won != null) {
                    // Never overwrite or duplicate an already-confirmed win/loss record.
                    return RoundWriteResult(
                        rowId = existing.id,
                        status = RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED,
                        previousWon = existing.won,
                        previousStake = existing.stakePlaced,
                        newWon = round.won,
                        newStake = round.stakePlaced
                    )
                }
                if (round.won != null && round.stakePlaced != null && round.stakePlaced > 0.0) {
                    // Promote an unverified/pending record only when a confirmed outcome arrives.
                    updateRound(
                        round.copy(
                            id = existing.id,
                            roundId = cleanId,
                            timestampMs = eventTimestampMs,
                            siteName = resolvedSiteName
                        )
                    )
                    return RoundWriteResult(
                        rowId = existing.id,
                        status = RoundWriteStatus.PROMOTED_TO_CONFIRMED,
                        previousWon = existing.won,
                        previousStake = existing.stakePlaced,
                        newWon = round.won,
                        newStake = round.stakePlaced
                    )
                }
                if (round.won == null &&
                    round.stakePlaced == null &&
                    round.strategyName == "NO BET" &&
                    existing.stakePlaced != null &&
                    existing.stakePlaced > 0.0
                ) {
                    // Resolve a previously unverified placed-bet row to NO BET so it stops counting as pending.
                    updateRound(
                        round.copy(
                            id = existing.id,
                            roundId = cleanId,
                            timestampMs = eventTimestampMs,
                            siteName = resolvedSiteName
                        )
                    )
                    return RoundWriteResult(
                        rowId = existing.id,
                        status = RoundWriteStatus.PROMOTED_TO_NO_BET,
                        previousWon = existing.won,
                        previousStake = existing.stakePlaced,
                        newWon = null,
                        newStake = null
                    )
                }
                val existingHasStake = existing.stakePlaced != null && existing.stakePlaced > 0.0
                val incomingHasStake = round.stakePlaced != null && round.stakePlaced > 0.0
                if (!existingHasStake && incomingHasStake && round.won == null) {
                    // The placed stake was only proven after an observation-only row was written.
                    // Upgrade that row so a real placed bet is never hidden in the observation-only
                    // bucket (and stays visible as a pending settlement).
                    updateRound(
                        round.copy(
                            id = existing.id,
                            roundId = cleanId,
                            timestampMs = eventTimestampMs,
                            won = null,
                            profitDelta = 0.0,
                            crashMultiplier = if (round.crashMultiplier > 0.0) round.crashMultiplier else existing.crashMultiplier,
                            siteName = resolvedSiteName
                        )
                    )
                    return RoundWriteResult(
                        rowId = existing.id,
                        status = RoundWriteStatus.PROMOTED_UNVERIFIED_DETAILS,
                        previousWon = existing.won,
                        previousStake = existing.stakePlaced,
                        newWon = null,
                        newStake = round.stakePlaced
                    )
                }
                return RoundWriteResult(
                    rowId = existing.id,
                    status = RoundWriteStatus.DUPLICATE_UNVERIFIED_SKIPPED,
                    previousWon = existing.won,
                    previousStake = existing.stakePlaced,
                    newWon = round.won,
                    newStake = round.stakePlaced
                )
            }
        }
        val insertedId = insertRound(round.copy(roundId = cleanId))
        return RoundWriteResult(
            rowId = insertedId,
            status = RoundWriteStatus.INSERTED,
            previousWon = null,
            previousStake = null,
            newWon = round.won,
            newStake = round.stakePlaced
        )
    }

    @Transaction
    suspend fun insertRoundSafely(round: RoundRecord): Long = insertRoundSafelyWithStatus(round).rowId

    @Query("SELECT * FROM diagnostic_logs ORDER BY timestampMs DESC, id DESC LIMIT 300")
    fun observeLogs(): Flow<List<DiagnosticLogEntry>>

    @Insert
    suspend fun insertLog(entry: DiagnosticLogEntry)

    @Query("DELETE FROM diagnostic_logs WHERE id NOT IN (SELECT id FROM diagnostic_logs ORDER BY timestampMs DESC, id DESC LIMIT 500)")
    suspend fun trimOldLogs()

    @Query("DELETE FROM diagnostic_logs")
    suspend fun clearLogs()

    // ---- session wipe (preserve today's settled AND today's placed pending/unverified records) ----
    @Query("DELETE FROM round_records WHERE NOT (stakePlaced IS NOT NULL AND stakePlaced > 0 AND timestampMs >= :dayStartMs)")
    suspend fun clearUnsettledAndHistoricalRounds(dayStartMs: Long)

    /**
     * Removes observation-only rows and unsettled non-placed rows while preserving every settled
     * (confirmed win/loss) record on ANY date plus today's placed-but-unsettled bets. Settled
     * results are daily accounting records, not observations, so session clears must not delete
     * them or the daily report would silently lose earlier days.
     */
    @Query(
        "DELETE FROM round_records WHERE NOT (" +
            "stakePlaced IS NOT NULL AND stakePlaced > 0 AND (won IS NOT NULL OR timestampMs >= :dayStartMs)" +
            ")"
    )
    suspend fun clearObservationsPreservingSettledRounds(dayStartMs: Long)

    @Query("DELETE FROM round_records")
    suspend fun clearRounds()

    @Query("DELETE FROM crash_records")
    suspend fun clearCrashRecords()

    @Query("DELETE FROM multiplier_records")
    suspend fun clearMultiplierRecords()

    @Query("DELETE FROM pattern_occurrences")
    suspend fun clearPatternOccurrences()

    @Query("DELETE FROM notification_history")
    suspend fun clearNotificationHistory()

    // --- 4-Strategy Custom Pattern Architecture ---

    @Query("SELECT * FROM custom_pattern_strategies ORDER BY sortOrder ASC, id ASC")
    fun observeCustomStrategies(): Flow<List<CustomPatternStrategy>>

    @Query("SELECT * FROM custom_pattern_strategies ORDER BY sortOrder ASC, id ASC")
    suspend fun getCustomStrategies(): List<CustomPatternStrategy>

    @Query("SELECT * FROM custom_pattern_strategies WHERE id = :id")
    suspend fun getCustomStrategyById(id: Long): CustomPatternStrategy?

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM custom_pattern_strategies")
    suspend fun getMaxCustomStrategySortOrder(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCustomStrategy(strategy: CustomPatternStrategy): Long

    @Update
    suspend fun updateCustomStrategy(strategy: CustomPatternStrategy)

    @Query("UPDATE custom_pattern_strategies SET isEnabled = :enabled WHERE id = :id")
    suspend fun setCustomStrategyEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE custom_pattern_strategies SET notificationEnabled = :enabled WHERE id = :id")
    suspend fun setCustomStrategyNotificationsEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM custom_pattern_strategies WHERE id = :id")
    suspend fun deleteCustomStrategyById(id: Long)

    /**
     * Atomically inserts one generated default pattern definition.
     * Re-checks inside the transaction so concurrent seeding paths (database init, repository
     * init, engine init) can never create a second row for the same default or add a default
     * once a valid user-created strategy exists.
     */
    @Transaction
    suspend fun insertDefaultStrategyIfAbsent(strategy: com.example.data.model.CustomPatternStrategy): Boolean {
        val existing = getCustomStrategies()
        if (existing.any { it.isValidUserCreatedStrategy() }) return false
        if (existing.any { row ->
                row.isDefaultPatternDefinition() &&
                    row.name.trim().equals(strategy.name.trim(), ignoreCase = true)
            }
        ) {
            return false
        }
        upsertCustomStrategy(strategy.copy(isDefaultGenerated = true))
        return true
    }

    /**
     * Clears the transient match flags that are only meaningful for the process that computed them.
     * Trigger/evaluation keys are preserved so acknowledged occurrences are not replayed.
     */
    @Query("UPDATE custom_pattern_strategies SET currentlyReached = 0, currentlyApproaching = 0")
    suspend fun clearTransientDetectionState(): Int

    @Query("SELECT * FROM pattern_occurrences ORDER BY triggerTimestampMs DESC, id DESC LIMIT 500")
    fun observePatternOccurrences(): Flow<List<PatternOccurrenceRecord>>

    @Query("SELECT * FROM pattern_occurrences ORDER BY triggerTimestampMs ASC, id ASC")
    suspend fun getPatternOccurrences(): List<PatternOccurrenceRecord>

    @Query("SELECT id FROM pattern_occurrences WHERE occurrenceKey = :occurrenceKey LIMIT 1")
    suspend fun findPatternOccurrenceIdByKey(occurrenceKey: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPatternOccurrence(record: PatternOccurrenceRecord): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPatternOccurrences(records: List<PatternOccurrenceRecord>)

    @Transaction
    suspend fun insertPatternOccurrenceIfAbsent(record: PatternOccurrenceRecord): Long {
        if (record.occurrenceKey.isBlank()) {
            return insertPatternOccurrence(record)
        }
        val existingId = findPatternOccurrenceIdByKey(record.occurrenceKey)
        if (existingId != null) return existingId
        return insertPatternOccurrence(record)
    }

    @Transaction
    suspend fun insertPatternOccurrencesIfAbsent(records: List<PatternOccurrenceRecord>): Int {
        if (records.isEmpty()) return 0
        var inserted = 0
        val seenInBatch = HashSet<String>(records.size)
        for (record in records) {
            val key = record.occurrenceKey.trim()
            if (key.isNotEmpty()) {
                if (!seenInBatch.add(key)) continue
                if (findPatternOccurrenceIdByKey(key) != null) continue
            }
            insertPatternOccurrence(record.copy(occurrenceKey = key))
            inserted++
        }
        return inserted
    }

    @Query("SELECT * FROM crash_records ORDER BY crashTimestamp ASC, id ASC")
    fun observeCrashRecords(): Flow<List<CrashRecord>>

    @Query("SELECT * FROM crash_records ORDER BY crashTimestamp ASC, id ASC")
    suspend fun getCrashRecords(): List<CrashRecord>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCrashRecord(record: CrashRecord): Long

    @Query("SELECT * FROM multiplier_records ORDER BY crashTimestamp ASC, id ASC")
    fun observeMultiplierRecords(): Flow<List<MultiplierRecord>>

    @Query("SELECT * FROM multiplier_records ORDER BY crashTimestamp ASC, id ASC")
    suspend fun getMultiplierRecords(): List<MultiplierRecord>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMultiplierRecord(record: MultiplierRecord): Long

    @Query("SELECT * FROM alarm_profiles")
    fun observeAlarmProfiles(): Flow<List<AlarmProfileEntity>>

    @Query("SELECT * FROM alarm_profiles")
    suspend fun getAlarmProfiles(): List<AlarmProfileEntity>

    @Query("SELECT * FROM alarm_profiles WHERE categoryName = :categoryName")
    suspend fun getAlarmProfile(categoryName: String): AlarmProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlarmProfile(profile: AlarmProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlarmProfiles(profiles: List<AlarmProfileEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlarmProfilesIfAbsent(profiles: List<AlarmProfileEntity>)

    @Query("SELECT * FROM notification_settings WHERE id = 1")
    fun observeNotificationSettings(): Flow<NotificationSettings?>

    @Query("SELECT * FROM notification_settings WHERE id = 1")
    suspend fun getNotificationSettings(): NotificationSettings?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNotificationSettings(settings: NotificationSettings)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNotificationSettingsIfAbsent(settings: NotificationSettings)

    @Query("SELECT * FROM notification_history ORDER BY timestampMs DESC, id DESC LIMIT 200")
    fun observeNotificationHistory(): Flow<List<NotificationHistoryRecord>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotificationHistory(record: NotificationHistoryRecord): Long

    @Query("UPDATE notification_history SET interactionStatus = :status WHERE id = :id")
    suspend fun updateNotificationInteractionStatus(id: Long, status: NotificationInteractionStatus)

    @Query("SELECT * FROM target_observation_cycles ORDER BY startTimestampMs DESC, id DESC LIMIT 200")
    fun observeTargetObservationCycles(): Flow<List<TargetObservationCycleEntity>>

    @Query("SELECT * FROM target_observation_cycles ORDER BY startTimestampMs DESC, id DESC LIMIT 200")
    suspend fun getTargetObservationCycles(): List<TargetObservationCycleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTargetObservationCycle(cycle: TargetObservationCycleEntity): Long

    @Query("DELETE FROM target_observation_cycles")
    suspend fun clearTargetObservationCycles()
}
