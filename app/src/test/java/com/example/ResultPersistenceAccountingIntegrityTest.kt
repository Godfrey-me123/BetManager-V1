package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.StakeCalculator
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.local.RoundWriteStatus
import com.example.data.model.AfterLossMode
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.ui.BetManagerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
 * Persistence / accounting regression coverage for the win-loss record, balance observation and
 * base-stake integrity fixes:
 * - confirmed results survive later pending/unverified/conflicting writes
 * - pending -> confirmed promotion keeps the round's original event day
 * - observation-only rows are upgraded once the placed stake is proven
 * - duplicate callbacks never double count
 * - invalid/missing balance observations never fabricate a balance
 * - base-stake edit keeps configured / persisted / displayed values identical
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResultPersistenceAccountingIntegrityTest {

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

    private suspend fun awaitVmState(
        description: String,
        timeoutMs: Long = 5_000L,
        predicate: suspend () -> Boolean,
        read: () -> Unit
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(20L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for $description", predicate())
    }

    // Confirmed win stays recorded after later unverified / NO BET / conflicting loss callbacks.
    @Test
    fun confirmedWinSurvivesLaterUnverifiedNoBetAndConflictingWrites() = runBlocking {
        val now = System.currentTimeMillis()
        val inserted = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "PERSIST-W-1",
                timestampMs = now,
                crashMultiplier = 2.6,
                stakePlaced = 25.0,
                targetMultiplier = 2.0,
                won = true,
                profitDelta = 25.0,
                strategyName = "Strategy 1",
                siteName = "BetPawa"
            )
        )
        assertEquals(RoundWriteStatus.INSERTED, inserted.status)

        val pendingAgain = repository.recordRoundWithStatus(
            RoundRecord(roundId = "PERSIST-W-1", timestampMs = now + 1000, crashMultiplier = 2.6, stakePlaced = 25.0, won = null, profitDelta = 0.0)
        )
        val noBetAgain = repository.recordRoundWithStatus(
            RoundRecord(roundId = "PERSIST-W-1", timestampMs = now + 2000, crashMultiplier = 2.6, stakePlaced = null, won = null, profitDelta = 0.0, strategyName = "NO BET")
        )
        val lossAttempt = repository.recordRoundWithStatus(
            RoundRecord(roundId = "PERSIST-W-1", timestampMs = now + 3000, crashMultiplier = 1.05, stakePlaced = 25.0, won = false, profitDelta = -25.0)
        )
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, pendingAgain.status)
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, noBetAgain.status)
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, lossAttempt.status)

        val stored = repository.findRoundByRoundId("PERSIST-W-1")
        assertNotNull(stored)
        assertEquals(true, stored?.won)
        assertEquals(25.0, stored!!.profitDelta, 0.001)
        assertEquals(now, stored.timestampMs)
        assertEquals(2.6, stored.crashMultiplier, 0.001)

        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(1, summary.confirmedWins)
        assertEquals(0, summary.confirmedLosses)
        assertEquals(0, summary.pendingOrUnverifiedCount)
        assertEquals(25.0, summary.confirmedProfit, 0.001)
    }

    // Confirmed loss stays recorded after later unverified / conflicting win callbacks.
    @Test
    fun confirmedLossSurvivesLaterUnverifiedAndConflictingWrites() = runBlocking {
        val now = System.currentTimeMillis()
        repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "PERSIST-L-1",
                timestampMs = now,
                crashMultiplier = 1.12,
                stakePlaced = 40.0,
                targetMultiplier = 2.0,
                won = false,
                profitDelta = -40.0
            )
        )
        val pendingAgain = repository.recordRoundWithStatus(
            RoundRecord(roundId = "PERSIST-L-1", timestampMs = now + 1000, crashMultiplier = 1.12, stakePlaced = 40.0, won = null, profitDelta = 0.0)
        )
        val winAttempt = repository.recordRoundWithStatus(
            RoundRecord(roundId = "PERSIST-L-1", timestampMs = now + 2000, crashMultiplier = 8.0, stakePlaced = 40.0, won = true, profitDelta = 280.0)
        )
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, pendingAgain.status)
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, winAttempt.status)

        val stored = repository.findRoundByRoundId("PERSIST-L-1")
        assertEquals(false, stored?.won)
        assertEquals(-40.0, stored!!.profitDelta, 0.001)

        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(0, summary.confirmedWins)
        assertEquals(1, summary.confirmedLosses)
        assertEquals(-40.0, summary.confirmedProfit, 0.001)
    }

    // A pending result confirmed after midnight stays in the day the round actually happened.
    @Test
    fun promotionKeepsOriginalEventTimestampAcrossMidnight() = runBlocking {
        val now = System.currentTimeMillis()
        val (_, dayEndMs) = repository.dayBoundsMs(now)
        val placedAtMs = dayEndMs - 60_000L
        val confirmedAtMs = dayEndMs + 60_000L

        repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "MIDNIGHT-1",
                timestampMs = placedAtMs,
                crashMultiplier = 2.4,
                stakePlaced = 20.0,
                targetMultiplier = 2.0,
                won = null,
                profitDelta = 0.0,
                strategyName = "Pending Bet"
            )
        )
        assertEquals(1, repository.getDailyOutcomeSummary(placedAtMs).pendingOrUnverifiedCount)

        val promoted = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "MIDNIGHT-1",
                timestampMs = confirmedAtMs,
                crashMultiplier = 2.4,
                stakePlaced = 20.0,
                targetMultiplier = 2.0,
                won = true,
                profitDelta = 20.0,
                strategyName = "Strategy 1"
            )
        )
        assertEquals(RoundWriteStatus.PROMOTED_TO_CONFIRMED, promoted.status)

        val stored = repository.findRoundByRoundId("MIDNIGHT-1")
        assertEquals("Original event timestamp must be preserved on promotion", placedAtMs, stored?.timestampMs)

        val placedDaySummary = repository.getDailyOutcomeSummary(placedAtMs)
        assertEquals(1, placedDaySummary.confirmedWins)
        assertEquals(0, placedDaySummary.pendingOrUnverifiedCount)
        assertEquals(20.0, placedDaySummary.confirmedProfit, 0.001)

        val confirmedDaySummary = repository.getDailyOutcomeSummary(confirmedAtMs)
        assertEquals(0, confirmedDaySummary.confirmedWins)
        assertEquals(0, confirmedDaySummary.pendingOrUnverifiedCount)
        assertEquals(0.0, confirmedDaySummary.confirmedProfit, 0.001)
    }

    // An observation-only row is upgraded when the placed stake is proven later, so a real placed
    // bet can never stay hidden inside the observation-only bucket.
    @Test
    fun observationRowIsUpgradedWhenPlacedStakeIsLaterProven() = runBlocking {
        val now = System.currentTimeMillis()
        repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "UPGRADE-1",
                timestampMs = now,
                crashMultiplier = 2.1,
                stakePlaced = null,
                targetMultiplier = 2.0,
                won = null,
                profitDelta = 0.0,
                strategyName = "Bet"
            )
        )
        assertEquals(1, repository.getDailyOutcomeSummary(now).observationOnlyCount)

        val upgraded = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = "UPGRADE-1",
                timestampMs = now + 5_000L,
                crashMultiplier = 2.1,
                stakePlaced = 30.0,
                targetMultiplier = 2.0,
                won = null,
                profitDelta = 0.0,
                strategyName = "Bet"
            )
        )
        assertEquals(RoundWriteStatus.PROMOTED_UNVERIFIED_DETAILS, upgraded.status)

        val stored = repository.findRoundByRoundId("UPGRADE-1")
        assertEquals(30.0, stored?.stakePlaced!!, 0.001)
        assertEquals(now, stored.timestampMs)
        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(0, summary.observationOnlyCount)
        assertEquals(1, summary.pendingOrUnverifiedCount)
    }

    // Concurrent duplicate confirmed callbacks never create duplicate transactions.
    @Test
    fun concurrentDuplicateConfirmedCallbacksDoNotDoubleCount() = runBlocking {
        val now = System.currentTimeMillis()
        coroutineScope {
            (1..12).map {
                async(Dispatchers.Default) {
                    repository.recordRoundWithStatus(
                        RoundRecord(
                            roundId = "DUP-RACE-1",
                            timestampMs = now,
                            crashMultiplier = 3.0,
                            stakePlaced = 20.0,
                            targetMultiplier = 2.0,
                            won = true,
                            profitDelta = 40.0
                        )
                    )
                }
            }.awaitAll()
        }
        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(1, summary.confirmedWins)
        assertEquals(40.0, summary.confirmedProfit, 0.001)
    }

    // Unverified observations never overwrite a confirmed result.
    @Test
    fun unverifiedObservationNeverOverwritesConfirmedResult() = runBlocking {
        val now = System.currentTimeMillis()
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "UNVERIFIED-1", timestampMs = now, crashMultiplier = 2.2, stakePlaced = 15.0, won = true, profitDelta = 18.0)
        )
        val attempt = repository.recordRoundWithStatus(
            RoundRecord(roundId = "UNVERIFIED-1", timestampMs = now + 500, crashMultiplier = 2.2, stakePlaced = 15.0, won = null, profitDelta = 0.0)
        )
        assertEquals(RoundWriteStatus.DUPLICATE_CONFIRMED_SKIPPED, attempt.status)
        assertEquals(true, repository.findRoundByRoundId("UNVERIFIED-1")?.won)
        assertEquals(18.0, repository.findRoundByRoundId("UNVERIFIED-1")!!.profitDelta, 0.001)
    }

    // Missing / unreadable balance observations create no transaction and never erase the recorded balance.
    @Test
    fun invalidBalanceObservationDoesNotCreateFalseTransactionOrEraseBalance() = runBlocking {
        val now = System.currentTimeMillis()
        assertTrue(repository.saveLastVerifiedGameBalance(700.0, observedAtMs = now))
        assertFalse(repository.saveLastVerifiedGameBalance(0.0, observedAtMs = now + 10))
        assertFalse(repository.saveLastVerifiedGameBalance(-5.0, observedAtMs = now + 20))
        assertFalse(repository.saveLastVerifiedGameBalance(Double.NaN, observedAtMs = now + 30))
        assertFalse(repository.saveLastVerifiedGameBalance(650.0, observedAtMs = now - 1_000))

        assertEquals(700.0, repository.getLastVerifiedGameBalance()!!, 0.001)
        assertEquals(now, repository.getLastVerifiedGameBalanceTimestampMs())
        val summary = repository.getDailyOutcomeSummary(now)
        assertEquals(0, summary.confirmedWins)
        assertEquals(0, summary.confirmedLosses)
        assertEquals(0.0, summary.confirmedProfit, 0.001)
        assertEquals(0.0, repository.getTodayProfit(now), 0.001)
    }

    // A timestamp-less observation is stamped with a real observation time so it can never be
    // mistaken for "no time" and bypass the monotonic guard.
    @Test
    fun balanceObservationWithoutTimestampGetsRealStamp() = runBlocking {
        assertTrue(repository.saveLastVerifiedGameBalance(410.0))
        assertEquals(410.0, repository.getLastVerifiedGameBalance()!!, 0.001)
        assertTrue(repository.getLastVerifiedGameBalanceTimestampMs() > 0L)
    }

    // Resetting the session must not invent a verified balance from the configured starting value.
    @Test
    fun sessionBalanceResetDoesNotFabricateVerifiedBalance() = runBlocking {
        val now = System.currentTimeMillis()
        assertTrue(repository.saveLastVerifiedGameBalance(1234.5, observedAtMs = now))
        repository.resetTrackedSessionBalanceToStarting(5000.0)

        assertNull("Configured starting balance must never be stored as a verified observation", repository.getLastVerifiedGameBalance())
        assertEquals(0L, repository.getLastVerifiedGameBalanceTimestampMs())
        assertEquals(5000.0, repository.getLastAcceptedBalanceReference()!!, 0.001)
    }

    // Today's persisted records and totals survive closing and reopening the database.
    @Test
    fun todaysRecordsSurviveDatabaseReopen() = runBlocking {
        val dbFile = File(context.cacheDir, "persist_reopen_${System.nanoTime()}.db")
        try {
            val now = System.currentTimeMillis()
            val db1 = Room.databaseBuilder(context, BetManagerDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            val repo1 = BetManagerRepository(context, db1.betManagerDao())
            repo1.recordRoundWithStatus(
                RoundRecord(roundId = "REOPEN-W", timestampMs = now, crashMultiplier = 2.7, stakePlaced = 20.0, won = true, profitDelta = 34.0)
            )
            repo1.recordRoundWithStatus(
                RoundRecord(roundId = "REOPEN-L", timestampMs = now + 1_000L, crashMultiplier = 1.2, stakePlaced = 20.0, won = false, profitDelta = -20.0)
            )
            repo1.recordRoundWithStatus(
                RoundRecord(roundId = "REOPEN-P", timestampMs = now + 2_000L, crashMultiplier = 1.9, stakePlaced = 20.0, won = null, profitDelta = 0.0)
            )
            db1.close()

            val db2 = Room.databaseBuilder(context, BetManagerDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            val repo2 = BetManagerRepository(context, db2.betManagerDao())
            val summary = repo2.getDailyOutcomeSummary(now)
            assertEquals(1, summary.confirmedWins)
            assertEquals(1, summary.confirmedLosses)
            assertEquals(1, summary.pendingOrUnverifiedCount)
            assertEquals(14.0, summary.confirmedProfit, 0.001)
            assertEquals(14.0, repo2.getTodayProfit(now), 0.001)
            db2.close()
        } finally {
            dbFile.delete()
        }
    }

    // Session cleanup must keep every settled result, including previous days, and today's pending bets.
    @Test
    fun sessionCleanupPreservesSettledHistoryAndTodaysPendingBets() = runBlocking {
        val now = System.currentTimeMillis()
        val (dayStartMs, _) = repository.dayBoundsMs(now)
        val yesterdayMs = dayStartMs - 3_600_000L

        repository.recordRoundWithStatus(
            RoundRecord(roundId = "CLEAN-YESTERDAY", timestampMs = yesterdayMs, crashMultiplier = 2.2, stakePlaced = 10.0, won = true, profitDelta = 12.0)
        )
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "CLEAN-TODAY", timestampMs = now, crashMultiplier = 1.3, stakePlaced = 10.0, won = false, profitDelta = -10.0)
        )
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "CLEAN-PENDING", timestampMs = now + 100L, crashMultiplier = 1.8, stakePlaced = 10.0, won = null, profitDelta = 0.0)
        )
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "CLEAN-OBS", timestampMs = now + 200L, crashMultiplier = 3.3)
        )

        repository.clearRecordedGameData()

        val remaining = db.betManagerDao().getRecentRoundsOnce().map { it.roundId }.toSet()
        assertTrue("Settled result from a previous day must be preserved", "CLEAN-YESTERDAY" in remaining)
        assertTrue("Today's settled loss must be preserved", "CLEAN-TODAY" in remaining)
        assertTrue("Today's pending placed bet must be preserved", "CLEAN-PENDING" in remaining)
        assertFalse("Observation-only round must be cleared", "CLEAN-OBS" in remaining)

        val yesterdaySummary = repository.getDailyOutcomeSummary(yesterdayMs)
        assertEquals(1, yesterdaySummary.confirmedWins)
        assertEquals(12.0, yesterdaySummary.confirmedProfit, 0.001)
    }

    // Today's totals ignore yesterday's settled rounds and pending/unverified rows.
    @Test
    fun dailyTotalsRespectDayBoundaryAndSeparatePendingOutcomes() = runBlocking {
        val now = System.currentTimeMillis()
        val (dayStartMs, _) = repository.dayBoundsMs(now)
        val yesterdayMs = dayStartMs - 3_600_000L

        repository.recordRoundWithStatus(
            RoundRecord(roundId = "BOUND-Y", timestampMs = yesterdayMs, crashMultiplier = 3.0, stakePlaced = 10.0, won = true, profitDelta = 20.0)
        )
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "BOUND-T-W", timestampMs = now, crashMultiplier = 2.5, stakePlaced = 10.0, won = true, profitDelta = 15.0)
        )
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "BOUND-T-L", timestampMs = now + 100L, crashMultiplier = 1.1, stakePlaced = 10.0, won = false, profitDelta = -10.0)
        )
        repository.recordRoundWithStatus(
            RoundRecord(roundId = "BOUND-T-P", timestampMs = now + 200L, crashMultiplier = 1.6, stakePlaced = 10.0, won = null, profitDelta = 0.0)
        )

        val todaySummary = repository.getDailyOutcomeSummary(now)
        assertEquals(1, todaySummary.confirmedWins)
        assertEquals(1, todaySummary.confirmedLosses)
        assertEquals(1, todaySummary.pendingOrUnverifiedCount)
        assertEquals(5.0, todaySummary.confirmedProfit, 0.001)
        assertEquals(5.0, repository.getTodayProfit(now), 0.001)

        val yesterdaySummary = repository.getDailyOutcomeSummary(yesterdayMs)
        assertEquals(1, yesterdaySummary.confirmedWins)
        assertEquals(20.0, yesterdaySummary.confirmedProfit, 0.001)
    }

    // Editing the configured base stake must keep configured, persisted and displayed base identical,
    // even while auto-balance is enabled and a previously calculated base exists.
    @Test
    fun baseStakeEditAlignsConfiguredPersistedAndDisplayedValues() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val singletonDao = BetManagerDatabase.getInstance(app).betManagerDao()
        singletonDao.clearRounds()
        singletonDao.clearLogs()

        val vm = BetManagerViewModel(app)
        val configJob = launch(Dispatchers.Unconfined) { vm.config.collect {} }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            vm.repository.saveConfig(
                StrategyConfig(
                    baseStake = 30.0,
                    afterLoss = AfterLossMode.KEEP,
                    autoBalanceBaseStakeEnabled = true,
                    startingBalance = 5000.0,
                    baseStakePercentage = 3.0,
                    cashOutTarget = 2.0
                )
            )
            awaitVmState(
                description = "saved configuration visible to the UI",
                predicate = {
                    vm.config.value.baseStake == 30.0 && vm.config.value.baseStakePercentage == 3.0
                },
                read = {}
            )
            // A previously calculated base exists (3% of 5000 = 150) which shadows the configured 30.
            vm.repository.saveCurrentCalculatedBaseStake(150.0)
            assertTrue(StakeCalculator.formatStake(150.0) != StakeCalculator.formatStake(30.0))

            // User edits the configured base stake through the settings save path.
            vm.saveStrategyConfig(vm.config.value.copy(baseStake = 42.0))
            awaitVmState(
                description = "configured base 42 persisted with aligned calculated base",
                predicate = {
                    vm.config.value.baseStake == 42.0 &&
                        vm.repository.getCurrentCalculatedBaseStake() == 42.0
                },
                read = {}
            )

            awaitVmState(
                description = "engine displayed base aligned with configured base",
                predicate = { vm.engineState.value.effectiveBaseStake == 42.0 },
                read = {}
            )

            val persistedConfigBase = singletonDao.getConfig()!!.baseStake
            val persistedCalculatedBase = vm.repository.getCurrentCalculatedBaseStake()!!
            val displayedConfigBase = vm.config.value.baseStake
            val displayedEffectiveBase = vm.engineState.value.effectiveBaseStake

            assertEquals("Persisted DB base stake must equal configured base", 42.0, persistedConfigBase, 0.001)
            assertEquals("Persisted calculated base must equal configured base", 42.0, persistedCalculatedBase, 0.001)
            assertEquals("Displayed config base must equal configured base", 42.0, displayedConfigBase, 0.001)
            assertEquals("Displayed engine base must equal configured base", 42.0, displayedEffectiveBase, 0.001)
        } finally {
            configJob.cancel()
            singletonDao.clearRounds()
            singletonDao.clearLogs()
        }
    }
}
