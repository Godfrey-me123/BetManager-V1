package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.ActiveBetRecord
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetAttemptLedger
import com.example.data.engine.BetTerminalOutcome
import com.example.data.engine.StakeProgressionResult
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * Engine-level regression tests for the betting execution and progression path:
 * a qualified round places a bet at the calculated stake, a confirmed loss doubles the stake that
 * was actually placed, a win resets to base, replayed outcomes are idempotent, and stale locks or a
 * non-qualifying strategy never stop monitoring.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BetExecutionProgressionEngineFreshTest {

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var engineScope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        engineScope.cancel()
        database.close()
    }

    private class FakePlatform(var balance: Double = 1000.0) : DriverPlatform {
        override val ownPackageName: String = "com.example"
        var nowMs: Long = 20_000L
        var stakeText: String = "20.00"
        var phase: GamePhase = GamePhase.BETTING_OPEN
        var hasCancelButton: Boolean = false
        var betTaps: Int = 0
        val recordedStakesAtTap = CopyOnWriteArrayList<String>()

        private fun betBtn() = UiTarget(
            nodeId = "btn_bet",
            bounds = RectBounds(500, 1200, 900, 1360),
            text = "BET $stakeText",
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        private fun cancelBtn() = UiTarget(
            nodeId = "btn_cancel",
            bounds = RectBounds(500, 1200, 900, 1360),
            text = "CANCEL",
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        private fun stakeField() = UiTarget(
            nodeId = "et_stake",
            bounds = RectBounds(100, 1200, 460, 1340),
            text = stakeText,
            isEditable = true,
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        fun currentMap(
            overridePhase: GamePhase = phase,
            overrideBalance: Double? = balance
        ) = ScreenMap(
            timestampMs = nowMs,
            packageName = "com.betpawa.app",
            gameName = "Aviator",
            balance = overrideBalance,
            phase = overridePhase,
            lastCrashMultiplier = 1.20,
            ribbonMultipliers = listOf(1.20, 1.35),
            betButton = if (!hasCancelButton && overridePhase == GamePhase.BETTING_OPEN) betBtn() else null,
            cancelButton = if (hasCancelButton) cancelBtn() else null,
            stakeField = stakeField(),
            usingHandIndex = 1,
            panelCount = 1
        )

        override fun scanScreen(): ScreenMap = currentMap()
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? =
            if (editableOnly || query.contains("stake", ignoreCase = true)) stakeField() else betBtn()
        override fun findFocusedInput(): UiTarget? = stakeField()
        override fun refreshNode(nodeId: String, expectedBounds: RectBounds?, preferredViewId: String?): UiTarget? =
            if (nodeId == "et_stake") stakeField() else betBtn()
        override fun hasImeWindow(): Boolean = false
        override fun performNodeClick(nodeId: String): Boolean {
            if (nodeId == "btn_bet") {
                betTaps++
                recordedStakesAtTap.add(stakeText)
                hasCancelButton = true
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            stakeText = text
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            val bounds = betBtn().bounds
            if (bounds.containsPoint(x, y)) {
                betTaps++
                recordedStakesAtTap.add(stakeText)
                hasCancelButton = true
            }
            return true
        }

        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = nowMs
    }

    private suspend fun setupEngine(
        platform: FakePlatform,
        bettingMode: BettingMode = BettingMode.BET_EVERY_ROUND
    ): AutomationEngine = buildAttachedEngine(platform, bettingMode).first

    private suspend fun buildAttachedEngine(
        platform: FakePlatform,
        bettingMode: BettingMode = BettingMode.BET_EVERY_ROUND
    ): Triple<AutomationEngine, AutoTouchDriver, ScanScheduler> {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 0,
                bettingMode = bettingMode,
                autoBalanceBaseStakeEnabled = false,
                minStake = 1.0,
                maxStake = 2000.0,
                verifyStakeReadBack = true,
                verifyButtonStateBeforeAction = true
            )
        )
        repository.setHandAutoBetEnabled(true)
        repository.saveAuthoritativeProgression(
            currentStake = 20.0,
            consecutiveLosses = 0,
            recoveryDeficit = 0.0
        )
        val driver = AutoTouchDriver(platform)
        val scheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = Dispatchers.Unconfined,
            heartbeatIntervalMs = 60_000L,
            timeProvider = { platform.currentTimeMs() }
        )
        val engine = AutomationEngine(
            repository = repository,
            scope = engineScope,
            elapsedRealtimeProvider = { platform.currentTimeMs() }
        )
        engine.attachAccessibility(driver, scheduler)
        scheduler.stopHeartbeat()
        return Triple(engine, driver, scheduler)
    }

    private suspend fun callApplyOutcome(
        engine: AutomationEngine,
        bet: ActiveBetRecord,
        won: Boolean,
        actualProfit: Double? = null,
        targetMult: Double = 2.0
    ): StakeProgressionResult = suspendCoroutineUninterceptedOrReturn { cont: Continuation<StakeProgressionResult> ->
        val method = AutomationEngine::class.java.getDeclaredMethod(
            "applyOutcome",
            ActiveBetRecord::class.java,
            Boolean::class.javaPrimitiveType,
            Double::class.javaObjectType,
            Double::class.javaPrimitiveType,
            Continuation::class.java
        )
        method.isAccessible = true
        method.invoke(engine, bet, won, actualProfit, targetMult, cont)
    }

    private fun betRecord(roundKey: String, stake: Double, epoch: Long): ActiveBetRecord = ActiveBetRecord(
        roundSignature = roundKey,
        stake = stake,
        targetMultiplier = 2.0,
        strategyName = "Test",
        placedAtMs = 20_000L,
        balanceBeforeBet = 1000.0,
        balanceAfterConfirm = 1000.0 - stake,
        latestObservedBalance = 1000.0 - stake,
        balanceDeductedConfirmed = true,
        roundEpochId = epoch,
        baseStakeAtBet = 20.0,
        afterLossModeAtBet = AfterLossMode.DOUBLE,
        stopAfterLossesAtBet = 0,
        progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
    )

    @Test
    fun qualifiedRound_placesBetWithCalculatedBaseStake() = runBlocking {
        val platform = FakePlatform()
        val engine = setupEngine(platform)
        engine.start()

        platform.nowMs = 21_000L
        val startedAtNs = System.nanoTime()
        engine.handleScreenEvent(platform.currentMap())
        val qualifiedToTapMs = (System.nanoTime() - startedAtNs) / 1_000_000L
        println("[v0] QUALIFIED → BET wall clock = ${qualifiedToTapMs}ms")
        assertTrue(
            "QUALIFIED → CALCULATE → EDIT → VERIFY → BET must stay under 4s, was ${qualifiedToTapMs}ms",
            qualifiedToTapMs < 4_000L
        )

        assertTrue("Expected a BET tap for a qualified round", platform.betTaps >= 1)
        assertEquals("20.00", platform.recordedStakesAtTap.first())
        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals(20.0, auth.currentStake, 0.001)

        val timings = engine.lastBetExecutionTimings
        if (timings != null) {
            assertTrue(
                "Staged QUALIFIED → BET timing must stay under 4s, was ${timings.qualificationToTapTotalMs}ms",
                timings.qualificationToTapTotalMs < 4_000L
            )
        }
        engine.stop()
    }

    @Test
    fun confirmedLoss_doublesTheActuallyPlacedStake_andPersists() = runBlocking {
        val platform = FakePlatform()
        val engine = setupEngine(platform)

        val placed = betRecord("round-loss-1", stake = 100.0, epoch = 1L)
        val result = callApplyOutcome(engine, placed, won = false, actualProfit = -100.0)

        assertEquals(200.0, result.nextStake, 0.001)
        assertEquals(1, result.consecutiveLosses)
        val persisted = repository.getAuthoritativeProgression(20.0)
        assertEquals("Repository must agree with the in-memory progression", 200.0, persisted.currentStake, 0.001)
        assertEquals(1, persisted.consecutiveLosses)
        assertEquals(200.0, engine.state.value.currentStake, 0.001)
    }

    @Test
    fun secondConfirmedLoss_doublesAgain_thenWinResetsToBase() = runBlocking {
        val platform = FakePlatform()
        val engine = setupEngine(platform)

        val firstLoss = callApplyOutcome(engine, betRecord("round-loss-1", 100.0, 1L), won = false)
        assertEquals(200.0, firstLoss.nextStake, 0.001)

        val secondLoss = callApplyOutcome(engine, betRecord("round-loss-2", 200.0, 2L), won = false)
        assertEquals(400.0, secondLoss.nextStake, 0.001)
        assertEquals(2, secondLoss.consecutiveLosses)

        val win = callApplyOutcome(engine, betRecord("round-win-3", 400.0, 3L), won = true, actualProfit = 400.0)
        assertEquals(20.0, win.nextStake, 0.001)
        assertEquals(0, win.consecutiveLosses)

        val persisted = repository.getAuthoritativeProgression(20.0)
        assertEquals(20.0, persisted.currentStake, 0.001)
        assertEquals(0, persisted.consecutiveLosses)
        assertEquals(0.0, persisted.recoveryDeficit, 0.001)
    }

    @Test
    fun replayedOutcome_doesNotDoubleTwice() = runBlocking {
        val platform = FakePlatform()
        val engine = setupEngine(platform)

        val placed = betRecord("round-loss-1", 100.0, 1L)
        val first = callApplyOutcome(engine, placed, won = false)
        assertEquals(200.0, first.nextStake, 0.001)

        val replay = callApplyOutcome(engine, placed, won = false)
        assertFalse("A replayed result must not apply progression again", replay.wasApplied)
        assertEquals(200.0, replay.nextStake, 0.001)
        assertEquals(200.0, repository.getAuthoritativeProgression(20.0).currentStake, 0.001)
    }

    @Test
    fun staleBetActionLocks_areClearedAndDoNotBlockNewRound() = runBlocking {
        val platform = FakePlatform()
        val engine = setupEngine(platform)
        engine.start()

        // Ghost locks from an old, abandoned attempt (no callback ever arrived).
        engine.markBetActionLocksForTest(pending = true, queued = true, sinceMs = 1_000L)
        assertTrue(engine.hasStaleBetActionLockFlag())

        platform.nowMs = 60_000L
        engine.handleScreenEvent(platform.currentMap())

        assertFalse("Stale in-flight flags must not survive a scan", engine.hasStaleBetActionLockFlag())
        assertTrue("A new round must be able to bet", platform.betTaps >= 1)
        engine.stop()
    }

    @Test
    fun noQualifyingStrategy_keepsMonitoringWithoutBetting() = runBlocking {
        val platform = FakePlatform()
        val engine = setupEngine(platform, bettingMode = BettingMode.USE_STRATEGY_RULES)
        engine.start()

        repeat(4) { index ->
            platform.nowMs = 21_000L + index * 1_000L
            engine.handleScreenEvent(platform.currentMap())
        }

        assertEquals("No strategy qualified, so no bet may be placed", 0, platform.betTaps)
        assertTrue("Monitoring must continue", engine.state.value.isRunning)
        assertFalse(engine.hasStaleBetActionLockFlag())
        engine.stop()
    }

    @Test
    fun leavingAndReturningToTheGame_resumesBettingWithoutManualRestart() = runBlocking {
        val platform = FakePlatform()
        val (engine, driver, _) = buildAttachedEngine(platform)
        engine.start()
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        assertTrue(engine.state.value.isRunning)

        // User closes the game / leaves the app: automation pauses but keeps its intent.
        engine.detachAccessibility()
        assertFalse(engine.state.value.isRunning)

        // Coming back re-attaches accessibility and must resume monitoring on its own.
        val scheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = Dispatchers.Unconfined,
            heartbeatIntervalMs = 60_000L,
            timeProvider = { platform.currentTimeMs() }
        )
        engine.attachAccessibility(driver, scheduler)
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "reconnectResumeJob")?.join()
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        scheduler.stopHeartbeat()
        assertTrue("Monitoring must resume without a manual restart", engine.state.value.isRunning)

        platform.nowMs = 25_000L
        engine.handleScreenEvent(platform.currentMap())
        assertTrue("Betting must resume after returning to the game", platform.betTaps >= 1)
        engine.stop()
    }

    @Test
    fun boundedResolution_leavesEngineAbleToBetTheNextRound() = runBlocking {
        val ledger = BetAttemptLedger()
        val opened = ledger.beginAttempt(
            roundKey = "round-1",
            roundEpochId = 1L,
            gameId = "com.betpawa.app",
            stakeWanted = 20.0,
            stakePlacedActual = 20.0,
            nowMs = 1_000L,
            resolutionWindowMs = 5_000L
        )
        assertNotNull(opened)

        val turnedIntoNoBet = ledger.sweepExpired(nowMs = 10_000L)
        assertEquals(1, turnedIntoNoBet.size)
        assertEquals(BetTerminalOutcome.NO_BET, turnedIntoNoBet.first().outcome)

        val next = ledger.beginAttempt(
            roundKey = "round-2",
            roundEpochId = 2L,
            gameId = "com.betpawa.app",
            stakeWanted = 20.0,
            stakePlacedActual = 20.0,
            nowMs = 10_500L
        )
        assertNotNull("A new round must be bettable after bounded resolution", next)
    }

    @Test
    fun engineLocksReleaseWhenAttemptWindowElapses() = runBlocking {
        val platform = FakePlatform()
        val engine = setupEngine(platform)
        engine.start()

        ReflectionHelpers.setField(engine, "activeBet", betRecord("round-stuck", 20.0, 1L))
        val ledger = ReflectionHelpers.getField<BetAttemptLedger>(engine, "betAttemptLedger")
        ledger.beginAttempt(
            roundKey = "round-stuck",
            roundEpochId = 1L,
            gameId = "com.betpawa.app",
            stakeWanted = 20.0,
            stakePlacedActual = 20.0,
            nowMs = 20_000L,
            resolutionWindowMs = 1_000L
        )

        platform.nowMs = 40_000L
        engine.handleScreenEvent(platform.currentMap())

        // The stuck attempt is resolved as NO_BET and the engine is free to bet the new round.
        assertTrue("An expired attempt must not keep the engine blocked", platform.betTaps >= 1)
        assertEquals(20.0, repository.getAuthoritativeProgression(20.0).currentStake, 0.001)
        assertEquals(0, repository.getAuthoritativeProgression(20.0).consecutiveLosses)
        engine.stop()
    }
}
