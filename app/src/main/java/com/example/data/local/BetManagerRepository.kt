package com.example.data.local

import android.content.Context
import com.example.data.model.AlarmProfileCategory
import com.example.data.model.AlarmProfileEntity
import com.example.data.model.CrashRecord
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.DiagnosticLogEntry
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.LogCategory
import com.example.data.model.MultiplierRecord
import com.example.data.model.NotificationHistoryRecord
import com.example.data.model.NotificationInteractionStatus
import com.example.data.model.NotificationSettings
import com.example.data.model.PatternOccurrenceRecord
import com.example.data.model.RoundRecord
import com.example.data.engine.TargetObservationCycle
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class AuthoritativeProgression(
    val currentStake: Double,
    val consecutiveLosses: Int,
    val recoveryDeficit: Double,
    val version: Long = 0L,
    val updatedAtMs: Long = 0L
)

class BetManagerRepository(
    private val context: Context,
    private val dao: BetManagerDao
) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val progressionPrefsLock = Any()
    private val balancePrefsLock = Any()
    private val roundSigPrefsLock = Any()
    private val configMutex = Mutex()

    private val _handAutoBetFlow = MutableStateFlow(prefs.getBoolean(KEY_HAND_AUTO_BET, false))
    val handAutoBetFlow: StateFlow<Boolean> = _handAutoBetFlow.asStateFlow()

    private val _alarmHighSignalFlow = MutableStateFlow(prefs.getBoolean(KEY_ALARM_HIGH_SIGNAL, true))
    val alarmHighSignalFlow: StateFlow<Boolean> = _alarmHighSignalFlow.asStateFlow()

    private val _preSignalNotificationFlow = MutableStateFlow(prefs.getBoolean(KEY_PRESIGNAL_NOTIFICATION, true))
    val preSignalNotificationFlow: StateFlow<Boolean> = _preSignalNotificationFlow.asStateFlow()

    private val _alertSoundFlow = MutableStateFlow(prefs.getBoolean(KEY_ALERT_SOUND, true))
    val alertSoundFlow: StateFlow<Boolean> = _alertSoundFlow.asStateFlow()

    private val _alertVibrationFlow = MutableStateFlow(prefs.getBoolean(KEY_ALERT_VIBRATION, true))
    val alertVibrationFlow: StateFlow<Boolean> = _alertVibrationFlow.asStateFlow()

    private val _gameExitAlarmFlow = MutableStateFlow(prefs.getBoolean(KEY_GAME_EXIT_ALARM, true))
    val gameExitAlarmFlow: StateFlow<Boolean> = _gameExitAlarmFlow.asStateFlow()

    val configFlow: Flow<StrategyConfig> = dao.observeConfig().map {
        (it ?: StrategyConfig()).normalized().copy(resetAfterWin = true)
    }
    val keepScreenAwakeFlow: Flow<Boolean> = configFlow
        .map { it.keepScreenAwake }
        .distinctUntilChanged()
    val rulesFlow: Flow<List<StrategyRule>> = dao.observeRules()
    val recentRoundsFlow: Flow<List<RoundRecord>> = dao.observeRecentRounds()
    val lastFiveBetResultsFlow: Flow<List<RoundRecord>> = dao.observeLastFiveBetResults()
    val unverifiedBetsFlow: Flow<List<RoundRecord>> = dao.observeRecentUnverifiedBets()
    val logsFlow: Flow<List<DiagnosticLogEntry>> = dao.observeLogs()

    private val _dayBoundsFlow = MutableStateFlow(dayBoundsMs())
    val dayBoundsFlow: StateFlow<Pair<Long, Long>> = _dayBoundsFlow.asStateFlow()

    val customStrategiesFlow: Flow<List<CustomPatternStrategy>> = dao.observeCustomStrategies()
    val patternOccurrencesFlow: Flow<List<PatternOccurrenceRecord>> = dao.observePatternOccurrences()
    val crashRecordsFlow: Flow<List<CrashRecord>> = dao.observeCrashRecords()
    val multiplierRecordsFlow: Flow<List<MultiplierRecord>> = dao.observeMultiplierRecords()
    val alarmProfilesFlow: Flow<List<AlarmProfileEntity>> = dao.observeAlarmProfiles()
    val notificationSettingsFlow: Flow<NotificationSettings> =
        dao.observeNotificationSettings().map { it ?: NotificationSettings() }
    val notificationHistoryFlow: Flow<List<NotificationHistoryRecord>> = dao.observeNotificationHistory()
    val targetObservationCyclesFlow: Flow<List<TargetObservationCycle>> = dao.observeTargetObservationCycles().map { list ->
        list.map { TargetObservationCycle.fromEntity(it) }
    }

    fun refreshDayBounds(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ) {
        val next = dayBoundsMs(nowMs, timeZone)
        if (_dayBoundsFlow.value != next) {
            _dayBoundsFlow.value = next
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun todayProfitFlow(): Flow<Double> {
        refreshDayBounds()
        return _dayBoundsFlow.flatMapLatest { (startMs, endMs) ->
            dao.observeTodayProfitInRange(startMs, endMs)
        }
    }

    fun todayProfitFlow(nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): Flow<Double> {
        val (startMs, endMs) = dayBoundsMs(nowMs, timeZone)
        return dao.observeTodayProfitInRange(startMs, endMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun dailyOutcomeSummaryFlow(): Flow<DailyOutcomeSummary> {
        refreshDayBounds()
        return _dayBoundsFlow.flatMapLatest { (startMs, endMs) ->
            dao.observeDailyOutcomeSummary(startMs, endMs)
        }
    }

    fun dailyOutcomeSummaryFlow(
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Flow<DailyOutcomeSummary> {
        val (startMs, endMs) = dayBoundsMs(nowMs, timeZone)
        return dao.observeDailyOutcomeSummary(startMs, endMs)
    }

    suspend fun getDailyOutcomeSummary(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): DailyOutcomeSummary {
        val (startMs, endMs) = dayBoundsMs(nowMs, timeZone)
        return dao.getDailyOutcomeSummaryOnce(startMs, endMs)
    }

    suspend fun getTargetObservationCycles(): List<TargetObservationCycle> {
        return dao.getTargetObservationCycles().map { TargetObservationCycle.fromEntity(it) }
    }

    suspend fun upsertTargetObservationCycle(cycle: TargetObservationCycle): Long =
        runDbWrite("upsertTargetObservationCycle") {
            dao.upsertTargetObservationCycle(cycle.toEntity())
        }

    suspend fun clearTargetObservationCycles() =
        runDbWrite("clearTargetObservationCycles") {
            dao.clearTargetObservationCycles()
        }

    suspend fun ensureInitialized() = runDbWrite("ensureInitialized") {
        refreshDayBounds()
        BetManagerDatabase.seedDefaultsIfNeeded(dao)
    }

    suspend fun getConfig(): StrategyConfig = (dao.getConfig() ?: StrategyConfig()).normalized().copy(resetAfterWin = true)

    suspend fun saveConfig(config: StrategyConfig) = configMutex.withLock {
        val current = dao.getConfig()
        val safeConfig = if (!config.baseStake.isFinite() || config.baseStake <= 0.0) {
            val fallbackBase = current?.baseStake?.takeIf { it.isFinite() && it > 0.0 } ?: StrategyConfig().baseStake
            runCatching {
                android.util.Log.w(
                    "BetManagerRepo",
                    "Rejected invalid baseStake=${config.baseStake} in saveConfig; preserving stored baseStake=$fallbackBase"
                )
            }
            config.copy(baseStake = fallbackBase)
        } else {
            config
        }
        runDbWrite("saveConfig") {
            dao.upsertConfig(safeConfig.normalized().copy(resetAfterWin = true))
        }
    }

    suspend fun updateConfig(transform: (StrategyConfig) -> StrategyConfig): StrategyConfig = configMutex.withLock {
        val current = (dao.getConfig() ?: StrategyConfig()).normalized().copy(resetAfterWin = true)
        val candidate = transform(current)
        val safeCandidate = if (!candidate.baseStake.isFinite() || candidate.baseStake <= 0.0) {
            val fallbackBase = current.baseStake.takeIf { it.isFinite() && it > 0.0 } ?: StrategyConfig().baseStake
            runCatching {
                android.util.Log.w(
                    "BetManagerRepo",
                    "Rejected invalid baseStake=${candidate.baseStake} in updateConfig; preserving stored baseStake=$fallbackBase"
                )
            }
            candidate.copy(baseStake = fallbackBase)
        } else {
            candidate
        }
        val normalized = safeCandidate.normalized().copy(resetAfterWin = true)
        runDbWrite("updateConfig") {
            dao.upsertConfig(normalized)
        }
        normalized
    }

    suspend fun getRules(): List<StrategyRule> = dao.getRules()

    suspend fun insertRule(rule: StrategyRule): Long = dao.insertRule(rule)

    suspend fun updateRule(rule: StrategyRule) = dao.updateRule(rule)

    suspend fun deleteRule(rule: StrategyRule) = runDbWrite("deleteRule") {
        dao.deleteRule(rule)
        if (dao.getRules().isEmpty()) {
            BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao)
        }
    }

    // --- 4-Strategy CustomPatternStrategy & PatternTelemetry ---

    suspend fun getCustomStrategies(): List<CustomPatternStrategy> = dao.getCustomStrategies()

    suspend fun saveCustomStrategy(strategy: CustomPatternStrategy): Long =
        runDbWrite("saveCustomStrategy") {
            val assignedOrder = if (strategy.id == 0L && strategy.sortOrder == 0) {
                dao.getMaxCustomStrategySortOrder() + 1
            } else {
                strategy.sortOrder
            }
            dao.upsertCustomStrategy(strategy.copy(sortOrder = assignedOrder))
        }

    suspend fun updateCustomStrategy(strategy: CustomPatternStrategy) =
        runDbWrite("updateCustomStrategy") {
            dao.updateCustomStrategy(strategy)
        }

    suspend fun setCustomStrategyEnabled(id: Long, enabled: Boolean) =
        runDbWrite("setCustomStrategyEnabled") {
            dao.setCustomStrategyEnabled(id, enabled)
        }

    suspend fun setCustomStrategyNotificationsEnabled(id: Long, enabled: Boolean) =
        runDbWrite("setCustomStrategyNotificationsEnabled") {
            dao.setCustomStrategyNotificationsEnabled(id, enabled)
        }

    suspend fun deleteCustomStrategy(id: Long) =
        runDbWrite("deleteCustomStrategy") {
            val deletedWasDefault = dao.getCustomStrategyById(id)?.isDefaultPatternDefinition() == true
            dao.deleteCustomStrategyById(id)
            if (!deletedWasDefault && dao.getRules().isEmpty()) {
                BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao)
            }
        }

    suspend fun swapStrategyOrder(firstId: Long, secondId: Long) =
        runDbWrite("swapStrategyOrder") {
            val list = dao.getCustomStrategies()
            val firstIdx = list.indexOfFirst { it.id == firstId }
            val secondIdx = list.indexOfFirst { it.id == secondId }
            if (firstIdx < 0 || secondIdx < 0) return@runDbWrite

            val reordered = list.mapIndexed { idx, s ->
                when (idx) {
                    firstIdx -> s.copy(sortOrder = secondIdx)
                    secondIdx -> s.copy(sortOrder = firstIdx)
                    else -> s.copy(sortOrder = idx)
                }
            }
            reordered.forEach { dao.upsertCustomStrategy(it) }
        }

    suspend fun getCrashRecords(): List<CrashRecord> = dao.getCrashRecords()

    suspend fun insertConfirmedCrashIfAbsent(
        crashRecord: CrashRecord,
        multiplierRecord: MultiplierRecord
    ): Long = runDbWrite("insertConfirmedCrashIfAbsent") {
        dao.insertMultiplierRecord(multiplierRecord)
        dao.insertCrashRecord(crashRecord)
    }

    suspend fun getMultiplierRecords(): List<MultiplierRecord> = dao.getMultiplierRecords()

    suspend fun recordPatternOccurrences(records: List<PatternOccurrenceRecord>) =
        runDbWrite("recordPatternOccurrences") {
            if (records.isNotEmpty()) {
                dao.insertPatternOccurrencesIfAbsent(records)
            }
        }

    suspend fun recordPatternOccurrence(record: PatternOccurrenceRecord): Long =
        runDbWrite("recordPatternOccurrence") {
            dao.insertPatternOccurrenceIfAbsent(record)
        }

    suspend fun getNotificationSettings(): NotificationSettings {
        return dao.getNotificationSettings() ?: NotificationSettings()
    }

    suspend fun saveNotificationSettings(settings: NotificationSettings) =
        runDbWrite("saveNotificationSettings") {
            dao.upsertNotificationSettings(settings)
        }

    suspend fun getAlarmProfiles(): List<AlarmProfileEntity> {
        val existing = dao.getAlarmProfiles()
        return if (existing.isEmpty()) {
            runDbWrite("seedAlarmProfiles") {
                AlarmProfileEntity.defaultProfiles().also { dao.insertAlarmProfilesIfAbsent(it) }
            }
        } else {
            existing
        }
    }

    suspend fun getAlarmProfile(category: AlarmProfileCategory): AlarmProfileEntity? {
        return dao.getAlarmProfile(category.name)
    }

    suspend fun saveAlarmProfile(profile: AlarmProfileEntity) =
        runDbWrite("saveAlarmProfile") {
            dao.upsertAlarmProfile(profile)
        }

    suspend fun addNotificationHistory(record: NotificationHistoryRecord): Long =
        runDbWrite("addNotificationHistory") {
            dao.insertNotificationHistory(record)
        }

    suspend fun markNotificationInteraction(id: Long, status: NotificationInteractionStatus) =
        runDbWrite("markNotificationInteraction") {
            dao.updateNotificationInteractionStatus(id, status)
        }

    suspend fun getRecentRounds(): List<RoundRecord> = dao.getRecentRoundsOnce()

    suspend fun getRoundsInDay(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<RoundRecord> {
        val (startMs, endMs) = dayBoundsMs(nowMs, timeZone)
        return dao.getRoundsInRangeOnce(startMs, endMs)
    }

    suspend fun getMaxStoredRoundNumber(prefix: String = "R-"): Int {
        return runCatching {
            dao.getRoundIdsWithPrefix("$prefix%")
                .mapNotNull { it.removePrefix(prefix).toIntOrNull() }
                .maxOrNull() ?: 0
        }.getOrElse { err ->
            com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(
                context,
                "BetManagerRepository.getMaxStoredRoundNumber",
                err
            )
            0
        }
    }

    suspend fun findRoundByRoundId(roundId: String): RoundRecord? = dao.findRoundByRoundId(roundId.trim())

    suspend fun recordRoundWithStatus(round: RoundRecord): RoundWriteResult {
        if (!round.profitDelta.isFinite() || !round.crashMultiplier.isFinite()) {
            val err = IllegalArgumentException(
                "Invalid non-finite round metrics for ${round.roundId}: crash=${round.crashMultiplier}, profitDelta=${round.profitDelta}"
            )
            runCatching { android.util.Log.e("BetManagerRepo", err.message.orEmpty(), err) }
            com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(
                context,
                "BetManagerRepository.recordRoundWithStatus",
                err
            )
            throw err
        }
        val sanitizedRound = if (round.stakePlaced != null && (!round.stakePlaced.isFinite() || round.stakePlaced <= 0.0)) {
            if (round.won != null) {
                val err = IllegalArgumentException(
                    "Invalid stakePlaced=${round.stakePlaced} for confirmed round ${round.roundId}"
                )
                runCatching { android.util.Log.e("BetManagerRepo", err.message.orEmpty(), err) }
                com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(
                    context,
                    "BetManagerRepository.recordRoundWithStatus",
                    err
                )
                throw err
            }
            round.copy(stakePlaced = null, profitDelta = 0.0)
        } else {
            round
        }
        val result = runDbWrite("recordRoundWithStatus") {
            dao.insertRoundSafelyWithStatus(sanitizedRound)
        }
        runCatching {
            android.util.Log.i(
                "BetManagerRepo",
                "recordRound id=${sanitizedRound.roundId} status=${result.status} (${describeWriteStatus(result)}) " +
                    "rowId=${result.rowId} prevWon=${result.previousWon}/${result.previousStake} " +
                    "newWon=${result.newWon}/${result.newStake} timestamp=${sanitizedRound.timestampMs} " +
                    "profit=${sanitizedRound.profitDelta}"
            )
        }
        return result
    }

    private fun describeWriteStatus(result: RoundWriteResult): String = when (result.status) {
        RoundWriteStatus.INSERTED -> "new row persisted"
        RoundWriteStatus.PROMOTED_TO_CONFIRMED -> "pending row promoted to confirmed ${result.newWon}"
        RoundWriteStatus.PROMOTED_TO_NO_BET -> "pending row resolved to NO BET"
        RoundWriteStatus.PROMOTED_UNVERIFIED_DETAILS -> "observation row upgraded with placed stake"
        RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED -> "duplicate rejected: outcome already confirmed"
        RoundWriteStatus.DUPLICATE_UNVERIFIED_SKIPPED -> "duplicate rejected: nothing newer to persist"
    }

    suspend fun recordRound(round: RoundRecord): Long = recordRoundWithStatus(round).rowId

    fun getMappedRoundId(roundSignature: String): String? = synchronized(roundSigPrefsLock) {
        if (roundSignature.isBlank()) return@synchronized null
        val raw = prefs.getString(KEY_ROUND_SIG_TO_ID, null) ?: return@synchronized null
        val json = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return@synchronized null
        json.optString(roundSignature, "").takeIf { it.isNotBlank() }
    }

    fun saveMappedRoundId(roundSignature: String, roundId: String) = synchronized(roundSigPrefsLock) {
        if (roundSignature.isBlank() || roundId.isBlank()) return@synchronized
        val raw = prefs.getString(KEY_ROUND_SIG_TO_ID, null)
        val json = runCatching { if (raw != null) org.json.JSONObject(raw) else org.json.JSONObject() }
            .getOrElse { org.json.JSONObject() }
        if (json.has(roundSignature)) return@synchronized
        val keys = mutableListOf<String>()
        val iter = json.keys()
        while (iter.hasNext()) keys.add(iter.next())
        if (keys.size >= 200) {
            keys.take(keys.size - 199).forEach { json.remove(it) }
        }
        json.put(roundSignature, roundId.trim())
        prefs.edit().putString(KEY_ROUND_SIG_TO_ID, json.toString()).commit()
    }

    suspend fun getTodayProfit(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Double {
        val (startMs, endMs) = dayBoundsMs(nowMs, timeZone)
        return dao.getTodayProfitInRangeOnce(startMs, endMs)
    }

    private suspend fun <T> runDbWrite(operation: String, block: suspend () -> T): T {
        return try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            runCatching { android.util.Log.e("BetManagerRepo", "DB write failed in $operation", err) }
            com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(
                context,
                "BetManagerRepository.$operation",
                err
            )
            throw err
        }
    }

    suspend fun log(category: LogCategory, message: String, details: String = "") {
        runCatching {
            dao.insertLog(
                DiagnosticLogEntry(
                    timestampMs = System.currentTimeMillis(),
                    category = category,
                    message = message,
                    details = details
                )
            )
            dao.trimOldLogs()
        }.onFailure { err ->
            if (err is CancellationException) throw err
            runCatching { android.util.Log.e("BetManagerRepo", "DB log write failed for ${category.name}", err) }
        }
    }

    suspend fun clearLogs() = runDbWrite("clearLogs") { dao.clearLogs() }

    /**
     * Wipes persisted SharedPreferences session state (stake/progression keys, continuous recovery
     * owner, consumed triggers, calibrated bounds, and saved game-session snapshot) while
     * preserving user settings, strategies, alarm/notification preferences, overlay positions,
     * and database records.
     */
    suspend fun clearSessionData() {
        synchronized(progressionPrefsLock) {
            prefs.edit()
                .remove(KEY_CURRENT_STAKE)
                .remove(KEY_CURRENT_STAKE_EXACT)
                .remove(KEY_CONSECUTIVE_LOSSES)
                .remove(KEY_RECOVERY_DEFICIT)
                .remove(KEY_RECOVERY_DEFICIT_EXACT)
                .remove(KEY_PROGRESSION_VERSION)
                .remove(KEY_PROGRESSION_UPDATED_AT)
                .remove(KEY_LAST_CONFIRMED_WIN_VERSION)
                .remove(KEY_LAST_CONFIRMED_WIN_EPOCH)
                .remove(KEY_OUTCOME_APPLIED_SIGNATURES)
                .remove(KEY_RECOVERY_OWNER_ID)
                .remove(KEY_RECOVERY_RULE_DB_ID)
                .remove(KEY_RECOVERY_OWNER_NAME)
                .remove(KEY_CONSUMED_TRIGGERS)
                .remove(KEY_TARGET_BOUNDS)
                .remove(KEY_HAND_DROP_BOUNDS)
                .remove(KEY_CASHOUT_TARGET_BOUNDS)
                .remove(KEY_CASHOUT_HAND_DROP_BOUNDS)
                .remove(KEY_GAME_SESSION_SNAPSHOT)
                .commit()
        }
    }

    /**
     * Clears crash/multiplier/pattern observation telemetry and observation-only rounds, while
     * preserving every settled win/loss record (any date) plus today's placed-but-unsettled bets.
     * Settled results feed the daily report, so stop/start must never delete them.
     */
    suspend fun clearRecordedGameData() = runDbWrite("clearRecordedGameData") {
        dao.clearObservationsPreservingSettledRounds(startOfTodayMs())
        dao.clearCrashRecords()
        dao.clearMultiplierRecords()
        dao.clearPatternOccurrences()
    }

    suspend fun clearHistoryData() = runDbWrite("clearHistoryData") {
        dao.clearObservationsPreservingSettledRounds(startOfTodayMs())
        dao.clearCrashRecords()
        dao.clearMultiplierRecords()
        dao.clearPatternOccurrences()
        dao.clearNotificationHistory()
        dao.clearLogs()
    }

    fun getGameSessionSnapshot(): GameSessionSnapshot? {
        return GameSessionSnapshot.fromJsonString(prefs.getString(KEY_GAME_SESSION_SNAPSHOT, null))
    }

    fun saveGameSessionSnapshot(snapshot: GameSessionSnapshot) {
        val editor = prefs.edit()
            .putString(KEY_GAME_SESSION_SNAPSHOT, snapshot.toJsonString())
        if (snapshot.intentionallyStopped || !snapshot.sessionActive) {
            editor.commit()
        } else {
            editor.apply()
        }
    }

    fun clearGameSessionSnapshot() {
        prefs.edit()
            .remove(KEY_GAME_SESSION_SNAPSHOT)
            .apply()
    }

    /**
     * Single persisted authoritative progression record for currentStake, consecutiveLosses,
     * and recoveryDeficit.
     */
    fun getAuthoritativeProgression(defaultBase: Double): AuthoritativeProgression = synchronized(progressionPrefsLock) {
        val exactStake = prefs.getString(KEY_CURRENT_STAKE_EXACT, null)?.toDoubleOrNull()
        val legacyStake = prefs.getFloat(KEY_CURRENT_STAKE, -1f).takeIf { it > 0f }?.toDouble()
        val resolvedStake = when {
            exactStake != null && exactStake.isFinite() && exactStake > 0.0 ->
                com.example.data.engine.StakeCalculator.roundCurrency(exactStake)
            legacyStake != null && legacyStake.isFinite() && legacyStake > 0.0 ->
                com.example.data.engine.StakeCalculator.roundCurrency(legacyStake)
            else -> com.example.data.engine.StakeCalculator.roundCurrency(defaultBase)
        }
        val losses = prefs.getInt(KEY_CONSECUTIVE_LOSSES, 0).coerceAtLeast(0)
        val exactDeficit = prefs.getString(KEY_RECOVERY_DEFICIT_EXACT, null)?.toDoubleOrNull()
        val legacyDeficit = prefs.getFloat(KEY_RECOVERY_DEFICIT, 0f).takeIf { it > 0f }?.toDouble()
        val resolvedDeficit = when {
            exactDeficit != null && exactDeficit.isFinite() && exactDeficit > 0.0 ->
                com.example.data.engine.StakeCalculator.roundCurrency(exactDeficit)
            legacyDeficit != null && legacyDeficit.isFinite() && legacyDeficit > 0.0 ->
                com.example.data.engine.StakeCalculator.roundCurrency(legacyDeficit)
            else -> 0.0
        }
        val version = prefs.getLong(KEY_PROGRESSION_VERSION, 0L)
        val updatedAtMs = prefs.getLong(KEY_PROGRESSION_UPDATED_AT, 0L)
        AuthoritativeProgression(
            currentStake = resolvedStake,
            consecutiveLosses = losses,
            recoveryDeficit = resolvedDeficit,
            version = version,
            updatedAtMs = updatedAtMs
        )
    }

    fun getLastConfirmedWinVersion(): Long = synchronized(progressionPrefsLock) {
        prefs.getLong(KEY_LAST_CONFIRMED_WIN_VERSION, 0L).coerceAtLeast(0L)
    }

    fun getLastConfirmedWinEpoch(): Long = synchronized(progressionPrefsLock) {
        prefs.getLong(KEY_LAST_CONFIRMED_WIN_EPOCH, 0L).coerceAtLeast(0L)
    }

    fun clearConfirmedWinWatermarks() = synchronized(progressionPrefsLock) {
        prefs.edit()
            .remove(KEY_LAST_CONFIRMED_WIN_VERSION)
            .remove(KEY_LAST_CONFIRMED_WIN_EPOCH)
            .commit()
    }

    fun getOutcomeAppliedSignatures(): Set<String> = synchronized(progressionPrefsLock) {
        prefs.getStringSet(KEY_OUTCOME_APPLIED_SIGNATURES, emptySet())?.toSet() ?: emptySet()
    }

    fun saveOutcomeAppliedSignature(signature: String) = synchronized(progressionPrefsLock) {
        if (signature.isBlank()) return@synchronized
        val current = prefs.getStringSet(KEY_OUTCOME_APPLIED_SIGNATURES, emptySet())?.toList().orEmpty()
        val updated = (current.filter { it != signature } + signature).takeLast(200).toSet()
        prefs.edit().putStringSet(KEY_OUTCOME_APPLIED_SIGNATURES, updated).commit()
    }

    fun clearOutcomeAppliedSignatures() = synchronized(progressionPrefsLock) {
        prefs.edit().remove(KEY_OUTCOME_APPLIED_SIGNATURES).commit()
    }

    fun saveAuthoritativeProgression(
        currentStake: Double,
        consecutiveLosses: Int,
        recoveryDeficit: Double = 0.0,
        markConfirmedWinClear: Boolean = false,
        confirmedWinEpoch: Long = 0L
    ): AuthoritativeProgression = synchronized(progressionPrefsLock) {
        val safeStake = com.example.data.engine.StakeCalculator.roundCurrency(currentStake.coerceAtLeast(0.01))
        val safeLosses = consecutiveLosses.coerceAtLeast(0)
        val safeDeficit = com.example.data.engine.StakeCalculator.roundCurrency(recoveryDeficit.coerceAtLeast(0.0))
        val nextVersion = prefs.getLong(KEY_PROGRESSION_VERSION, 0L) + 1L
        val nowMs = System.currentTimeMillis()
        val editor = prefs.edit()
            .putString(KEY_CURRENT_STAKE_EXACT, safeStake.toString())
            .remove(KEY_CURRENT_STAKE)
            .putInt(KEY_CONSECUTIVE_LOSSES, safeLosses)
            .putString(KEY_RECOVERY_DEFICIT_EXACT, safeDeficit.toString())
            .remove(KEY_RECOVERY_DEFICIT)
            .putLong(KEY_PROGRESSION_VERSION, nextVersion)
            .putLong(KEY_PROGRESSION_UPDATED_AT, nowMs)
        if (markConfirmedWinClear) {
            val prevWinVer = prefs.getLong(KEY_LAST_CONFIRMED_WIN_VERSION, 0L)
            val prevWinEpoch = prefs.getLong(KEY_LAST_CONFIRMED_WIN_EPOCH, 0L)
            editor.putLong(KEY_LAST_CONFIRMED_WIN_VERSION, maxOf(prevWinVer, nextVersion))
            if (confirmedWinEpoch > 0L) {
                editor.putLong(KEY_LAST_CONFIRMED_WIN_EPOCH, maxOf(prevWinEpoch, confirmedWinEpoch))
            }
        }
        editor.commit()
        AuthoritativeProgression(
            currentStake = safeStake,
            consecutiveLosses = safeLosses,
            recoveryDeficit = safeDeficit,
            version = nextVersion,
            updatedAtMs = nowMs
        )
    }

    fun saveContinuousRecoveryOwner(ownerId: String?, ruleDbId: Long?, ownerName: String?) {
        val editor = prefs.edit()
        if (ownerId.isNullOrBlank()) {
            editor.remove(KEY_RECOVERY_OWNER_ID)
                .remove(KEY_RECOVERY_RULE_DB_ID)
                .remove(KEY_RECOVERY_OWNER_NAME)
        } else {
            editor.putString(KEY_RECOVERY_OWNER_ID, ownerId)
                .putLong(KEY_RECOVERY_RULE_DB_ID, ruleDbId ?: -1L)
                .putString(KEY_RECOVERY_OWNER_NAME, ownerName ?: ownerId)
        }
        editor.apply()
    }

    fun getSavedContinuousRecoveryOwner(): Triple<String, Long?, String>? {
        val id = prefs.getString(KEY_RECOVERY_OWNER_ID, null)?.takeIf { it.isNotBlank() } ?: return null
        val dbId = prefs.getLong(KEY_RECOVERY_RULE_DB_ID, -1L).takeIf { it >= 0L }
        val name = prefs.getString(KEY_RECOVERY_OWNER_NAME, null)?.takeIf { it.isNotBlank() } ?: id
        return Triple(id, dbId, name)
    }


    fun getConsumedTriggerSignatures(): Set<String> {
        return prefs.getStringSet(KEY_CONSUMED_TRIGGERS, emptySet()) ?: emptySet()
    }

    fun saveConsumedTriggerSignature(signature: String) {
        if (signature.isBlank()) return
        val current = prefs.getStringSet(KEY_CONSUMED_TRIGGERS, emptySet()) ?: emptySet()
        val updated = (current.filter { it != signature } + signature).takeLast(200).toSet()
        prefs.edit().putStringSet(KEY_CONSUMED_TRIGGERS, updated).apply()
    }

    fun clearConsumedTriggerSignatures() {
        prefs.edit().remove(KEY_CONSUMED_TRIGGERS).apply()
    }

    fun replaceConsumedTriggerSignatures(signatures: Set<String>) {
        if (signatures.isEmpty()) {
            prefs.edit().remove(KEY_CONSUMED_TRIGGERS).apply()
        } else {
            prefs.edit().putStringSet(KEY_CONSUMED_TRIGGERS, signatures.toList().takeLast(200).toSet()).apply()
        }
    }

    fun getOverlayPosition(defaultX: Int, defaultY: Int): Pair<Int, Int> {
        val x = prefs.getInt(KEY_HAND_X, defaultX)
        val y = prefs.getInt(KEY_HAND_Y, defaultY)
        return x to y
    }

    fun saveOverlayPosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_HAND_X, x).putInt(KEY_HAND_Y, y).apply()
    }

    fun resetOverlayPosition() {
        prefs.edit()
            .remove(KEY_HAND_X)
            .remove(KEY_HAND_Y)
            .remove(KEY_BET_HAND_X)
            .remove(KEY_BET_HAND_Y)
            .remove(KEY_TARGET_BOUNDS)
            .remove(KEY_CASHOUT_HAND_X)
            .remove(KEY_CASHOUT_HAND_Y)
            .remove(KEY_CASHOUT_TARGET_BOUNDS)
            .remove(KEY_CASHOUT_HAND_DROP_BOUNDS)
            .apply()
    }

    fun getBetHandPosition(defaultX: Int, defaultY: Int): Pair<Int, Int> {
        val x = prefs.getInt(KEY_BET_HAND_X, defaultX)
        val y = prefs.getInt(KEY_BET_HAND_Y, defaultY)
        return x to y
    }

    fun saveBetHandPosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_BET_HAND_X, x).putInt(KEY_BET_HAND_Y, y).apply()
    }

    fun saveCalibratedBetBounds(left: Int, top: Int, right: Int, bottom: Int) {
        prefs.edit().putString(KEY_TARGET_BOUNDS, "$left,$top,$right,$bottom").apply()
    }

    fun getCalibratedBetBounds(): com.example.service.RectBounds? {
        val raw = prefs.getString(KEY_TARGET_BOUNDS, null) ?: return null
        val parts = raw.split(',').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return null
        val b = com.example.service.RectBounds(parts[0], parts[1], parts[2], parts[3])
        return if (b.isEmpty) null else b
    }

    fun saveCalibratedHandBounds(left: Int, top: Int, right: Int, bottom: Int) {
        prefs.edit().putString(KEY_HAND_DROP_BOUNDS, "$left,$top,$right,$bottom").apply()
    }

    fun getCalibratedHandBounds(): com.example.service.RectBounds? {
        val raw = prefs.getString(KEY_HAND_DROP_BOUNDS, null) ?: return null
        val parts = raw.split(',').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return null
        val b = com.example.service.RectBounds(parts[0], parts[1], parts[2], parts[3])
        return if (b.isEmpty) null else b
    }

    fun getCashOutHandPosition(defaultX: Int, defaultY: Int): Pair<Int, Int> {
        val x = prefs.getInt(KEY_CASHOUT_HAND_X, defaultX)
        val y = prefs.getInt(KEY_CASHOUT_HAND_Y, defaultY)
        return x to y
    }

    fun saveCashOutHandPosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_CASHOUT_HAND_X, x).putInt(KEY_CASHOUT_HAND_Y, y).apply()
    }

    fun saveCalibratedCashOutBounds(left: Int, top: Int, right: Int, bottom: Int) {
        prefs.edit().putString(KEY_CASHOUT_TARGET_BOUNDS, "$left,$top,$right,$bottom").apply()
    }

    fun getCalibratedCashOutBounds(): com.example.service.RectBounds? {
        val raw = prefs.getString(KEY_CASHOUT_TARGET_BOUNDS, null) ?: return null
        val parts = raw.split(',').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return null
        val b = com.example.service.RectBounds(parts[0], parts[1], parts[2], parts[3])
        return if (b.isEmpty) null else b
    }

    fun saveCalibratedCashOutHandBounds(left: Int, top: Int, right: Int, bottom: Int) {
        prefs.edit().putString(KEY_CASHOUT_HAND_DROP_BOUNDS, "$left,$top,$right,$bottom").apply()
    }

    fun getCalibratedCashOutHandBounds(): com.example.service.RectBounds? {
        val raw = prefs.getString(KEY_CASHOUT_HAND_DROP_BOUNDS, null) ?: return null
        val parts = raw.split(',').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return null
        val b = com.example.service.RectBounds(parts[0], parts[1], parts[2], parts[3])
        return if (b.isEmpty) null else b
    }

    fun saveNormalizedRoi(controlId: com.example.service.ControlId, roi: com.example.service.NormalizedRoi) {
        if (!roi.isValid()) return
        val encoded = "${roi.x},${roi.y},${roi.width},${roi.height},${roi.referenceAspectRatio},${roi.orientation}"
        prefs.edit().putString("$KEY_ROI_PREFIX${controlId.key}", encoded).apply()
    }

    fun getNormalizedRoi(controlId: com.example.service.ControlId): com.example.service.NormalizedRoi? {
        val raw = prefs.getString("$KEY_ROI_PREFIX${controlId.key}", null) ?: return null
        val parts = raw.split(',')
        if (parts.size < 4) return null
        val x = parts[0].toFloatOrNull() ?: return null
        val y = parts[1].toFloatOrNull() ?: return null
        val w = parts[2].toFloatOrNull() ?: return null
        val h = parts[3].toFloatOrNull() ?: return null
        val aspect = parts.getOrNull(4)?.toFloatOrNull() ?: 0f
        val orient = parts.getOrNull(5)?.toIntOrNull() ?: 0
        val roi = com.example.service.NormalizedRoi(x, y, w, h, aspect, orient)
        return roi.takeIf { it.isValid() }
    }

    fun getAllNormalizedRois(): Map<com.example.service.ControlId, com.example.service.NormalizedRoi> {
        val out = linkedMapOf<com.example.service.ControlId, com.example.service.NormalizedRoi>()
        for (cid in com.example.service.ControlId.entries) {
            getNormalizedRoi(cid)?.let { out[cid] = it }
        }
        return out
    }

    fun clearNormalizedRoi(controlId: com.example.service.ControlId) {
        prefs.edit().remove("$KEY_ROI_PREFIX${controlId.key}").apply()
    }

    fun clearAllNormalizedRois() {
        val editor = prefs.edit()
        for (cid in com.example.service.ControlId.entries) {
            editor.remove("$KEY_ROI_PREFIX${cid.key}")
        }
        editor.apply()
    }

    fun isAutoTabSwitchEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_TAB_SWITCH_ENABLED, true)

    fun setAutoTabSwitchEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_TAB_SWITCH_ENABLED, enabled).apply()
    }

    fun isHandAutoBetEnabled(): Boolean = prefs.getBoolean(KEY_HAND_AUTO_BET, false)

    fun setHandAutoBetEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HAND_AUTO_BET, enabled).apply()
        _handAutoBetFlow.value = enabled
    }

    suspend fun isKeepScreenAwakeEnabled(): Boolean = getConfig().keepScreenAwake

    suspend fun setKeepScreenAwakeEnabled(enabled: Boolean) {
        updateConfig { it.copy(keepScreenAwake = enabled) }
    }

    fun isAlarmHighSignalEnabled(): Boolean = prefs.getBoolean(KEY_ALARM_HIGH_SIGNAL, true)

    fun setAlarmHighSignalEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALARM_HIGH_SIGNAL, enabled).apply()
        _alarmHighSignalFlow.value = enabled
    }

    fun isPreSignalNotificationEnabled(): Boolean = prefs.getBoolean(KEY_PRESIGNAL_NOTIFICATION, true)

    fun setPreSignalNotificationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PRESIGNAL_NOTIFICATION, enabled).apply()
        _preSignalNotificationFlow.value = enabled
    }

    fun isAlertSoundEnabled(): Boolean = prefs.getBoolean(KEY_ALERT_SOUND, true)

    fun setAlertSoundEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALERT_SOUND, enabled).apply()
        _alertSoundFlow.value = enabled
    }

    fun isAlertVibrationEnabled(): Boolean = prefs.getBoolean(KEY_ALERT_VIBRATION, true)

    fun setAlertVibrationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALERT_VIBRATION, enabled).apply()
        _alertVibrationFlow.value = enabled
    }

    fun isGameExitAlarmEnabled(): Boolean = prefs.getBoolean(KEY_GAME_EXIT_ALARM, true)

    fun setGameExitAlarmEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GAME_EXIT_ALARM, enabled).apply()
        _gameExitAlarmFlow.value = enabled
    }

    fun isAppExited(): Boolean = prefs.getBoolean(KEY_APP_EXITED, false)

    fun setAppExited(exited: Boolean) {
        prefs.edit().putBoolean(KEY_APP_EXITED, exited).commit()
    }

    fun startOfTodayMs(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long = dayBoundsMs(nowMs, timeZone).first

    fun dayBoundsMs(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Pair<Long, Long> {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, 1)
        val end = cal.timeInMillis
        return start to end
    }

    fun getLastVerifiedGameBalance(): Double? = synchronized(balancePrefsLock) {
        val str = prefs.getString(KEY_LAST_VERIFIED_GAME_BALANCE, null) ?: return@synchronized null
        str.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    }

    fun getLastVerifiedGameBalanceTimestampMs(): Long = synchronized(balancePrefsLock) {
        prefs.getLong(KEY_LAST_VERIFIED_GAME_BALANCE_TS, 0L).coerceAtLeast(0L)
    }

    /**
     * Records an actually observed gameplay balance. Observations without a timestamp are treated as
     * "now" so they can never bypass the monotonic guard and roll the recorded balance backwards.
     * Invalid, missing and stale observations are rejected instead of being stored as zero.
     */
    fun saveLastVerifiedGameBalance(balance: Double, observedAtMs: Long = 0L): Boolean = synchronized(balancePrefsLock) {
        val prevBal = prefs.getString(KEY_LAST_VERIFIED_GAME_BALANCE, null)
            ?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0.0 }
        val prevTs = prefs.getLong(KEY_LAST_VERIFIED_GAME_BALANCE_TS, 0L).coerceAtLeast(0L)
        if (!balance.isFinite() || balance <= 0.0) {
            runCatching {
                android.util.Log.w(
                    "BetManagerRepo",
                    "Rejected invalid balance observation=$balance (keeping prev=$prevBal, prevTs=$prevTs)"
                )
            }
            return@synchronized false
        }
        val effectiveObservedAtMs = if (observedAtMs > 0L) observedAtMs else System.currentTimeMillis()
        if (prevTs > 0L && effectiveObservedAtMs < prevTs) {
            runCatching {
                android.util.Log.w(
                    "BetManagerRepo",
                    "Rejected stale balance observation=$balance at ts=$effectiveObservedAtMs < prevTs=$prevTs (keeping prev=$prevBal)"
                )
            }
            return@synchronized false
        }
        prefs.edit()
            .putString(KEY_LAST_VERIFIED_GAME_BALANCE, balance.toString())
            .putLong(KEY_LAST_VERIFIED_GAME_BALANCE_TS, effectiveObservedAtMs)
            .commit()
        if (prevBal == null || kotlin.math.abs(prevBal - balance) > 0.001) {
            runCatching {
                android.util.Log.i(
                    "BetManagerRepo",
                    "Balance observation accepted: before=$prevBal after=$balance ts=$effectiveObservedAtMs prevTs=$prevTs"
                )
            }
        }
        true
    }

    fun getLastAcceptedBalanceReference(): Double? = synchronized(balancePrefsLock) {
        val str = prefs.getString(KEY_LAST_ACCEPTED_BALANCE_REFERENCE, null) ?: return@synchronized null
        str.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    }

    fun saveLastAcceptedBalanceReference(balance: Double): Boolean = synchronized(balancePrefsLock) {
        if (!balance.isFinite() || balance <= 0.0) {
            runCatching {
                android.util.Log.w("BetManagerRepo", "Rejected invalid balance reference=$balance")
            }
            return@synchronized false
        }
        prefs.edit().putString(KEY_LAST_ACCEPTED_BALANCE_REFERENCE, balance.toString()).commit()
        true
    }

    fun getCurrentCalculatedBaseStake(): Double? = synchronized(balancePrefsLock) {
        val str = prefs.getString(KEY_CURRENT_CALCULATED_BASE_STAKE, null) ?: return@synchronized null
        str.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    }

    fun saveCurrentCalculatedBaseStake(stake: Double): Boolean = synchronized(balancePrefsLock) {
        if (!stake.isFinite() || stake <= 0.0) {
            runCatching {
                android.util.Log.w("BetManagerRepo", "Rejected invalid calculated base stake=$stake")
            }
            return@synchronized false
        }
        prefs.edit().putString(KEY_CURRENT_CALCULATED_BASE_STAKE, stake.toString()).commit()
        true
    }

    /**
     * Keeps the auto-balance "calculated base stake" copy in sync with an explicit user edit of the
     * configured base stake. Without this the engine keeps resolving an older calculated value while
     * the settings screen shows the newly configured base, so the displayed base differs from the
     * configured base until the next balance-driven recalculation.
     */
    suspend fun alignCalculatedBaseStakeWithConfig(config: StrategyConfig): Double {
        val clamped = com.example.data.engine.StakeCalculator.clampStake(
            config.baseStake,
            config.minStake,
            config.maxStake
        )
        val effective = if (config.autoBalanceBaseStakeEnabled) {
            val minPermitted = config.minPermittedBaseStake.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
            maxOf(clamped, minPermitted)
        } else {
            clamped
        }
        saveCurrentCalculatedBaseStake(effective)
        val reference = getLastVerifiedGameBalance()?.takeIf { it > 0.0 } ?: config.startingBalance
        resetBalanceRecalculationReferences(reference)
        runCatching {
            android.util.Log.i(
                "BetManagerRepo",
                "Aligned calculated base stake: configured=${config.baseStake} persisted=$effective reference=$reference autoBalance=${config.autoBalanceBaseStakeEnabled}"
            )
        }
        return effective
    }

    fun isPendingGrowthRecalc(): Boolean = prefs.getBoolean(KEY_PENDING_GROWTH_RECALC, false)

    fun setPendingGrowthRecalc(pending: Boolean) {
        prefs.edit().putBoolean(KEY_PENDING_GROWTH_RECALC, pending).apply()
    }

    fun isPendingDropRecalc(): Boolean = prefs.getBoolean(KEY_PENDING_DROP_RECALC, false)

    fun setPendingDropRecalc(pending: Boolean) {
        prefs.edit().putBoolean(KEY_PENDING_DROP_RECALC, pending).apply()
    }

    fun resetBalanceRecalculationReferences(startingBalance: Double) = synchronized(balancePrefsLock) {
        val editor = prefs.edit()
            .putBoolean(KEY_PENDING_GROWTH_RECALC, false)
            .putBoolean(KEY_PENDING_DROP_RECALC, false)
        if (startingBalance.isFinite() && startingBalance > 0.0) {
            editor.putString(KEY_LAST_ACCEPTED_BALANCE_REFERENCE, startingBalance.toString())
        } else {
            runCatching {
                android.util.Log.w("BetManagerRepo", "Ignored invalid startingBalance=$startingBalance in resetBalanceRecalculationReferences")
            }
        }
        editor.commit()
    }

    /**
     * Resets session balance tracking. The configured starting balance is only used as the
     * recalculation *reference*; it is never written into the verified-observation slot, because a
     * configured value is not a balance the screen actually showed. Until the next successful
     * observation the app keeps reporting "no balance recorded" rather than an invented one.
     */
    fun resetTrackedSessionBalanceToStarting(startingBalance: Double) = synchronized(balancePrefsLock) {
        val previousVerified = prefs.getString(KEY_LAST_VERIFIED_GAME_BALANCE, null)
        val editor = prefs.edit()
            .putBoolean(KEY_PENDING_GROWTH_RECALC, false)
            .putBoolean(KEY_PENDING_DROP_RECALC, false)
            .putBoolean(KEY_BALANCE_VERIFIED_CURRENT_SESSION, false)
            .remove(KEY_LAST_VERIFIED_GAME_BALANCE)
            .putLong(KEY_LAST_VERIFIED_GAME_BALANCE_TS, 0L)
        if (startingBalance.isFinite() && startingBalance > 0.0) {
            editor.putString(KEY_LAST_ACCEPTED_BALANCE_REFERENCE, startingBalance.toString())
        } else {
            runCatching {
                android.util.Log.w("BetManagerRepo", "Ignored invalid startingBalance=$startingBalance in resetTrackedSessionBalanceToStarting")
            }
        }
        editor.commit()
        runCatching {
            android.util.Log.i(
                "BetManagerRepo",
                "Session balance tracking reset: cleared observed balance=$previousVerified, reference=$startingBalance"
            )
        }
    }

    fun isBalanceVerifiedForCurrentSession(): Boolean =
        prefs.getBoolean(KEY_BALANCE_VERIFIED_CURRENT_SESSION, false)

    fun setBalanceVerifiedForCurrentSession(verified: Boolean) {
        prefs.edit().putBoolean(KEY_BALANCE_VERIFIED_CURRENT_SESSION, verified).apply()
    }

    fun isStoppedInvalidBalanceOrStake(): Boolean =
        prefs.getBoolean(KEY_STOPPED_INVALID_BALANCE_OR_STAKE, false)

    fun getStoppedInvalidBalanceReason(): String? =
        prefs.getString(KEY_STOPPED_INVALID_BALANCE_REASON, null)

    fun setStoppedInvalidBalanceOrStake(stopped: Boolean, reason: String? = null) {
        val editor = prefs.edit().putBoolean(KEY_STOPPED_INVALID_BALANCE_OR_STAKE, stopped)
        if (stopped && reason != null) {
            editor.putString(KEY_STOPPED_INVALID_BALANCE_REASON, reason)
        } else if (!stopped) {
            editor.remove(KEY_STOPPED_INVALID_BALANCE_REASON)
        }
        editor.apply()
    }

    companion object {
        private const val KEY_CURRENT_STAKE = "current_stake"
        private const val KEY_CURRENT_STAKE_EXACT = "current_stake_exact"
        private const val KEY_CONSECUTIVE_LOSSES = "consecutive_losses"
        private const val KEY_RECOVERY_DEFICIT = "recovery_deficit"
        private const val KEY_RECOVERY_DEFICIT_EXACT = "recovery_deficit_exact"
        private const val KEY_PROGRESSION_VERSION = "progression_version"
        private const val KEY_PROGRESSION_UPDATED_AT = "progression_updated_at"
        private const val KEY_LAST_CONFIRMED_WIN_VERSION = "last_confirmed_win_version"
        private const val KEY_LAST_CONFIRMED_WIN_EPOCH = "last_confirmed_win_epoch"
        private const val KEY_OUTCOME_APPLIED_SIGNATURES = "outcome_applied_signatures"
        private const val KEY_RECOVERY_OWNER_ID = "continuous_recovery_owner_id"
        private const val KEY_RECOVERY_RULE_DB_ID = "continuous_recovery_rule_db_id"
        private const val KEY_RECOVERY_OWNER_NAME = "continuous_recovery_owner_name"
        private const val KEY_CONSUMED_TRIGGERS = "consumed_trigger_signatures"
        private const val KEY_HAND_X = "overlay_hand_x"
        private const val KEY_HAND_Y = "overlay_hand_y"
        private const val KEY_BET_HAND_X = "bet_hand_x"
        private const val KEY_BET_HAND_Y = "bet_hand_y"
        private const val KEY_TARGET_BOUNDS = "calibrated_bet_bounds"
        private const val KEY_HAND_DROP_BOUNDS = "calibrated_hand_drop_bounds"
        private const val KEY_CASHOUT_HAND_X = "cashout_hand_x"
        private const val KEY_CASHOUT_HAND_Y = "cashout_hand_y"
        private const val KEY_CASHOUT_TARGET_BOUNDS = "calibrated_cashout_bounds"
        private const val KEY_CASHOUT_HAND_DROP_BOUNDS = "calibrated_cashout_hand_drop_bounds"
        private const val KEY_HAND_AUTO_BET = "hand_auto_bet_enabled"
        private const val KEY_ALARM_HIGH_SIGNAL = "alarm_high_signal_enabled"
        private const val KEY_PRESIGNAL_NOTIFICATION = "presignal_notification_enabled"
        private const val KEY_ALERT_SOUND = "alert_sound_enabled"
        private const val KEY_ALERT_VIBRATION = "alert_vibration_enabled"
        private const val KEY_GAME_EXIT_ALARM = "game_exit_alarm_enabled"
        private const val KEY_GAME_SESSION_SNAPSHOT = "game_session_snapshot_json"
        private const val KEY_LAST_VERIFIED_GAME_BALANCE = "last_verified_game_balance"
        private const val KEY_LAST_VERIFIED_GAME_BALANCE_TS = "last_verified_game_balance_ts"
        private const val KEY_ROUND_SIG_TO_ID = "round_signature_to_id_map"
        private const val KEY_LAST_ACCEPTED_BALANCE_REFERENCE = "last_accepted_balance_reference"
        private const val KEY_CURRENT_CALCULATED_BASE_STAKE = "current_calculated_base_stake"
        private const val KEY_PENDING_GROWTH_RECALC = "pending_growth_recalc"
        private const val KEY_PENDING_DROP_RECALC = "pending_drop_recalc"
        private const val KEY_BALANCE_VERIFIED_CURRENT_SESSION = "balance_verified_current_session"
        private const val KEY_STOPPED_INVALID_BALANCE_OR_STAKE = "stopped_invalid_balance_or_stake"
        private const val KEY_STOPPED_INVALID_BALANCE_REASON = "stopped_invalid_balance_reason"
        private const val KEY_ROI_PREFIX = "calibrated_norm_roi_"
        private const val KEY_AUTO_TAB_SWITCH_ENABLED = "auto_tab_switch_enabled"
        private const val KEY_APP_EXITED = "app_intentionally_exited"
        private const val PREFS_NAME = "betmanager_state"

        fun isAppExited(context: Context): Boolean = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_APP_EXITED, false)

        fun setAppExited(context: Context, exited: Boolean) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_APP_EXITED, exited)
                .commit()
        }
    }
}
