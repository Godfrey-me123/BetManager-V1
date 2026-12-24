package com.example.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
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

    @Query("SELECT * FROM round_records WHERE stakePlaced IS NOT NULL AND stakePlaced > 0 ORDER BY timestampMs DESC, id DESC LIMIT 5")
    fun observeLastFiveBetResults(): Flow<List<RoundRecord>>

    @Query("SELECT * FROM round_records ORDER BY timestampMs DESC, id DESC LIMIT 50")
    suspend fun getRecentRoundsOnce(): List<RoundRecord>

    @Query("SELECT COALESCE(SUM(profitDelta), 0.0) FROM round_records WHERE timestampMs >= :dayStartMs AND stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NOT NULL")
    fun observeTodayProfit(dayStartMs: Long): Flow<Double>

    @Query("SELECT COALESCE(SUM(profitDelta), 0.0) FROM round_records WHERE timestampMs >= :dayStartMs AND stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NOT NULL")
    suspend fun getTodayProfitOnce(dayStartMs: Long): Double

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRound(round: RoundRecord): Long

    @Query("SELECT * FROM diagnostic_logs ORDER BY timestampMs DESC, id DESC LIMIT 300")
    fun observeLogs(): Flow<List<DiagnosticLogEntry>>

    @Insert
    suspend fun insertLog(entry: DiagnosticLogEntry)

    @Query("DELETE FROM diagnostic_logs WHERE id NOT IN (SELECT id FROM diagnostic_logs ORDER BY timestampMs DESC, id DESC LIMIT 500)")
    suspend fun trimOldLogs()

    @Query("DELETE FROM diagnostic_logs")
    suspend fun clearLogs()

    // ---- session wipe (app closed / exited / fresh launch) ----
    @Query("DELETE FROM round_records WHERE NOT (stakePlaced IS NOT NULL AND stakePlaced > 0 AND won IS NOT NULL AND timestampMs >= :dayStartMs)")
    suspend fun clearUnsettledAndHistoricalRounds(dayStartMs: Long)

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

    @Query("SELECT * FROM pattern_occurrences ORDER BY triggerTimestampMs DESC, id DESC LIMIT 500")
    fun observePatternOccurrences(): Flow<List<PatternOccurrenceRecord>>

    @Query("SELECT * FROM pattern_occurrences ORDER BY triggerTimestampMs ASC, id ASC")
    suspend fun getPatternOccurrences(): List<PatternOccurrenceRecord>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPatternOccurrence(record: PatternOccurrenceRecord): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPatternOccurrences(records: List<PatternOccurrenceRecord>)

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
