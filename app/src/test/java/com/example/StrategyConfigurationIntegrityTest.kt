package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.LiveCrashSample
import com.example.data.engine.PatternDetectionEngine
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.CrashColorCategory
import com.example.data.model.CrashRecord
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyGroup
import com.example.data.model.StrategyMode
import com.example.diagnostics.PatternDiagnostics
import com.example.diagnostics.PatternDiagnosticSeverity
import com.example.ui.BetManagerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Strategy configuration integrity and pattern-recognition reliability.
 *
 * Verifies the default pattern definitions (Strategy 1: Purple, Strategy 2: Purple -> Blue -> Blue -> Blue),
 * the user-created-strategy priority rule, persistence across restarts, chronological detection,
 * duplicate handling, database/engine/UI agreement and lifecycle recovery.
 *
 * Scope note: these tests only assert observation/notification behaviour. Nothing here places a bet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StrategyConfigurationIntegrityTest {

    private lateinit var context: Context
    private lateinit var db: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private val engine = PatternDetectionEngine()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, db.betManagerDao())
        PatternDiagnostics.clear()
    }

    @After
    fun tearDown() {
        db.close()
        PatternDiagnostics.clear()
    }

    private fun crash(
        idx: Int,
        color: CrashColorCategory,
        multiplier: Double = defaultMultiplierFor(color),
        timestampMs: Long = 1_700_000_000_000L + (idx * 10_000L),
        dedupKey: String = "aviator_k_$idx",
        observationOrder: Int = idx
    ): CrashRecord = CrashRecord(
        gameId = "aviator",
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

    private fun defaultMultiplierFor(color: CrashColorCategory): Double = when (color) {
        CrashColorCategory.Blue -> 1.40
        CrashColorCategory.Purple -> 3.50
        CrashColorCategory.Pink -> 14.00
        else -> 1.00
    }

    private fun userColorStrategy(
        name: String = "User Pink",
        csv: String = CrashColorCategory.Pink.name,
        id: Long = 0L
    ): CustomPatternStrategy = CustomPatternStrategy(
        id = id,
        name = name,
        strategyGroup = StrategyGroup.COLOR_SEQUENCE,
        strategyMode = StrategyMode.STRATEGY_C_COLOR_PATTERNS,
        colorSequenceCsv = csv
    )

    private fun sample(
        orderIndex: Long,
        color: CrashColorCategory,
        multiplier: Double = defaultMultiplierFor(color),
        timestampMs: Long
    ): LiveCrashSample = LiveCrashSample(
        orderIndex = orderIndex,
        multiplier = multiplier,
        timestampMs = timestampMs,
        gameId = "aviator",
        detectedColorHex = color.defaultHex,
        colorCategory = color,
        isPixelColorVerified = true,
        dedupKey = "live_$orderIndex"
    )

    // ---------------------------------------------------------------------
    // 1. Empty configuration: only the two defaults are active, nothing wagered
    // ---------------------------------------------------------------------
    @Test
    fun emptyConfiguration_activatesOnlyTheTwoDefaultPatternDefinitions() = runBlocking {
        val dao = db.betManagerDao()
        assertTrue("No strategies should exist before seeding", dao.getCustomStrategies().isEmpty())

        BetManagerDatabase.seedDefaultsIfNeeded(dao)

        val stored = dao.getCustomStrategies()
        assertEquals(2, stored.size)
        assertFalse(CustomPatternStrategy.hasValidUserCreatedStrategy(stored))

        val strategy1 = stored.first { it.name == CustomPatternStrategy.DEFAULT_STRATEGY_1_NAME }
        val strategy2 = stored.first { it.name == CustomPatternStrategy.DEFAULT_STRATEGY_2_NAME }

        assertEquals(listOf(CrashColorCategory.Purple), strategy1.getColorSequence())
        assertEquals(
            listOf(
                CrashColorCategory.Purple,
                CrashColorCategory.Blue,
                CrashColorCategory.Blue,
                CrashColorCategory.Blue
            ),
            strategy2.getColorSequence()
        )

        // Both defaults are persisted as defaults, enabled for observation, and not alarm-styled.
        stored.forEach { row ->
            assertTrue("${row.name} must be flagged as a generated default", row.isDefaultPatternDefinition())
            assertTrue(row.isEnabled)
            assertTrue(row.notificationEnabled)
            assertFalse(row.useAlarmStyle)
            assertTrue("Internal markers must never leak into user-visible text", row.customMessage.isBlank())
        }

        val active = CustomPatternStrategy.resolveActivePatternStrategies(stored)
        assertEquals(
            listOf(
                CustomPatternStrategy.DEFAULT_STRATEGY_1_NAME,
                CustomPatternStrategy.DEFAULT_STRATEGY_2_NAME
            ),
            active.map { it.name }
        )

        // An empty configuration must be reported as "no strategy", never as a match.
        val emptyProgress = engine.computeCustomStrategiesProgress(emptyList(), emptyList())
        assertFalse(emptyProgress.isMatched)
        assertTrue(emptyProgress.statusText.contains("No strategy", ignoreCase = true))
    }

    // ---------------------------------------------------------------------
    // 2. Seeding is idempotent and duplicate-free across restarts
    // ---------------------------------------------------------------------
    @Test
    fun defaultSeeding_isIdempotent_andCreatesNoDuplicatesOnRestart() = runBlocking {
        val dao = db.betManagerDao()
        val first = BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao)
        assertEquals(2, first.seededNames.size)

        repeat(4) {
            val repeatResult = BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao)
            assertTrue(
                "Repeat seeding must be a no-op, was ${repeatResult.seededNames}",
                repeatResult.seededNames.isEmpty()
            )
        }
        assertEquals(2, dao.getCustomStrategies().size)
        assertEquals("already_present", BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao).skippedReason)
    }

    // ---------------------------------------------------------------------
    // 2b. Concurrent startup paths cannot duplicate the defaults
    // ---------------------------------------------------------------------
    @Test
    fun concurrentSeedingPaths_neverDuplicateTheDefaults() = runBlocking {
        val dao = db.betManagerDao()
        // Database init, repository init and engine init all seed concurrently during startup.
        val executor = java.util.concurrent.Executors.newFixedThreadPool(6)
        try {
            val futures = (1..6).map {
                executor.submit {
                    runBlocking { BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao) }
                }
            }
            futures.forEach { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
        } finally {
            executor.shutdown()
        }

        val stored = dao.getCustomStrategies()
        assertEquals(
            "Concurrent seeding must produce exactly one row per default, was ${stored.map { it.name }}",
            2,
            stored.size
        )
        assertEquals(1, stored.count { it.name == CustomPatternStrategy.DEFAULT_STRATEGY_1_NAME })
        assertEquals(1, stored.count { it.name == CustomPatternStrategy.DEFAULT_STRATEGY_2_NAME })
    }

    // ---------------------------------------------------------------------
    // 3. User-created strategies take priority and defaults are never altered
    // ---------------------------------------------------------------------
    @Test
    fun userCreatedStrategy_takesPriority_andDefaultsAreNeverOverwritten() = runBlocking {
        val dao = db.betManagerDao()
        BetManagerDatabase.seedDefaultsIfNeeded(dao)
        val defaultsBefore = dao.getCustomStrategies().sortedBy { it.id }

        val userId = repository.saveCustomStrategy(userColorStrategy())
        assertTrue(userId > 0)

        // Re-seeding with a valid user strategy present must not add, edit or delete anything.
        val seedResult = BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao)
        assertEquals("user_strategies_present", seedResult.skippedReason)
        assertTrue(seedResult.seededNames.isEmpty())

        val afterSeed = dao.getCustomStrategies().sortedBy { it.id }
        assertEquals(defaultsBefore.size + 1, afterSeed.size)
        val defaultsAfter = afterSeed.filter { it.isDefaultPatternDefinition() }
        assertEquals(defaultsBefore.map { it.id to it.colorSequenceCsv }, defaultsAfter.map { it.id to it.colorSequenceCsv })

        val active = CustomPatternStrategy.resolveActivePatternStrategies(afterSeed)
        assertEquals(listOf("User Pink"), active.map { it.name })

        // The engine must not report the (now superseded) default Purple pattern.
        val purpleOnly = listOf(crash(1, CrashColorCategory.Purple))
        val batch = engine.evaluateStrategiesOnCrashRecords(afterSeed, purpleOnly)
        assertTrue("Paused defaults must not raise pattern events", batch.events.isEmpty())
        assertTrue("Paused defaults must not record occurrences", batch.newOccurrences.isEmpty())

        // The user's own strategy is still honoured.
        val pinkCrash = listOf(crash(1, CrashColorCategory.Pink, dedupKey = "pink_1"))
        val pinkBatch = engine.evaluateStrategiesOnCrashRecords(afterSeed, pinkCrash)
        assertEquals(1, pinkBatch.newOccurrences.size)
        assertEquals("User Pink", pinkBatch.newOccurrences.first().strategyName)
    }

    // ---------------------------------------------------------------------
    // 4. Editing a default keeps its identity (and cannot fork into a user strategy)
    // ---------------------------------------------------------------------
    @Test
    fun editingDefaultStrategy_keepsDefaultIdentity_andDoesNotCreateDuplicates() = runBlocking {
        val dao = db.betManagerDao()
        BetManagerDatabase.seedDefaultsIfNeeded(dao)
        val strategy1 = dao.getCustomStrategies().first { it.name == CustomPatternStrategy.DEFAULT_STRATEGY_1_NAME }

        // Simulate the strategy editor: name changed, message cleared, sequence edited.
        val edited = strategy1.copy(
            name = "My Purple Observation",
            customMessage = "",
            colorSequenceCsv = "${CrashColorCategory.Purple.name},${CrashColorCategory.Purple.name}"
        )
        repository.updateCustomStrategy(edited)

        val reloaded = dao.getCustomStrategyById(strategy1.id)
        assertNotNull(reloaded)
        assertTrue(
            "A renamed default must stay a default, otherwise it silently outranks the other default",
            reloaded!!.isDefaultPatternDefinition()
        )
        assertEquals("My Purple Observation", reloaded.name)

        // Restart-time seeding must not resurrect a second "Strategy 1" row.
        val seedResult = BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao)
        val afterRestart = dao.getCustomStrategies()
        assertEquals(2, afterRestart.size)
        assertTrue(seedResult.seededNames.isEmpty())
        assertEquals(
            "defaults_customised",
            BetManagerDatabase.seedDefaultPatternStrategiesIfNeeded(dao).skippedReason
        )
    }

    // ---------------------------------------------------------------------
    // 5. Configuration persists across a real database close/reopen
    // ---------------------------------------------------------------------
    @Test
    fun strategyConfiguration_persistsAcrossDatabaseRestart() = runBlocking {
        val dbFile = File(context.filesDir, "strategy_persist_${System.nanoTime()}.db")
        try {
            val db1 = Room.databaseBuilder(context, BetManagerDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            val userId: Long
            try {
                val dao1 = db1.betManagerDao()
                BetManagerDatabase.seedDefaultsIfNeeded(dao1)
                dao1.upsertConfig(StrategyConfig(baseStake = 25.0, lowThreshold = 2.5, bigThreshold = 12.0))
                userId = dao1.upsertCustomStrategy(userColorStrategy(name = "Persisted", csv = "Pink,Purple"))
                assertEquals(3, dao1.getCustomStrategies().size)
            } finally {
                db1.close()
            }

            val db2 = Room.databaseBuilder(context, BetManagerDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            try {
                val dao2 = db2.betManagerDao()
                BetManagerDatabase.seedDefaultsIfNeeded(dao2)
                val reloaded = dao2.getCustomStrategies()

                assertEquals("Restart must not duplicate or drop strategies", 3, reloaded.size)
                assertEquals(2, reloaded.count { it.isDefaultPatternDefinition() })
                val user = reloaded.first { it.id == userId }
                assertEquals("Persisted", user.name)
                assertEquals(
                    listOf(CrashColorCategory.Pink, CrashColorCategory.Purple),
                    user.getColorSequence()
                )
                val config = dao2.getConfig()
                assertNotNull(config)
                assertEquals(25.0, config!!.baseStake, 0.001)
                assertEquals(2.5, config.lowThreshold, 0.001)
            } finally {
                db2.close()
            }
        } finally {
            dbFile.delete()
            File("${dbFile.absolutePath}-wal").delete()
            File("${dbFile.absolutePath}-shm").delete()
        }
    }

    // ---------------------------------------------------------------------
    // 6. Detection only honours chronological order (including timestamp ties)
    // ---------------------------------------------------------------------
    @Test
    fun patternDetection_requiresChronologicalOrder() {
        val strategy2 = CustomPatternStrategy.defaultPatternRecognitionStrategies()[1].copy(id = 2L)

        val chronological = listOf(
            crash(1, CrashColorCategory.Purple, dedupKey = "c1"),
            crash(2, CrashColorCategory.Blue, dedupKey = "c2"),
            crash(3, CrashColorCategory.Blue, dedupKey = "c3"),
            crash(4, CrashColorCategory.Blue, dedupKey = "c4")
        )
        assertEquals(
            "Purple -> Blue -> Blue -> Blue must be detected",
            1,
            engine.evaluateStrategiesOnCrashRecords(listOf(strategy2), chronological).newOccurrences.size
        )

        val reversed = listOf(
            crash(1, CrashColorCategory.Blue, dedupKey = "r1"),
            crash(2, CrashColorCategory.Blue, dedupKey = "r2"),
            crash(3, CrashColorCategory.Blue, dedupKey = "r3"),
            crash(4, CrashColorCategory.Purple, dedupKey = "r4")
        )
        assertTrue(
            "Blue -> Blue -> Blue -> Purple must never satisfy Strategy 2",
            engine.evaluateStrategiesOnCrashRecords(listOf(strategy2), reversed).newOccurrences.isEmpty()
        )

        // Same timestamp: observation order decides, and a shuffled input still resolves chronologically.
        val sameTs = 1_700_000_500_000L
        val tiedShuffled = listOf(
            crash(0, CrashColorCategory.Blue, timestampMs = sameTs, dedupKey = "t4", observationOrder = 4),
            crash(0, CrashColorCategory.Blue, timestampMs = sameTs, dedupKey = "t2", observationOrder = 2),
            crash(0, CrashColorCategory.Purple, timestampMs = sameTs, dedupKey = "t1", observationOrder = 1),
            crash(0, CrashColorCategory.Blue, timestampMs = sameTs, dedupKey = "t3", observationOrder = 3)
        )
        assertEquals(
            "Timestamp ties must be resolved by observation order",
            1,
            engine.evaluateStrategiesOnCrashRecords(listOf(strategy2), tiedShuffled).newOccurrences.size
        )
    }

    // ---------------------------------------------------------------------
    // 7. A lost baseline must not replay old history as a new detection
    // ---------------------------------------------------------------------
    @Test
    fun patternDetection_doesNotReplayHistoryWhenBaselineRecordIsGone() {
        val strategy2 = CustomPatternStrategy.defaultPatternRecognitionStrategies()[1].copy(
            id = 2L,
            lastEvaluatedRecordKey = "pruned_record_key"
        )
        val history = listOf(
            crash(1, CrashColorCategory.Purple, dedupKey = "h1"),
            crash(2, CrashColorCategory.Blue, dedupKey = "h2"),
            crash(3, CrashColorCategory.Blue, dedupKey = "h3"),
            crash(4, CrashColorCategory.Blue, dedupKey = "h4"),
            crash(5, CrashColorCategory.Pink, dedupKey = "h5")
        )

        val batch = engine.evaluateStrategiesOnCrashRecords(listOf(strategy2), history)

        assertTrue("Old matches must not be re-alerted when the baseline is gone", batch.events.isEmpty())
        assertTrue("Old matches must not be re-recorded as occurrences", batch.newOccurrences.isEmpty())
        assertFalse(
            "A stale historical match must not be reported as the current state",
            batch.updatedStrategies.first().currentlyReached
        )
        assertTrue(
            "The missing baseline must be reported",
            PatternDiagnostics.entriesFor(PatternDetectionEngine.COMPONENT).any {
                it.severity == PatternDiagnosticSeverity.WARNING && it.message.contains("Baseline record")
            }
        )

        // A brand-new strategy (no baseline yet) still establishes its state from stored history.
        val fresh = strategy2.copy(id = 3L, lastEvaluatedRecordKey = null)
        assertEquals(
            1,
            engine.evaluateStrategiesOnCrashRecords(listOf(fresh), history).newOccurrences.size
        )
    }

    // ---------------------------------------------------------------------
    // 8. Unkeyed / duplicate crash rows cannot double-count a sequence
    // ---------------------------------------------------------------------
    @Test
    fun unkeyedAndDuplicateCrashRecords_cannotFabricateAPattern() {
        val strategy2 = CustomPatternStrategy.defaultPatternRecognitionStrategies()[1].copy(id = 2L)

        val unkeyed = listOf(
            crash(1, CrashColorCategory.Purple, dedupKey = "u1"),
            crash(2, CrashColorCategory.Blue, dedupKey = ""),
            crash(3, CrashColorCategory.Blue, dedupKey = ""),
            crash(4, CrashColorCategory.Blue, dedupKey = "  ")
        )
        assertTrue(
            "Rows without a dedup key must be excluded rather than counted three times",
            engine.evaluateStrategiesOnCrashRecords(listOf(strategy2), unkeyed).newOccurrences.isEmpty()
        )
        assertTrue(
            "Excluded rows must be reported",
            PatternDiagnostics.entriesFor(PatternDetectionEngine.COMPONENT).any {
                it.message.contains("no dedup key")
            }
        )

        val duplicated = listOf(
            crash(1, CrashColorCategory.Purple, dedupKey = "d1"),
            crash(2, CrashColorCategory.Blue, dedupKey = "d2"),
            crash(2, CrashColorCategory.Blue, dedupKey = "d2"),
            crash(2, CrashColorCategory.Blue, dedupKey = "d2")
        )
        assertTrue(
            "A repeated record must not satisfy Purple -> Blue -> Blue -> Blue",
            engine.evaluateStrategiesOnCrashRecords(listOf(strategy2), duplicated).newOccurrences.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 9. Database, detection engine and evaluator agree on colour resolution
    // ---------------------------------------------------------------------
    @Test
    fun colorResolution_isConsistentBetweenEngineAndEvaluator() {
        val userPurple = userColorStrategy(name = "Purple Tier", csv = CrashColorCategory.Purple.name, id = 77L)

        // Stored rounds whose colour tier could not be pixel-verified are classified as Other.
        val unverified = listOf(
            crash(1, CrashColorCategory.Other, multiplier = 3.50, dedupKey = "o1")
        )
        val batch = engine.evaluateStrategiesOnCrashRecords(listOf(userPurple), unverified)
        assertEquals(
            "Engine must resolve the Purple tier from the multiplier, as the evaluator does",
            1,
            batch.newOccurrences.size
        )

        // Every input that the engine counts must produce the same resolved tier for the evaluator.
        unverified.forEach { record ->
            assertEquals(
                com.example.data.model.ColorClassifier.resolveEffectiveCategory(
                    record.colorCategory,
                    record.multiplier
                ),
                CrashColorCategory.Purple
            )
        }
    }

    // ---------------------------------------------------------------------
    // 10. Database/UI synchronization reflects the persisted active configuration
    // ---------------------------------------------------------------------
    @Test
    fun databaseToUiSync_reflectsPersistedActiveConfiguration() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val singletonDb = BetManagerDatabase.getInstance(app)
        val singletonDao = singletonDb.betManagerDao()

        // The singleton seeds itself asynchronously on creation; let it settle before resetting it.
        val settleDeadline = System.currentTimeMillis() + 5000L
        while (System.currentTimeMillis() < settleDeadline && singletonDao.getCustomStrategies().isEmpty()) {
            Thread.sleep(20L)
        }

        // Deterministic starting point: remove every strategy left behind, then seed defaults.
        singletonDao.getCustomStrategies().forEach { singletonDao.deleteCustomStrategyById(it.id) }
        BetManagerDatabase.seedDefaultsIfNeeded(singletonDao)
        assertEquals(2, singletonDao.getCustomStrategies().size)

        val vm = BetManagerViewModel(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectStored = scope.launch { vm.customStrategies.collect {} }
        val collectActive = scope.launch { vm.activeCustomStrategies.collect {} }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            awaitUiState(
                description = "defaults active",
                predicate = {
                    vm.customStrategies.value.size == 2 && vm.activeCustomStrategies.value.size == 2
                }
            ) {
                "stored=${vm.customStrategies.value.map { it.name }}, " +
                    "active=${vm.activeCustomStrategies.value.map { it.name }}"
            }

            val userId = vm.repository.saveCustomStrategy(userColorStrategy(name = "UI Priority"))
            awaitUiState(
                description = "user strategy becomes the only active strategy",
                predicate = {
                    vm.activeCustomStrategies.value.map { it.name } == listOf("UI Priority") &&
                        vm.customStrategies.value.size == 3
                }
            ) {
                "stored=${vm.customStrategies.value.map { it.name }}, " +
                    "active=${vm.activeCustomStrategies.value.map { it.name }}"
            }

            vm.repository.deleteCustomStrategy(userId)
            awaitUiState(
                description = "defaults become active again after the user strategy is removed",
                predicate = {
                    vm.customStrategies.value.size == 2 &&
                        vm.activeCustomStrategies.value.count { it.isDefaultPatternDefinition() } == 2
                }
            ) {
                "stored=${vm.customStrategies.value.map { it.name }}, " +
                    "active=${vm.activeCustomStrategies.value.map { it.name }}"
            }
        } finally {
            collectStored.cancel()
            collectActive.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            singletonDao.getCustomStrategies().forEach { singletonDao.deleteCustomStrategyById(it.id) }
            BetManagerDatabase.seedDefaultsIfNeeded(singletonDao)
        }
    }

    private fun awaitUiState(
        timeoutMs: Long = 5000L,
        description: String,
        predicate: () -> Boolean,
        read: () -> String = { "" }
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(20L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for $description (observed: ${read()})", predicate())
    }

    // ---------------------------------------------------------------------
    // 11. Lifecycle recovery: transient match flags do not survive a restart
    // ---------------------------------------------------------------------
    @Test
    fun startupRecovery_clearsStaleTransientMatchFlags() = runBlocking {
        val dao = db.betManagerDao()
        BetManagerDatabase.seedDefaultsIfNeeded(dao)
        val stale = dao.getCustomStrategies().first().copy(
            currentlyReached = true,
            currentlyApproaching = true,
            lastTriggeredOccurrenceKey = "stratC_stale_signature"
        )
        repository.updateCustomStrategy(stale)

        // A stale flag reaches the UI as a match for time-based strategies.
        val timeStrategy = stale.copy(
            strategyMode = StrategyMode.STRATEGY_B_BIG_INTERVALS,
            strategyGroup = StrategyGroup.TIME_INTERVAL,
            bigMultiplierThreshold = 10.0
        )
        val history = listOf(crash(1, CrashColorCategory.Blue, dedupKey = "life_1"))
        assertTrue(
            "Precondition: the stale flag is displayed as a match",
            engine.computeCustomStrategiesProgress(listOf(timeStrategy), history).isMatched
        )

        BetManagerDatabase.resetTransientDetectionStateOnStartup(dao)

        val recovered = dao.getCustomStrategyById(stale.id)
        assertNotNull(recovered)
        assertFalse("currentlyReached must be re-derived after a restart", recovered!!.currentlyReached)
        assertFalse("currentlyApproaching must be re-derived after a restart", recovered.currentlyApproaching)
        assertEquals(
            "Acknowledged occurrence keys must survive the reset",
            "stratC_stale_signature",
            recovered.lastTriggeredOccurrenceKey
        )
        assertFalse(
            "The recovered strategy must not report a stale match",
            engine.computeCustomStrategiesProgress(listOf(recovered), history).isMatched
        )
    }

    // ---------------------------------------------------------------------
    // 12. Invalid definitions are identified instead of silently ignored
    // ---------------------------------------------------------------------
    @Test
    fun invalidPatternDefinitions_areReportedInsteadOfSilentlyIgnored() {
        val invalid = userColorStrategy(name = "Broken Sequence", csv = "Purple,NOT_A_COLOR", id = 55L)
        val validation = com.example.data.model.StrategyRangeValidator.validate(invalid, emptyList())
        assertFalse(validation.isValid)
        assertTrue(validation.blockingErrors.any { it.contains("NOT_A_COLOR") })

        val batch = engine.evaluateStrategiesOnCrashRecords(
            listOf(invalid),
            listOf(crash(1, CrashColorCategory.Purple, dedupKey = "inv_1"))
        )
        assertTrue(batch.events.isEmpty())
        assertTrue(batch.newOccurrences.isEmpty())
        assertFalse(batch.updatedStrategies.first().currentlyReached)

        val diagnostics = PatternDiagnostics.entriesFor(PatternDetectionEngine.COMPONENT)
        assertTrue(
            "An invalid pattern definition must be reported with its strategy name",
            diagnostics.any {
                it.severity == PatternDiagnosticSeverity.WARNING &&
                    it.message.contains("Broken Sequence")
            }
        )
        assertFalse(
            "An invalid definition must never be treated as a user strategy that outranks the defaults",
            CustomPatternStrategy.hasValidUserCreatedStrategy(listOf(invalid))
        )
    }

    // ---------------------------------------------------------------------
    // 13. Migration 9 -> 10 preserves rows and backfills the default flag
    // ---------------------------------------------------------------------
    @Test
    fun migration9To10_addsDefaultFlagBackfillsLegacyDefaults_andPreservesUserRows() {
        val dbName = "migration_9_10_${System.nanoTime()}.db"
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    // Shape of the file before the flag column existed (columns the migration touches).
                    db.execSQL(
                        "CREATE TABLE custom_pattern_strategies (" +
                            "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "name TEXT NOT NULL, " +
                            "customMessage TEXT NOT NULL, " +
                            "isEnabled INTEGER NOT NULL)"
                    )
                    val legacyMarker = CustomPatternStrategy.DEFAULT_PATTERN_ONLY_MARKER
                    db.execSQL(
                        "INSERT INTO custom_pattern_strategies (name, customMessage, isEnabled) VALUES " +
                            "('Strategy 1', '$legacyMarker Default strategy: Purple', 1)," +
                            "('My Own Rule', 'Watching pink streaks', 1)," +
                            "('Strategy 2', '$legacyMarker Default strategy: Purple -> Blue', 0)"
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
        try {
            val supportDb = helper.writableDatabase
            BetManagerDatabase.MIGRATION_9_10.migrate(supportDb)

            supportDb.query(
                "SELECT name, customMessage, isDefaultGenerated FROM custom_pattern_strategies " +
                    "WHERE isDefaultGenerated = 1 ORDER BY id"
            ).use { cursor ->
                assertEquals("Both legacy defaults must be flagged", 2, cursor.count)
                cursor.moveToFirst()
                assertEquals("Strategy 1", cursor.getString(0))
                cursor.moveToNext()
                assertEquals("Strategy 2", cursor.getString(0))
            }

            supportDb.query(
                "SELECT customMessage FROM custom_pattern_strategies WHERE name = 'My Own Rule'"
            ).use { cursor ->
                assertEquals("User rows must survive the migration", 1, cursor.count)
                cursor.moveToFirst()
                assertEquals("Watching pink streaks", cursor.getString(0))
            }

            supportDb.query("SELECT COUNT(*) FROM custom_pattern_strategies").use { cursor ->
                cursor.moveToFirst()
                assertEquals("No stored strategy may be dropped", 3, cursor.getInt(0))
            }

            supportDb.query(
                "SELECT isEnabled FROM custom_pattern_strategies WHERE name = 'Strategy 2'"
            ).use { cursor ->
                cursor.moveToFirst()
                assertEquals("Persisted enabled state must not change", 0, cursor.getInt(0))
            }
        } finally {
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    // ---------------------------------------------------------------------
    // 14. Seeded defaults are observation-only definitions (no wager config)
    // ---------------------------------------------------------------------
    @Test
    fun defaultDefinitions_areObservationOnly() {
        val defaults = CustomPatternStrategy.defaultPatternRecognitionStrategies()
        assertEquals(2, defaults.size)
        defaults.forEach { definition ->
            assertTrue(definition.isDefaultGenerated)
            assertEquals(
                "Defaults must be evaluated as colour sequences",
                StrategyMode.STRATEGY_C_COLOR_PATTERNS,
                definition.strategyMode
            )
            assertEquals(StrategyGroup.COLOR_SEQUENCE, definition.effectiveGroup())
            assertEquals("Defaults monitor every game", "ALL", definition.targetGameId)
            assertEquals("Defaults must not delay observation", 0, definition.waitingPeriodSeconds)
            assertTrue("Defaults are observation-only", definition.notificationEnabled)
        }

        // Detection from a default definition may only ever produce pattern alerts, never wagering actions.
        val purpleHistory = listOf(crash(1, CrashColorCategory.Purple, dedupKey = "obs_1"))
        val batch = engine.evaluateStrategiesOnCrashRecords(
            defaults.mapIndexed { index, definition -> definition.copy(id = index + 1L) },
            purpleHistory
        )
        assertEquals(1, batch.newOccurrences.size)
        assertTrue(
            "Only pattern notifications may be emitted",
            batch.events.all { it.notificationType.name.startsWith("STRATEGY_") }
        )
    }
}
