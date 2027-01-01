package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.LiveCrashSample
import com.example.data.engine.PatternDetectionEngine
import com.example.data.engine.StrategyEvaluator
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.ColorMatchDirection
import com.example.data.model.CrashColorCategory
import com.example.data.model.CrashRecord
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.LogCategory
import com.example.data.model.PatternOccurrenceRecord
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyGroup
import com.example.data.model.StrategyMode
import com.example.data.model.StrategyRangeValidator
import com.example.ui.BetManagerViewModel
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import android.os.Looper
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * Comprehensive Robolectric verification for:
 * 1. Daily recordkeeping across midnight/timezone boundaries
 * 2. Confirmed vs. unverified outcomes
 * 3. Empty & invalid strategy validation
 * 4. Seeding the two default non-wagering pattern definitions without duplication
 * 5. User-created strategy priority (no overwrite/deletion)
 * 6. Strategy persistence across DB close/reopen
 * 7. Chronological pattern ordering (including timestamp ties & multi-record batches)
 * 8. Duplicate event handling (rounds, pattern occurrences, crash records)
 * 9. Database-to-UI (BetManagerViewModel StateFlow) synchronization
 * 10. Recovery from interrupted lifecycle operations
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordkeepingAndPatternDefaultsFreshTest {

    private lateinit var context: Context
    private lateinit var db: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private val patternEngine = PatternDetectionEngine()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, db.betManagerDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun makeCrash(
        idx: Int,
        color: CrashColorCategory,
        multiplier: Double = when (color) {
            CrashColorCategory.Blue -> 1.40
            CrashColorCategory.Purple -> 3.50
            CrashColorCategory.Pink -> 14.00
            else -> 1.00
        },
        timestampMs: Long = 1_700_000_000_000L + (idx * 10_000L),
        dedupKey: String = "aviator_k_$idx",
        gameId: String = "aviator",
        observationOrder: Int = idx
    ): CrashRecord = CrashRecord(
        gameId = gameId,
        gameName = "Aviator",
        multiplier = multiplier,
        detectedColorHex = color.defaultHex,
        colorCategory = color,
        isPixelColorVerified = true,
        crashTimestamp = timestampMs,
        hourStartTimestamp = timestampMs - (timestampMs % 3_600_000L),
        observationOrder = observationOrder,
        dedupKey = dedupKey
    )

    private fun makeUserColorStrategy(
        id: Long = 0L,
        name: String = "My Pink Alert",
        csv: String = "Pink,Blue"
    ): CustomPatternStrategy = CustomPatternStrategy(
        id = id,
        name = name,
        isEnabled = true,
        strategyGroup = StrategyGroup.COLOR_SEQUENCE,
        strategyMode = StrategyMode.STRATEGY_C_COLOR_PATTERNS,
        colorMatchDirection = ColorMatchDirection.HORIZONTAL,
        colorSequenceCsv = csv,
        targetGameId = "ALL"
    )

    private fun tsInZone(tz: TimeZone, year: Int, monthZeroBased: Int, day: Int, hour: Int, min: Int): Long {
        return Calendar.getInstance(tz).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, min)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    // -------------------------------------------------------------------------
    // 1. Daily records across date/midnight & timezone boundaries
    // -------------------------------------------------------------------------
    @Test
    fun dailyRecords_respectMidnightAndTimezoneBoundaries_andExcludeFutureDay() = runBlocking {
        val utc = TimeZone.getTimeZone("UTC")
        val tokyo = TimeZone.getTimeZone("Asia/Tokyo") // UTC+9

        // 2026-05-10 23:30 UTC is already 2026-05-11 08:30 in Tokyo
        val lateUtc = tsInZone(utc, 2026, Calendar.MAY, 10, 23, 30)
        // 2026-05-11 01:00 UTC is 2026-05-11 10:00 in Tokyo
        val earlyNextUtc = tsInZone(utc, 2026, Calendar.MAY, 11, 1, 0)
        // 2026-05-12 00:05 UTC is future relative to May 11 UTC
        val futureUtc = tsInZone(utc, 2026, Calendar.MAY, 12, 0, 5)

        repository.recordRound(RoundRecord(roundId = "TZ-1", timestampMs = lateUtc, crashMultiplier = 2.5, stakePlaced = 10.0, won = true, profitDelta = 15.0))
        repository.recordRound(RoundRecord(roundId = "TZ-2", timestampMs = earlyNextUtc, crashMultiplier = 1.2, stakePlaced = 20.0, won = false, profitDelta = -20.0))
        repository.recordRound(RoundRecord(roundId = "TZ-3", timestampMs = futureUtc, crashMultiplier = 5.0, stakePlaced = 10.0, won = true, profitDelta = 40.0))

        // In UTC on May 10: only TZ-1 (+15.0)
        assertEquals(15.0, repository.getTodayProfit(lateUtc, utc), 0.001)
        // In UTC on May 11: only TZ-2 (-20.0); future TZ-3 must NOT leak into May 11
        assertEquals(-20.0, repository.getTodayProfit(earlyNextUtc, utc), 0.001)
        // In Tokyo on May 11: both TZ-1 (+15) and TZ-2 (-20) => -5.0
        assertEquals(-5.0, repository.getTodayProfit(earlyNextUtc, tokyo), 0.001)

        // Reactive todayProfitFlow switches when refreshDayBounds() crosses midnight
        val collectorJob = launch(Dispatchers.Unconfined) {
            repository.refreshDayBounds(lateUtc, utc)
        }
        collectorJob.join()
        val flowMay10 = withTimeout(5000) { repository.todayProfitFlow(lateUtc, utc).first() }
        val flowMay11 = withTimeout(5000) { repository.todayProfitFlow(earlyNextUtc, utc).first() }
        assertEquals(15.0, flowMay10, 0.001)
        assertEquals(-20.0, flowMay11, 0.001)

        // Verify refreshDayBounds updates the shared dayBoundsFlow
        repository.refreshDayBounds(lateUtc, utc)
        val boundsMay10 = repository.dayBoundsFlow.value
        repository.refreshDayBounds(earlyNextUtc, utc)
        val boundsMay11 = repository.dayBoundsFlow.value
        assertTrue("Day bounds must advance across midnight", boundsMay11.first > boundsMay10.first)
        assertEquals(boundsMay10.second, boundsMay11.first)
    }

    // -------------------------------------------------------------------------
    // 2. Confirmed vs. unverified outcomes
    // -------------------------------------------------------------------------
    @Test
    fun outcomeSummaryAndLastFive_distinguishConfirmedFromUnverified_andProtectConfirmedRows() = runBlocking {
        val now = System.currentTimeMillis()
        val (dayStart, _) = repository.dayBoundsMs(now)
        val base = dayStart + 60_000L

        // 1 observation-only round (stake null)
        repository.recordRound(RoundRecord(roundId = "OBS-1", timestampMs = base + 1, crashMultiplier = 3.0))
        // 5 confirmed rounds
        for (i in 1..5) {
            val won = i % 2 == 1
            repository.recordRound(
                RoundRecord(
                    roundId = "CONF-$i",
                    timestampMs = base + (i * 1000L),
                    crashMultiplier = if (won) 2.5 else 1.2,
                    stakePlaced = 10.0,
                    won = won,
                    profitDelta = if (won) 15.0 else -10.0
                )
            )
        }
        // 2 newer unverified/pending placed bets (won == null)
        repository.recordRound(RoundRecord(roundId = "PEND-1", timestampMs = base + 10_000L, crashMultiplier = 0.0, stakePlaced = 10.0, won = null, profitDelta = 0.0))
        repository.recordRound(RoundRecord(roundId = "PEND-2", timestampMs = base + 11_000L, crashMultiplier = 0.0, stakePlaced = 10.0, won = null, profitDelta = 0.0))

        // Summary must accurately separate confirmed wins/losses, pending/unverified, and observation-only
        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(3, summary.confirmedWins)
        assertEquals(2, summary.confirmedLosses)
        assertEquals(25.0, summary.confirmedProfit, 0.001)
        assertEquals(2, summary.pendingOrUnverifiedCount)
        assertEquals(1, summary.observationOnlyCount)

        // Last 5 confirmed results must exclude unverified rows
        val lastFive = withTimeout(5000) { repository.lastFiveBetResultsFlow.first() }
        assertEquals(5, lastFive.size)
        assertTrue("Last 5 results must only contain confirmed outcomes", lastFive.all { it.won != null })

        // Attempting to overwrite a confirmed record with an unverified one must be ignored
        repository.recordRound(
            RoundRecord(
                roundId = "CONF-1",
                timestampMs = base + 20_000L,
                crashMultiplier = 1.0,
                stakePlaced = 10.0,
                won = null,
                profitDelta = 0.0
            )
        )
        val afterOverwriteAttempt = db.betManagerDao().findRoundByRoundId("CONF-1")
        assertNotNull(afterOverwriteAttempt)
        assertEquals(true, afterOverwriteAttempt!!.won)
        assertEquals(15.0, afterOverwriteAttempt.profitDelta, 0.001)

        // Promoting an unverified record to a confirmed outcome must succeed in-place (no duplicate row)
        repository.recordRound(
            RoundRecord(
                roundId = "PEND-1",
                timestampMs = base + 10_000L,
                crashMultiplier = 1.1,
                stakePlaced = 10.0,
                won = false,
                profitDelta = -10.0
            )
        )
        val promotedSummary = repository.getDailyOutcomeSummary(now)
        assertEquals(3, promotedSummary.confirmedWins)
        assertEquals(3, promotedSummary.confirmedLosses)
        assertEquals(1, promotedSummary.pendingOrUnverifiedCount)
        assertEquals(15.0, promotedSummary.confirmedProfit, 0.001)
    }

    // -------------------------------------------------------------------------
    // 3. Empty & invalid strategy configuration validation
    // -------------------------------------------------------------------------
    @Test
    fun emptyAndInvalidColorStrategies_areRejectedByValidator() {
        val emptyColor = CustomPatternStrategy(
            name = "Empty",
            strategyGroup = StrategyGroup.COLOR_SEQUENCE,
            strategyMode = StrategyMode.STRATEGY_C_COLOR_PATTERNS,
            colorSequenceCsv = ""
        )
        assertFalse(StrategyRangeValidator.validate(emptyColor, emptyList()).isValid)

        val badToken = emptyColor.copy(name = "Bad Token", colorSequenceCsv = "Purple,INVALID,Blue")
        val badTokenResult = StrategyRangeValidator.validate(badToken, emptyList())
        assertFalse(badTokenResult.isValid)
        assertTrue(badTokenResult.blockingErrors.any { it.contains("INVALID") })

        val emptySlot = emptyColor.copy(name = "Empty Slot", colorSequenceCsv = "Purple,,Blue")
        assertFalse(StrategyRangeValidator.validate(emptySlot, emptyList()).isValid)

        val tooLong = emptyColor.copy(
            name = "Too Long",
            colorSequenceCsv = List(CustomPatternStrategy.MAX_COLOR_SEQUENCE_LENGTH + 1) { "Blue" }.joinToString(",")
        )
        assertFalse(StrategyRangeValidator.validate(tooLong, emptyList()).isValid)

        val badHex = emptyColor.copy(
            name = "Bad Hex",
            colorSequenceCsv = "Purple,Blue",
            customColorHexFilterCsv = "#7C3AED,NOTHEX"
        )
        assertFalse(StrategyRangeValidator.validate(badHex, emptyList()).isValid)

        val mismatchHex = emptyColor.copy(
            name = "Mismatch",
            colorSequenceCsv = "Purple,Blue",
            customColorHexFilterCsv = "#7C3AED"
        )
        assertFalse(StrategyRangeValidator.validate(mismatchHex, emptyList()).isValid)

        // Blank name rejected
        val blankName = makeUserColorStrategy(name = "   ", csv = "Purple")
        assertFalse(StrategyRangeValidator.validate(blankName, emptyList()).isValid)

        // Valid color sequence passes
        val valid = makeUserColorStrategy(name = "Valid", csv = "Purple,Blue,Blue,Blue")
        assertTrue(StrategyRangeValidator.validate(valid, emptyList()).isValid)
    }

    // -------------------------------------------------------------------------
    // 4. Default pattern definitions seeded once without duplication
    // -------------------------------------------------------------------------
    @Test
    fun seedDefaults_loadsTwoDefaultPatternDefinitions_withoutDuplicationOnRestart() = runBlocking {
        val dao = db.betManagerDao()
        BetManagerDatabase.seedDefaultsIfNeeded(dao)
        val firstPass = dao.getCustomStrategies()
        assertEquals(2, firstPass.size)

        val s1 = firstPass.first { it.name == CustomPatternStrategy.DEFAULT_STRATEGY_1_NAME }
        val s2 = firstPass.first { it.name == CustomPatternStrategy.DEFAULT_STRATEGY_2_NAME }
        assertEquals(listOf(CrashColorCategory.Purple), s1.getColorSequence())
        assertEquals(
            listOf(
                CrashColorCategory.Purple,
                CrashColorCategory.Blue,
                CrashColorCategory.Blue,
                CrashColorCategory.Blue
            ),
            s2.getColorSequence()
        )
        assertTrue(s1.isDefaultPatternDefinition())
        assertTrue(s2.isDefaultPatternDefinition())
        assertFalse(s1.useAlarmStyle)
        assertFalse(s2.useAlarmStyle)

        // Re-run initialization multiple times (simulating restarts) — zero duplicates
        BetManagerDatabase.seedDefaultsIfNeeded(dao)
        BetManagerDatabase.seedDefaultsIfNeeded(dao)
        val afterRestarts = dao.getCustomStrategies()
        assertEquals(2, afterRestarts.size)
    }

    // -------------------------------------------------------------------------
    // 5. Defaults trigger real bets when no user strategies exist, auto-pause when
    //    user adds strategies, and auto-restore when user deletes all custom strategies
    // -------------------------------------------------------------------------
    @Test
    fun userCreatedStrategies_takePriority_pauseDefaults_andDeletingAllRestoresDefaultBetting() = runBlocking {
        val dao = db.betManagerDao()
        val userStrat = makeUserColorStrategy(name = "User Strategy", csv = "Pink")
        val userId = repository.saveCustomStrategy(userStrat)
        assertTrue(userId > 0)

        // Seeding defaults when a valid user strategy exists must leave only the user strategy intact
        BetManagerDatabase.seedDefaultsIfNeeded(dao)
        val afterSeed = dao.getCustomStrategies()
        assertEquals(1, afterSeed.size)
        assertEquals("User Strategy", afterSeed.first().name)
        assertEquals(listOf(CrashColorCategory.Pink), afterSeed.first().getColorSequence())

        // If defaults already existed and user adds a valid strategy later, priority resolves to user only
        val defaultsWithIds = CustomPatternStrategy.defaultPatternRecognitionStrategies().mapIndexed { i, d ->
            d.copy(id = (i + 1).toLong())
        }
        val combined = defaultsWithIds + userStrat.copy(id = 99L)
        val resolved = CustomPatternStrategy.resolveActivePatternStrategies(combined)
        assertEquals(listOf(99L), resolved.map { it.id })

        // PatternDetectionEngine must pause default definitions when a valid user strategy exists
        val purpleCrash = makeCrash(1, CrashColorCategory.Purple)
        val batch = patternEngine.evaluateStrategiesOnCrashRecords(combined, listOf(purpleCrash))
        assertTrue("Defaults must pause when user strategy exists", batch.events.isEmpty())

        val purpleSamples = listOf(
            LiveCrashSample(
                orderIndex = 1L,
                multiplier = 3.5,
                timestampMs = 1_700_000_000_000L,
                gameId = "aviator",
                detectedColorHex = CrashColorCategory.Purple.defaultHex,
                colorCategory = CrashColorCategory.Purple,
                isPixelColorVerified = true
            )
        )

        // With user strategy present (looking for Pink), Purple must NOT trigger a bet (defaults paused)
        val evalPaused = StrategyEvaluator.evaluateUnified(
            config = StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES),
            rules = emptyList(),
            customStrategies = combined,
            liveSamplesNewestFirst = purpleSamples,
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator"
        )
        assertFalse("Defaults must be paused while a valid user strategy exists", evalPaused.decision.shouldBet)

        // With NO user strategies/rules, default Strategy 1 (Purple) MUST trigger a real bet
        val evalDefault1 = StrategyEvaluator.evaluateUnified(
            config = StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES),
            rules = emptyList(),
            customStrategies = defaultsWithIds,
            liveSamplesNewestFirst = purpleSamples,
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator"
        )
        assertTrue("Default Strategy 1 (Purple) must trigger real bet when no user strategies exist", evalDefault1.decision.shouldBet)
        assertEquals(CustomPatternStrategy.DEFAULT_STRATEGY_1_NAME, evalDefault1.decision.triggeredRuleName)

        // With NO user strategies/rules, default Strategy 2 (Purple -> Blue -> Blue -> Blue) MUST trigger a real bet
        // (newest first: Blue, Blue, Blue, Purple)
        val pbbbSamplesNewestFirst = listOf(
            LiveCrashSample(orderIndex = 4L, multiplier = 1.30, timestampMs = 1_700_000_040_000L, gameId = "aviator", colorCategory = CrashColorCategory.Blue, detectedColorHex = CrashColorCategory.Blue.defaultHex, isPixelColorVerified = true, dedupKey = "s4"),
            LiveCrashSample(orderIndex = 3L, multiplier = 1.40, timestampMs = 1_700_000_030_000L, gameId = "aviator", colorCategory = CrashColorCategory.Blue, detectedColorHex = CrashColorCategory.Blue.defaultHex, isPixelColorVerified = true, dedupKey = "s3"),
            LiveCrashSample(orderIndex = 2L, multiplier = 1.20, timestampMs = 1_700_000_020_000L, gameId = "aviator", colorCategory = CrashColorCategory.Blue, detectedColorHex = CrashColorCategory.Blue.defaultHex, isPixelColorVerified = true, dedupKey = "s2"),
            LiveCrashSample(orderIndex = 1L, multiplier = 3.50, timestampMs = 1_700_000_010_000L, gameId = "aviator", colorCategory = CrashColorCategory.Purple, detectedColorHex = CrashColorCategory.Purple.defaultHex, isPixelColorVerified = true, dedupKey = "s1")
        )
        val evalDefault2 = StrategyEvaluator.evaluateUnified(
            config = StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES),
            rules = emptyList(),
            customStrategies = listOf(defaultsWithIds[1]),
            liveSamplesNewestFirst = pbbbSamplesNewestFirst,
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator"
        )
        assertTrue("Default Strategy 2 (P->B->B->B) must trigger real bet when no user strategies exist", evalDefault2.decision.shouldBet)
        assertEquals(CustomPatternStrategy.DEFAULT_STRATEGY_2_NAME, evalDefault2.decision.triggeredRuleName)

        // Deleting the last user-created strategy must automatically re-seed both defaults
        repository.deleteCustomStrategy(userId)
        val afterDeleteAll = dao.getCustomStrategies()
        assertEquals(2, afterDeleteAll.size)
        assertTrue(afterDeleteAll.all { it.isDefaultPatternDefinition() })

        // And the restored defaults immediately trigger real bets again
        val evalAfterRestore = StrategyEvaluator.evaluateUnified(
            config = StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES),
            rules = emptyList(),
            customStrategies = afterDeleteAll,
            liveSamplesNewestFirst = purpleSamples,
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator"
        )
        assertTrue("Restored defaults must trigger bets after deleting all user strategies", evalAfterRestore.decision.shouldBet)
    }

    // -------------------------------------------------------------------------
    // 5b. ScanScheduler heartbeat survives transient exceptions without sleeping
    // -------------------------------------------------------------------------
    @Test
    fun scanSchedulerHeartbeat_survivesTransientScanErrors_andKeepsScanning() = runBlocking {
        var scanCalls = 0
        var errorCalls = 0
        var successfulCallbacks = 0

        val flakyPlatform = object : DriverPlatform {
            override val ownPackageName: String = "com.example"
            override fun scanScreen(): ScreenMap {
                scanCalls++
                if (scanCalls == 1) {
                    throw IllegalStateException("Transient overlay/accessibility detach")
                }
                return ScreenMap(
                    timestampMs = System.currentTimeMillis(),
                    packageName = "com.betpawa.app",
                    gameName = "Aviator",
                    siteUrl = "https://www.betpawa.com",
                    phase = GamePhase.BETTING_OPEN
                )
            }
            override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
            override fun findFocusedInput(): UiTarget? = null
            override fun refreshNode(nodeId: String, expectedBounds: RectBounds?, preferredViewId: String?): UiTarget? = null
            override fun hasImeWindow(): Boolean = false
            override fun performNodeClick(nodeId: String): Boolean = false
            override fun performSetText(nodeId: String, text: String): Boolean = false
            override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = false
            override fun performGlobalBack(): Boolean = false
            override fun currentTimeMs(): Long = System.currentTimeMillis()
        }

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val scheduler = ScanScheduler(
            platform = flakyPlatform,
            scanDispatcher = Dispatchers.Default,
            heartbeatIntervalMs = 500L
        )
        try {
            scheduler.startHeartbeat(
                scope = testScope,
                intervalMs = 500L,
                onHeartbeatError = { errorCalls++ },
                onHeartbeatScan = { successfulCallbacks++ }
            )
            val deadline = System.currentTimeMillis() + 5000L
            while (System.currentTimeMillis() < deadline && successfulCallbacks < 1) {
                Thread.sleep(30L)
            }
            assertEquals("First transient error must be reported", 1, errorCalls)
            assertTrue("Heartbeat must stay alive and complete subsequent scans", successfulCallbacks >= 1)
            assertTrue("Heartbeat job must remain active after transient error", scheduler.isHeartbeatActive)
        } finally {
            scheduler.stopHeartbeat()
            testScope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 6. Strategy configuration persistence after DB close & reopen
    // -------------------------------------------------------------------------
    @Test
    fun strategies_persistAcrossDatabaseCloseAndReopen() = runBlocking {
        val dbFile = File(context.filesDir, "test_persist_${System.nanoTime()}.db")
        try {
            val db1 = Room.databaseBuilder(context, BetManagerDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            BetManagerDatabase.seedDefaultsIfNeeded(db1.betManagerDao())
            val seeded = db1.betManagerDao().getCustomStrategies()
            assertEquals(2, seeded.size)

            // User adds a strategy
            val userId = db1.betManagerDao().upsertCustomStrategy(
                makeUserColorStrategy(name = "Persisted User Strat", csv = "Pink,Purple")
            )
            db1.close()

            // Reopen database (simulating app restart) and re-run seeding
            val db2 = Room.databaseBuilder(context, BetManagerDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            try {
                BetManagerDatabase.seedDefaultsIfNeeded(db2.betManagerDao())
                val reloaded = db2.betManagerDao().getCustomStrategies()
                assertEquals(3, reloaded.size)
                val reloadedUser = reloaded.first { it.id == userId }
                assertEquals("Persisted User Strat", reloadedUser.name)
                assertEquals(listOf(CrashColorCategory.Pink, CrashColorCategory.Purple), reloadedUser.getColorSequence())
                assertEquals(2, reloaded.count { it.isDefaultPatternDefinition() })
            } finally {
                db2.close()
            }
        } finally {
            dbFile.delete()
            File("${dbFile.absolutePath}-wal").delete()
            File("${dbFile.absolutePath}-shm").delete()
        }
    }

    // -------------------------------------------------------------------------
    // 7. Correct chronological pattern ordering (ties + intermediate batch match)
    // -------------------------------------------------------------------------
    @Test
    fun patternDetection_enforcesChronologicalOrder_handlesTimestampTies_andCatchesIntermediateBatchMatches() {
        val s2 = CustomPatternStrategy.defaultPatternRecognitionStrategies()[1].copy(id = 2L)

        // Exact chronological order with identical timestamps (ordered by observationOrder)
        val sameTs = 1_700_000_000_000L
        val shuffledChrono = listOf(
            makeCrash(4, CrashColorCategory.Blue, timestampMs = sameTs, dedupKey = "t4", observationOrder = 4),
            makeCrash(2, CrashColorCategory.Blue, timestampMs = sameTs, dedupKey = "t2", observationOrder = 2),
            makeCrash(1, CrashColorCategory.Purple, timestampMs = sameTs, dedupKey = "t1", observationOrder = 1),
            makeCrash(3, CrashColorCategory.Blue, timestampMs = sameTs, dedupKey = "t3", observationOrder = 3)
        )
        val matchBatch = patternEngine.evaluateStrategiesOnCrashRecords(listOf(s2), shuffledChrono)
        assertEquals("Chronological P->B->B->B must match", 1, matchBatch.newOccurrences.size)

        // Reversed order (B->B->B->P) must NOT match Strategy 2
        val reversed = listOf(
            makeCrash(1, CrashColorCategory.Blue, dedupKey = "r1"),
            makeCrash(2, CrashColorCategory.Blue, dedupKey = "r2"),
            makeCrash(3, CrashColorCategory.Blue, dedupKey = "r3"),
            makeCrash(4, CrashColorCategory.Purple, dedupKey = "r4")
        )
        val reversedBatch = patternEngine.evaluateStrategiesOnCrashRecords(listOf(s2), reversed)
        assertTrue("Reversed B->B->B->P must not match P->B->B->B", reversedBatch.newOccurrences.isEmpty())

        // Multi-record batch with an intermediate match followed by Pink [P, B, B, B, Pink]
        val batchWithTrailing = listOf(
            makeCrash(1, CrashColorCategory.Purple, dedupKey = "b1"),
            makeCrash(2, CrashColorCategory.Blue, dedupKey = "b2"),
            makeCrash(3, CrashColorCategory.Blue, dedupKey = "b3"),
            makeCrash(4, CrashColorCategory.Blue, dedupKey = "b4"),
            makeCrash(5, CrashColorCategory.Pink, dedupKey = "b5")
        )
        val intermediateBatch = patternEngine.evaluateStrategiesOnCrashRecords(listOf(s2), batchWithTrailing)
        assertEquals(
            "Intermediate P->B->B->B match in multi-record batch must not be skipped",
            1,
            intermediateBatch.newOccurrences.size
        )
        assertFalse(
            "After trailing Pink, Strategy 2 must not remain falsely currentlyReached",
            intermediateBatch.updatedStrategies.first().currentlyReached
        )
    }

    // -------------------------------------------------------------------------
    // 8. Duplicate event handling
    // -------------------------------------------------------------------------
    @Test
    fun duplicateEvents_areDeduplicatedAcrossRoundsOccurrencesAndCrashes() = runBlocking {
        val now = System.currentTimeMillis()
        // Duplicate roundId
        val r = RoundRecord(roundId = "DUP-R-1", timestampMs = now, crashMultiplier = 2.0, stakePlaced = 10.0, won = true, profitDelta = 10.0)
        repository.recordRound(r)
        repository.recordRound(r)
        repository.recordRound(r.copy(profitDelta = 999.0)) // must not overwrite confirmed
        assertEquals(1, db.betManagerDao().getRecentRoundsOnce().count { it.roundId == "DUP-R-1" })
        assertEquals(10.0, repository.getTodayProfit(now), 0.001)

        // Duplicate pattern occurrence keys
        val occ = PatternOccurrenceRecord(
            occurrenceKey = "occ_unique_1",
            strategyId = 2L,
            strategyName = "Strategy 2",
            gameId = "aviator",
            gameName = "Aviator",
            patternType = "COLOR_SEQUENCE",
            triggerTimestampMs = now,
            hourStartTimestamp = now - (now % 3_600_000L),
            detailsSummary = "Purple -> Blue -> Blue -> Blue",
            firstMatchedTimestampMs = now
        )
        repository.recordPatternOccurrences(listOf(occ, occ))
        repository.recordPatternOccurrence(occ)
        assertEquals(1, db.betManagerDao().getPatternOccurrences().count { it.occurrenceKey == "occ_unique_1" })

        // Duplicate crash records by dedupKey must NOT falsely complete Purple -> Blue -> Blue -> Blue
        val s2 = CustomPatternStrategy.defaultPatternRecognitionStrategies()[1].copy(id = 2L)
        val duplicateBlueCrashes = listOf(
            makeCrash(1, CrashColorCategory.Purple, dedupKey = "dup_p1"),
            makeCrash(2, CrashColorCategory.Blue, dedupKey = "dup_b1"),
            makeCrash(2, CrashColorCategory.Blue, dedupKey = "dup_b1"),
            makeCrash(2, CrashColorCategory.Blue, dedupKey = "dup_b1")
        )
        val evalDup = patternEngine.evaluateStrategiesOnCrashRecords(listOf(s2), duplicateBlueCrashes)
        assertTrue(
            "Duplicate Blue crash events must NOT falsely satisfy Purple->Blue->Blue->Blue",
            evalDup.newOccurrences.isEmpty()
        )
    }

    // -------------------------------------------------------------------------
    // 9. Database-to-UI (BetManagerViewModel StateFlow) synchronization
    // -------------------------------------------------------------------------
    private fun <T> awaitVmState(
        timeoutMs: Long = 5000L,
        description: String,
        predicate: () -> Boolean,
        read: () -> T
    ): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return read()
            Thread.sleep(20L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for $description (last=${read()})", predicate())
        return read()
    }

    @Test
    fun viewModelStateFlows_synchronizeWithDatabaseUpdatesAndRejectInvalidStrategies() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val singletonDb = BetManagerDatabase.getInstance(app)
        val singletonDao = singletonDb.betManagerDao()
        singletonDao.clearRounds()
        singletonDao.clearLogs()

        val vm = BetManagerViewModel(app)
        val collectJob1 = launch(Dispatchers.Unconfined) { vm.todayProfit.collect {} }
        val collectJob2 = launch(Dispatchers.Unconfined) { vm.dailyOutcomeSummary.collect {} }
        val collectJob3 = launch(Dispatchers.Unconfined) { vm.lastFiveResults.collect {} }
        val collectJob4 = launch(Dispatchers.Unconfined) { vm.logs.collect {} }

        try {
            shadowOf(Looper.getMainLooper()).idle()
            val now = System.currentTimeMillis()
            vm.repository.recordRound(
                RoundRecord(
                    roundId = "VM-SYNC-1",
                    timestampMs = now,
                    crashMultiplier = 3.0,
                    stakePlaced = 25.0,
                    won = true,
                    profitDelta = 50.0
                )
            )
            vm.repository.recordRound(
                RoundRecord(
                    roundId = "VM-SYNC-PEND",
                    timestampMs = now + 500L,
                    crashMultiplier = 0.0,
                    stakePlaced = 10.0,
                    won = null,
                    profitDelta = 0.0
                )
            )
            vm.refreshDayRollover()

            val syncedProfit = awaitVmState(
                description = "todayProfit == 50.0",
                predicate = { vm.todayProfit.value == 50.0 },
                read = { vm.todayProfit.value }
            )
            assertEquals(50.0, syncedProfit, 0.001)

            val syncedSummary = awaitVmState(
                description = "dailyOutcomeSummary confirmedWins=1 pending=1",
                predicate = {
                    val s = vm.dailyOutcomeSummary.value
                    s.confirmedWins == 1 && s.pendingOrUnverifiedCount == 1
                },
                read = { vm.dailyOutcomeSummary.value }
            )
            assertEquals(1, syncedSummary.confirmedWins)
            assertEquals(1, syncedSummary.pendingOrUnverifiedCount)

            val syncedLastFive = awaitVmState(
                description = "lastFiveResults populated",
                predicate = { vm.lastFiveResults.value.isNotEmpty() },
                read = { vm.lastFiveResults.value }
            )
            assertEquals("VM-SYNC-1", syncedLastFive.first().roundId)

            // Saving an invalid strategy through ViewModel must be rejected and logged as ERROR
            val countBefore = singletonDao.getCustomStrategies().size
            vm.saveCustomStrategy(
                CustomPatternStrategy(
                    name = "Invalid VM Color",
                    strategyGroup = StrategyGroup.COLOR_SEQUENCE,
                    strategyMode = StrategyMode.STRATEGY_C_COLOR_PATTERNS,
                    colorSequenceCsv = "Purple,BAD_TOKEN"
                )
            )
            val errLog = awaitVmState(
                description = "rejected invalid strategy ERROR log",
                predicate = {
                    vm.logs.value.any { it.category == LogCategory.ERROR && it.message.contains("Rejected invalid strategy") }
                },
                read = { vm.logs.value }
            )
            assertTrue(errLog.isNotEmpty())
            assertEquals(countBefore, singletonDao.getCustomStrategies().size)
        } finally {
            collectJob1.cancel()
            collectJob2.cancel()
            collectJob3.cancel()
            collectJob4.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            singletonDao.clearRounds()
            singletonDao.clearLogs()
        }
    }

    // -------------------------------------------------------------------------
    // 10. Recovery from interrupted lifecycle operations
    // -------------------------------------------------------------------------
    @Test
    fun lifecycleRecovery_clearsStaleMatches_restoresRoundCounter_andPreservesTodayRecords() = runBlocking {
        // Stale currentlyReached=true flag from prior interrupted session must NOT falsely report matched
        val staleStrategy = CustomPatternStrategy.defaultPatternRecognitionStrategies()[0].copy(
            id = 1L,
            currentlyReached = true,
            currentlyApproaching = true
        )
        val nonMatchingBlue = listOf(makeCrash(1, CrashColorCategory.Blue, dedupKey = "rec_b1"))
        val progress = patternEngine.computeCustomStrategiesProgress(listOf(staleStrategy), nonMatchingBlue)
        assertFalse("Stale currentlyReached flag must not produce false match on Blue crash", progress.isMatched)

        // Round counter restoration prevents roundId collisions across restart
        val now = System.currentTimeMillis()
        val (dayStart, _) = repository.dayBoundsMs(now)
        val yesterday = dayStart - 3_600_000L
        repository.recordRound(RoundRecord(roundId = "R-4", timestampMs = now, crashMultiplier = 2.5, stakePlaced = 10.0, won = true, profitDelta = 15.0))
        repository.recordRound(RoundRecord(roundId = "R-12", timestampMs = now + 100L, crashMultiplier = 0.0, stakePlaced = 10.0, won = null, profitDelta = 0.0))
        repository.recordRound(RoundRecord(roundId = "R-2", timestampMs = yesterday, crashMultiplier = 1.2, stakePlaced = 10.0, won = false, profitDelta = -10.0))
        repository.recordRound(RoundRecord(roundId = "R-99", timestampMs = now + 200L, crashMultiplier = 1.8)) // observation only

        assertEquals(99, repository.getMaxStoredRoundNumber("R-"))

        // clearRecordedGameData must preserve today's settled AND today's pending placed bets, and
        // must never delete previously settled results (they are the daily accounting records).
        repository.clearRecordedGameData()
        val remaining = db.betManagerDao().getRecentRoundsOnce().map { it.roundId }.toSet()
        assertTrue("Today's confirmed bet must be preserved", "R-4" in remaining)
        assertTrue("Today's pending placed bet must be preserved", "R-12" in remaining)
        assertTrue("Previously settled round must survive session clear", "R-2" in remaining)
        assertFalse("Observation-only round should be cleared", "R-99" in remaining)
    }
}
