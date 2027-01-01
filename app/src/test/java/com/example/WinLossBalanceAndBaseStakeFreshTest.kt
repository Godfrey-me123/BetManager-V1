package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.StakeCalculator
import com.example.data.engine.UiPresentationMapper
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.local.RoundWriteStatus
import com.example.data.model.AfterLossMode
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.PersistedBetSnapshot
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.service.SwitchState
import com.example.ui.BetManagerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Targeted Robolectric verification for Fix_record_5d3d2630.txt:
 * - All 10 required win/loss, balance, deduplication, persistence, concurrency, and unreadable-balance checks
 * - Unverified -> Confirmed / NO BET atomic promotion via persistent roundSignature -> roundId mapping
 * - Already-applied outcome reconciliation (crash between outcomeAppliedSignatures and DB write)
 * - Section 10 explicit 3-way base-stake integrity test (configured vs. persisted vs. displayed)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WinLossBalanceAndBaseStakeFreshTest {

    private lateinit var context: Context
    private lateinit var db: BetManagerDatabase
    private lateinit var repository: BetManagerRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        db = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, db.betManagerDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun <T> awaitVmState(
        description: String,
        timeoutMs: Long = 5_000L,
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

    // 1. Confirmed win remains recorded after subsequent state updates
    @Test
    fun t01_confirmedWinRemainsRecordedAfterSubsequentUpdates() = runBlocking {
        val now = System.currentTimeMillis()
        val first = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "R-WIN-1",
                timestampMs = now,
                crashMultiplier = 2.8,
                stakePlaced = 20.0,
                targetMultiplier = 2.0,
                won = true,
                profitDelta = 20.0,
                strategyName = "Strategy 1"
            )
        )
        assertEquals(RoundWriteStatus.INSERTED, first.status)

        // Subsequent unverified, NO BET, observation, and conflicting loss updates on same roundId
        val unverifiedTry = repository.recordRoundWithStatus(
            RoundRecord(roundId = "R-WIN-1", timestampMs = now + 100, crashMultiplier = 2.8, stakePlaced = 20.0, won = null, profitDelta = 0.0)
        )
        val noBetTry = repository.recordRoundWithStatus(
            RoundRecord(roundId = "R-WIN-1", timestampMs = now + 200, crashMultiplier = 2.8, stakePlaced = null, won = null, profitDelta = 0.0, strategyName = "NO BET")
        )
        val overwriteLossTry = repository.recordRoundWithStatus(
            RoundRecord(roundId = "R-WIN-1", timestampMs = now + 300, crashMultiplier = 1.1, stakePlaced = 20.0, won = false, profitDelta = -20.0)
        )

        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, unverifiedTry.status)
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, noBetTry.status)
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, overwriteLossTry.status)

        // Session clear of unsettled/historical must also preserve today's confirmed win
        repository.clearRecordedGameData()

        val stored = repository.findRoundByRoundId("R-WIN-1")
        assertNotNull(stored)
        assertEquals(true, stored?.won)
        assertEquals(20.0, stored!!.profitDelta, 0.001)
        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(1, summary.confirmedWins)
        assertEquals(0, summary.confirmedLosses)
        assertEquals(20.0, summary.confirmedProfit, 0.001)
    }

    // 2. Confirmed loss remains recorded after subsequent state updates
    @Test
    fun t02_confirmedLossRemainsRecordedAfterSubsequentUpdates() = runBlocking {
        val now = System.currentTimeMillis()
        val first = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "R-LOSS-1",
                timestampMs = now,
                crashMultiplier = 1.25,
                stakePlaced = 25.0,
                targetMultiplier = 2.0,
                won = false,
                profitDelta = -25.0,
                strategyName = "Strategy 2"
            )
        )
        assertEquals(RoundWriteStatus.INSERTED, first.status)

        val unverifiedTry = repository.recordRoundWithStatus(
            RoundRecord(roundId = "R-LOSS-1", timestampMs = now + 100, crashMultiplier = 1.25, stakePlaced = 25.0, won = null, profitDelta = 0.0)
        )
        val overwriteWinTry = repository.recordRoundWithStatus(
            RoundRecord(roundId = "R-LOSS-1", timestampMs = now + 200, crashMultiplier = 5.0, stakePlaced = 25.0, won = true, profitDelta = 100.0)
        )
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, unverifiedTry.status)
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, overwriteWinTry.status)

        repository.clearRecordedGameData()

        val stored = repository.findRoundByRoundId("R-LOSS-1")
        assertNotNull(stored)
        assertEquals(false, stored?.won)
        assertEquals(-25.0, stored!!.profitDelta, 0.001)
        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(0, summary.confirmedWins)
        assertEquals(1, summary.confirmedLosses)
        assertEquals(-25.0, summary.confirmedProfit, 0.001)
    }

    // 3. Balance increases are recorded accurately
    @Test
    fun t03_balanceIncreasesAreRecordedAccurately() = runBlocking {
        val t0 = 1_750_000_000_000L
        assertTrue(repository.saveLastVerifiedGameBalance(500.0, observedAtMs = t0))
        assertTrue(repository.saveLastVerifiedGameBalance(540.0, observedAtMs = t0 + 1_000L))
        assertEquals(540.0, repository.getLastVerifiedGameBalance()!!, 0.001)
        assertEquals(t0 + 1_000L, repository.getLastVerifiedGameBalanceTimestampMs())

        // Stale older observation must NOT regress the newer balance
        assertFalse(repository.saveLastVerifiedGameBalance(510.0, observedAtMs = t0 + 500L))
        assertEquals(540.0, repository.getLastVerifiedGameBalance()!!, 0.001)

        // Win record delta matches balance increase (+40.0)
        val now = System.currentTimeMillis()
        repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "BAL-UP-1",
                timestampMs = now,
                crashMultiplier = 3.0,
                stakePlaced = 20.0,
                targetMultiplier = 3.0,
                won = true,
                profitDelta = 40.0
            )
        )
        assertEquals(40.0, repository.getTodayProfit(now), 0.001)
    }

    // 4. Balance decreases are recorded accurately
    @Test
    fun t04_balanceDecreasesAreRecordedAccurately() = runBlocking {
        val t0 = 1_750_000_000_000L
        assertTrue(repository.saveLastVerifiedGameBalance(540.0, observedAtMs = t0))
        assertTrue(repository.saveLastVerifiedGameBalance(515.0, observedAtMs = t0 + 1_000L))
        assertEquals(515.0, repository.getLastVerifiedGameBalance()!!, 0.001)
        assertEquals(t0 + 1_000L, repository.getLastVerifiedGameBalanceTimestampMs())

        val now = System.currentTimeMillis()
        repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "BAL-DN-1",
                timestampMs = now,
                crashMultiplier = 1.15,
                stakePlaced = 25.0,
                targetMultiplier = 2.0,
                won = false,
                profitDelta = -25.0
            )
        )
        assertEquals(-25.0, repository.getTodayProfit(now), 0.001)
    }

    // 5. Duplicate events are not counted twice & unverified promotes cleanly via roundSignature -> roundId mapping
    @Test
    fun t05_duplicateEventsNotCountedTwiceAndUnverifiedPromotesWithoutOrphanRow() = runBlocking {
        val now = System.currentTimeMillis()
        val sig = "SIG_PROMOTE_TEST_1"

        // Save unverified row with mapped roundId
        val assignedId = "R-50"
        repository.saveMappedRoundId(sig, assignedId)
        val unvRes = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = assignedId,
                timestampMs = now,
                crashMultiplier = 2.5,
                stakePlaced = 30.0,
                targetMultiplier = 2.0,
                won = null,
                profitDelta = 0.0,
                strategyName = "Pending Bet"
            )
        )
        assertEquals(RoundWriteStatus.INSERTED, unvRes.status)
        assertEquals(1, repository.getDailyOutcomeSummary(now).pendingOrUnverifiedCount)

        // Later confirmation resolves the exact same mapped roundId
        val resolvedId = repository.getMappedRoundId(sig)!!
        assertEquals(assignedId, resolvedId)
        val promoted = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = resolvedId,
                timestampMs = now + 2_000L,
                crashMultiplier = 2.5,
                stakePlaced = 30.0,
                targetMultiplier = 2.0,
                won = true,
                profitDelta = 30.0,
                strategyName = "Strategy 1"
            )
        )
        assertEquals(RoundWriteStatus.PROMOTED_TO_CONFIRMED, promoted.status)

        // Replay the same confirmed event twice
        val dup1 = repository.recordRoundWithStatus(
            RoundRecord(roundId = resolvedId, timestampMs = now + 2_500L, crashMultiplier = 2.5, stakePlaced = 30.0, won = true, profitDelta = 30.0)
        )
        val dup2 = repository.recordRoundWithStatus(
            RoundRecord(roundId = resolvedId, timestampMs = now + 3_000L, crashMultiplier = 2.5, stakePlaced = 30.0, won = true, profitDelta = 30.0)
        )
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, dup1.status)
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, dup2.status)

        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(1, summary.confirmedWins)
        assertEquals(0, summary.confirmedLosses)
        assertEquals(0, summary.pendingOrUnverifiedCount)
        assertEquals(30.0, summary.confirmedProfit, 0.001)
    }

    // 5b. Unverified bet resolved to NO BET clears pending count cleanly
    @Test
    fun t05b_unverifiedPromotedToNoBetClearsPendingCount() = runBlocking {
        val now = System.currentTimeMillis()
        val sig = "SIG_NOBET_PROMOTE"
        repository.saveMappedRoundId(sig, "R-77")
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "R-77", timestampMs = now, crashMultiplier = 1.4, stakePlaced = 15.0, won = null, profitDelta = 0.0)
        )
        assertEquals(1, repository.getDailyOutcomeSummary(now).pendingOrUnverifiedCount)

        val res = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = repository.getMappedRoundId(sig)!!,
                timestampMs = now + 1_000L,
                crashMultiplier = 1.4,
                stakePlaced = null,
                won = null,
                profitDelta = 0.0,
                strategyName = "NO BET"
            )
        )
        assertEquals(RoundWriteStatus.PROMOTED_TO_NO_BET, res.status)
        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(0, summary.pendingOrUnverifiedCount)
        assertEquals(1, summary.observationOnlyCount)
    }

    // 5c. End-to-end engine reconciliation: outcomeAppliedSignatures persisted before crash still reconciles confirmed DB row
    @Test
    fun t05c_engineReconcilesConfirmedRowWhenOutcomeAlreadyMarkedApplied() = runBlocking {
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            repository.saveConfig(
                StrategyConfig(
                    baseStake = 20.0,
                    afterLoss = AfterLossMode.KEEP,
                    autoBalanceBaseStakeEnabled = false,
                    cashOutTarget = 2.0,
                    gameAutoCashOutEnabled = true,
                    gameAutoCashOutTarget = 2.0
                )
            )
            val sig = "SIG_CRASH_BETWEEN_PREFS_AND_DB"
            val now = System.currentTimeMillis()
            repository.saveOutcomeAppliedSignature(sig)
            repository.saveMappedRoundId(sig, "R-90")
            repository.recordRoundWithStatus(
                RoundRecord(
                    roundId = "R-90",
                    timestampMs = now,
                    crashMultiplier = 3.0,
                    stakePlaced = 20.0,
                    targetMultiplier = 2.0,
                    won = null,
                    profitDelta = 0.0,
                    strategyName = "Pending Bet"
                )
            )
            // Persist session snapshot with this pending bet so engine restores it on startup
            repository.saveGameSessionSnapshot(
                GameSessionSnapshot(
                    sessionActive = true,
                    intentionallyStopped = false,
                    platformPackage = "com.android.chrome",
                    siteName = "https://example-game.test/aviator",
                    gameId = "aviator",
                    gameTitle = "Aviator",
                    pendingSettlementBets = listOf(
                        PersistedBetSnapshot(
                            roundSignature = sig,
                            stake = 20.0,
                            targetMultiplier = 2.0,
                            strategyName = "Strategy 1",
                            placedAtMs = now,
                            balanceBeforeBet = 1000.0,
                            balanceAfterConfirm = 980.0,
                            latestObservedBalance = 1020.0,
                            autoCashOutStateAtBet = SwitchState.ON,
                            autoCashOutTargetAtBet = 2.0,
                            roundEpochId = 1L,
                            isTapUncertain = false,
                            baseStakeAtBet = 20.0
                        )
                    )
                )
            )

            val engine = AutomationEngine(repository, engineScope)
            val resolved = engine.resolvePendingSettlementManually(won = true, roundSignature = sig)
            // Returns false because outcome was already applied in progression, yet MUST reconcile the DB row!
            assertFalse(resolved)
            val reconciledRow = repository.findRoundByRoundId("R-90")
            assertNotNull(reconciledRow)
            assertEquals(true, reconciledRow?.won)
            assertEquals(20.0, reconciledRow!!.profitDelta, 0.001)
            val summary = repository.getDailyOutcomeSummary(now)
            assertEquals(1, summary.confirmedWins)
            assertEquals(0, summary.pendingOrUnverifiedCount)
        } finally {
            engineScope.cancel()
        }
    }

    // 6. Unverified observations do not overwrite confirmed results
    @Test
    fun t06_unverifiedObservationsDoNotOverwriteConfirmedResults() = runBlocking {
        val now = System.currentTimeMillis()
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "UNV-GUARD-1", timestampMs = now, crashMultiplier = 2.4, stakePlaced = 20.0, won = true, profitDelta = 20.0)
        )
        val attempt = repository.recordRoundWithStatus(
            RoundRecord(roundId = "UNV-GUARD-1", timestampMs = now + 500, crashMultiplier = 2.4, stakePlaced = 20.0, won = null, profitDelta = 0.0)
        )
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, attempt.status)
        val row = repository.findRoundByRoundId("UNV-GUARD-1")
        assertEquals(true, row?.won)
        assertEquals(20.0, row!!.profitDelta, 0.001)
    }

    // 7. Today's records survive app restart (file-backed Room DB closed & reopened + fresh repository)
    @Test
    fun t07_todaysRecordsAndRoundMappingSurviveAppRestart() = runBlocking {
        val dbFile = File(context.cacheDir, "restart_winloss_${System.nanoTime()}.db")
        try {
            val now = System.currentTimeMillis()
            val db1 = Room.databaseBuilder(context, BetManagerDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            val repo1 = BetManagerRepository(context, db1.betManagerDao())
            repo1.saveMappedRoundId("RESTART_SIG_1", "R-101")
            repo1.recordRoundWithStatus(
                RoundRecord(roundId = "R-101", timestampMs = now, crashMultiplier = 3.2, stakePlaced = 20.0, won = true, profitDelta = 44.0)
            )
            repo1.recordRoundWithStatus(
                RoundRecord(roundId = "R-102", timestampMs = now + 1_000L, crashMultiplier = 1.1, stakePlaced = 20.0, won = false, profitDelta = -20.0)
            )
            repo1.saveLastVerifiedGameBalance(1024.0, observedAtMs = now + 1_000L)
            db1.close()

            // Simulate fresh app process restart with new DB & repository instances
            val db2 = Room.databaseBuilder(context, BetManagerDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            val repo2 = BetManagerRepository(context, db2.betManagerDao())
            val summary = repo2.getDailyOutcomeSummary(now)
            assertEquals(1, summary.confirmedWins)
            assertEquals(1, summary.confirmedLosses)
            assertEquals(24.0, summary.confirmedProfit, 0.001)
            assertEquals("R-101", repo2.getMappedRoundId("RESTART_SIG_1"))
            assertEquals(1024.0, repo2.getLastVerifiedGameBalance()!!, 0.001)
            db2.close()
        } finally {
            dbFile.delete()
        }
    }

    // 8. Dashboard (ViewModel) and database totals remain consistent
    @Test
    fun t08_dashboardAndDatabaseTotalsRemainConsistent() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val singletonDb = BetManagerDatabase.getInstance(app)
        val singletonDao = singletonDb.betManagerDao()
        singletonDao.clearRounds()
        singletonDao.clearLogs()

        val vm = BetManagerViewModel(app)
        val j1 = launch(Dispatchers.Unconfined) { vm.todayProfit.collect {} }
        val j2 = launch(Dispatchers.Unconfined) { vm.dailyOutcomeSummary.collect {} }
        val j3 = launch(Dispatchers.Unconfined) { vm.lastFiveResults.collect {} }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val now = System.currentTimeMillis()
            vm.repository.recordRound(RoundRecord(roundId = "DASH-1", timestampMs = now, crashMultiplier = 2.5, stakePlaced = 20.0, won = true, profitDelta = 30.0))
            vm.repository.recordRound(RoundRecord(roundId = "DASH-2", timestampMs = now + 100, crashMultiplier = 1.2, stakePlaced = 15.0, won = false, profitDelta = -15.0))
            vm.repository.recordRound(RoundRecord(roundId = "DASH-3", timestampMs = now + 200, crashMultiplier = 4.0, stakePlaced = 10.0, won = true, profitDelta = 30.0))
            vm.repository.recordRound(RoundRecord(roundId = "DASH-PEND", timestampMs = now + 300, crashMultiplier = 0.0, stakePlaced = 10.0, won = null, profitDelta = 0.0))
            vm.refreshDayRollover()

            val dbProfit = vm.repository.getTodayProfit(now)
            val dbSummary = vm.repository.getDailyOutcomeSummary(now)

            val vmProfit = awaitVmState("vm.todayProfit == 45.0", predicate = { vm.todayProfit.value == 45.0 }, read = { vm.todayProfit.value })
            val vmSummary = awaitVmState(
                "vm.dailyOutcomeSummary matches DB",
                predicate = {
                    val s = vm.dailyOutcomeSummary.value
                    s.confirmedWins == 2 && s.confirmedLosses == 1 && s.pendingOrUnverifiedCount == 1
                },
                read = { vm.dailyOutcomeSummary.value }
            )
            val vmLastFive = awaitVmState("vm.lastFiveResults size == 3", predicate = { vm.lastFiveResults.value.size == 3 }, read = { vm.lastFiveResults.value })

            assertEquals(dbProfit, vmProfit, 0.001)
            assertEquals(dbSummary.confirmedWins, vmSummary.confirmedWins)
            assertEquals(dbSummary.confirmedLosses, vmSummary.confirmedLosses)
            assertEquals(dbSummary.confirmedProfit, vmSummary.confirmedProfit, 0.001)
            assertEquals(dbSummary.pendingOrUnverifiedCount, vmSummary.pendingOrUnverifiedCount)
            assertTrue("Last 5 must contain only confirmed bets", vmLastFive.all { it.won != null })
        } finally {
            j1.cancel()
            j2.cancel()
            j3.cancel()
        }
    }

    // 9. Concurrent updates do not erase valid records
    @Test
    fun t09_concurrentUpdatesDoNotEraseValidRecords() = runBlocking {
        val now = System.currentTimeMillis()
        coroutineScope {
            val jobs = (1..20).map { idx ->
                async(Dispatchers.Default) {
                    val won = idx % 2 == 0
                    val profit = if (won) 10.0 else -10.0
                    repository.recordRoundWithStatus(
                        RoundRecord(
                            roundId = "CONC-$idx",
                            timestampMs = now + idx,
                            crashMultiplier = if (won) 2.2 else 1.2,
                            stakePlaced = 10.0,
                            won = won,
                            profitDelta = profit
                        )
                    )
                    // Duplicate write racing on the same roundId must never erase or double-count
                    repository.recordRoundWithStatus(
                        RoundRecord(
                            roundId = "CONC-$idx",
                            timestampMs = now + idx + 50,
                            crashMultiplier = 1.0,
                            stakePlaced = 10.0,
                            won = null,
                            profitDelta = 0.0
                        )
                    )
                }
            }
            jobs.awaitAll()
        }

        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(10, summary.confirmedWins)
        assertEquals(10, summary.confirmedLosses)
        assertEquals(0, summary.pendingOrUnverifiedCount)
        assertEquals(0.0, summary.confirmedProfit, 0.001)

        // Concurrent config updates to different fields must preserve baseStake atomically
        repository.saveConfig(StrategyConfig(baseStake = 45.0, autoBalanceBaseStakeEnabled = false))
        coroutineScope {
            val cfgJobs = listOf(
                async(Dispatchers.Default) { repository.updateConfig { it.copy(dailyLossLimit = 300.0) } },
                async(Dispatchers.Default) { repository.updateConfig { it.copy(dailyProfitTarget = 600.0) } },
                async(Dispatchers.Default) { repository.updateConfig { it.copy(cashOutTarget = 2.5) } },
                async(Dispatchers.Default) { repository.updateConfig { it.copy(stopAfterLosses = 4) } }
            )
            cfgJobs.awaitAll()
        }
        val finalCfg = repository.getConfig()
        assertEquals(45.0, finalCfg.baseStake, 0.001)
        assertEquals(300.0, finalCfg.dailyLossLimit, 0.001)
        assertEquals(600.0, finalCfg.dailyProfitTarget, 0.001)
        assertEquals(2.5, finalCfg.cashOutTarget, 0.001)
        assertEquals(4, finalCfg.stopAfterLosses)
    }

    // 10. Missing or unreadable balance observations do not create false transactions or destroy valid balance
    @Test
    fun t10_missingOrUnreadableBalanceDoesNotCreateFalseTransactions() = runBlocking {
        val now = System.currentTimeMillis()
        assertTrue(repository.saveLastVerifiedGameBalance(850.0, observedAtMs = now))

        assertFalse(repository.saveLastVerifiedGameBalance(0.0, observedAtMs = now + 100))
        assertFalse(repository.saveLastVerifiedGameBalance(-20.0, observedAtMs = now + 200))
        assertFalse(repository.saveLastVerifiedGameBalance(Double.NaN, observedAtMs = now + 300))
        assertFalse(repository.saveLastVerifiedGameBalance(Double.POSITIVE_INFINITY, observedAtMs = now + 400))
        assertFalse(repository.saveLastVerifiedGameBalance(120.0, observedAtMs = now - 5_000)) // stale timestamp

        assertEquals(850.0, repository.getLastVerifiedGameBalance()!!, 0.001)
        assertEquals(now, repository.getLastVerifiedGameBalanceTimestampMs())

        // Non-finite round metrics must throw rather than polluting DB totals
        var rejectedNanProfit = false
        try {
            repository.recordRoundWithStatus(
                RoundRecord(roundId = "BAD-NAN", timestampMs = now, crashMultiplier = 2.0, stakePlaced = 10.0, won = true, profitDelta = Double.NaN)
            )
        } catch (_: IllegalArgumentException) {
            rejectedNanProfit = true
        }
        assertTrue("Non-finite profitDelta must be rejected", rejectedNanProfit)
        assertNull(repository.findRoundByRoundId("BAD-NAN"))
        assertEquals(0, repository.getDailyOutcomeSummary(now).confirmedWins)
    }

    // Section 10: Explicit 3-way base-stake verification (configured vs. persisted vs. displayed) across restart & session changes
    @Test
    fun s10_baseStakeThreeWayIntegrityAcrossSessionChangesAndRestart() = runBlocking {
        val configuredBase = 35.0
        val app = ApplicationProvider.getApplicationContext<Application>()
        val singletonDb = BetManagerDatabase.getInstance(app)
        val singletonDao = singletonDb.betManagerDao()
        singletonDao.clearRounds()

        val vm1 = BetManagerViewModel(app)
        val cfgJob1 = launch(Dispatchers.Unconfined) { vm1.config.collect {} }
        try {
            shadowOf(Looper.getMainLooper()).idle()

            // 1. Configure baseStake = 35.0 with auto-balance disabled so base value must remain fixed at 35.0
            vm1.repository.saveConfig(
                StrategyConfig(
                    baseStake = configuredBase,
                    afterLoss = AfterLossMode.KEEP,
                    autoBalanceBaseStakeEnabled = false,
                    cashOutTarget = 2.0
                )
            )
            vm1.resetStakeToBase()
            shadowOf(Looper.getMainLooper()).idle()

            // Ordinary session-state changes that must NOT alter stored baseStake
            val now = System.currentTimeMillis()
            vm1.repository.recordRoundWithStatus(
                RoundRecord(roundId = "BASE-W1", timestampMs = now, crashMultiplier = 2.5, stakePlaced = 35.0, won = true, profitDelta = 35.0)
            )
            vm1.repository.recordRoundWithStatus(
                RoundRecord(roundId = "BASE-L1", timestampMs = now + 500, crashMultiplier = 1.1, stakePlaced = 35.0, won = false, profitDelta = -35.0)
            )
            // Failed/invalid balance & calculated-base updates must NOT modify persisted baseStake
            assertFalse(vm1.repository.saveCurrentCalculatedBaseStake(0.0))
            assertFalse(vm1.repository.saveCurrentCalculatedBaseStake(Double.NaN))
            assertFalse(vm1.repository.saveLastVerifiedGameBalance(0.0, observedAtMs = now + 1_000))
            // Invalid config save must preserve stored 35.0 baseStake
            vm1.repository.saveConfig(StrategyConfig(baseStake = Double.NaN, autoBalanceBaseStakeEnabled = false))
            // Save a stale GameSessionSnapshot with a different baseStake value — restart must ignore it for config.baseStake
            vm1.repository.saveGameSessionSnapshot(
                GameSessionSnapshot(
                    sessionActive = true,
                    intentionallyStopped = false,
                    baseStake = 999.0,
                    currentStake = 999.0
                )
            )
            vm1.repository.saveAuthoritativeProgression(currentStake = 35.0, consecutiveLosses = 0, recoveryDeficit = 0.0)

            val persistedBeforeRestart = singletonDao.getConfig()!!.baseStake
            val vmConfigBeforeRestart = awaitVmState(
                "vm1.config.baseStake == 35.0",
                predicate = { vm1.config.value.baseStake == configuredBase },
                read = { vm1.config.value.baseStake }
            )
            val displayedStripBeforeRestart = UiPresentationMapper.buildRecoveryStrip(
                baseStake = vmConfigBeforeRestart,
                nextStake = vm1.engineState.value.currentStake,
                consecutiveLosses = vm1.engineState.value.consecutiveLosses,
                recoveryDeficit = vm1.engineState.value.recoveryDeficit,
                currency = "TSh"
            ).baseText

            assertEquals(configuredBase, persistedBeforeRestart, 0.001)
            assertEquals(configuredBase, vmConfigBeforeRestart, 0.001)
            assertEquals("${StakeCalculator.formatStake(configuredBase)} TSh", displayedStripBeforeRestart)
        } finally {
            cfgJob1.cancel()
        }

        // 2. Simulate restart with fresh BetManagerRepository + AutomationEngine + BetManagerViewModel
        val vm2 = BetManagerViewModel(app)
        val cfgJob2 = launch(Dispatchers.Unconfined) { vm2.config.collect {} }
        val freshScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val freshRepo = BetManagerRepository(app, singletonDao)
            val freshEngine = AutomationEngine(freshRepo, freshScope)

            val persistedAfterRestart = singletonDao.getConfig()!!.baseStake
            val displayedConfigAfterRestart = awaitVmState(
                "vm2.config.baseStake == 35.0",
                predicate = { vm2.config.value.baseStake == configuredBase },
                read = { vm2.config.value.baseStake }
            )
            val displayedEngineStakeAfterRestart = awaitVmState(
                "freshEngine.state.value.currentStake == 35.0",
                predicate = { freshEngine.state.value.currentStake == configuredBase },
                read = { freshEngine.state.value.currentStake }
            )
            val displayedStripAfterRestart = UiPresentationMapper.buildRecoveryStrip(
                baseStake = displayedConfigAfterRestart,
                nextStake = displayedEngineStakeAfterRestart,
                consecutiveLosses = freshEngine.state.value.consecutiveLosses,
                recoveryDeficit = freshEngine.state.value.recoveryDeficit,
                currency = "TSh"
            ).baseText

            // Explicit 3-way comparison: configured vs. persisted vs. displayed
            assertEquals("Persisted DB baseStake must equal configured baseStake", configuredBase, persistedAfterRestart, 0.001)
            assertEquals("Displayed ViewModel config baseStake must equal configured baseStake", configuredBase, displayedConfigAfterRestart, 0.001)
            assertEquals("Displayed engine currentStake (idle, no losses) must equal configured baseStake", configuredBase, displayedEngineStakeAfterRestart, 0.001)
            assertEquals("Displayed UI recovery strip baseText must equal formatted configured baseStake", "${StakeCalculator.formatStake(configuredBase)} TSh", displayedStripAfterRestart)
        } finally {
            freshScope.cancel()
            cfgJob2.cancel()
        }
    }
}
