package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.ActiveBetRecord
import com.example.data.engine.AutomationEngine
import com.example.data.engine.StakeProgressionResult
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.LogCategory
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyRule
import com.example.data.model.StrategyRuleType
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Fresh Robolectric tests verifying AutomationEngine settlement, DOUBLE progression,
 * delayed crash chip handling, rounded balance deduction tolerance, skip logging,
 * unverified PENDING safety, and intentionallyStopped ownership.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LossSettlementAndSkipFreshTest {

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

    private class FakeEnginePlatform(
        var balance: Double = 1000.0
    ) : DriverPlatform {
        override val ownPackageName: String = "com.example"
        var nowMs: Long = 20_000L
        var stakeText: String = "20.00"
        var betPhase: GamePhase = GamePhase.BETTING_OPEN
        var ribbon: List<Double> = listOf(1.20, 1.30)
        var lastCrash: Double? = 1.20
        var hasCancelButton: Boolean = false
        var hasCashOutButton: Boolean = false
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

        private fun cashOutBtn() = UiTarget(
            nodeId = "btn_cashout",
            bounds = RectBounds(500, 1200, 900, 1360),
            text = "CASH OUT",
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
            overridePkg: String = "com.betpawa.app",
            overridePhase: GamePhase = betPhase,
            overrideBalance: Double? = balance,
            overrideRibbon: List<Double> = ribbon,
            overrideLastCrash: Double? = lastCrash,
            overrideCancel: Boolean = hasCancelButton,
            overrideCashOut: Boolean = hasCashOutButton,
            overrideWinBanner: Double? = null,
            overrideCashOutMult: Double? = null
        ) = ScreenMap(
            timestampMs = nowMs,
            packageName = overridePkg,
            gameName = if (overridePkg == "com.betpawa.app") "Aviator" else "",
            balance = overrideBalance,
            phase = overridePhase,
            lastCrashMultiplier = overrideLastCrash,
            ribbonMultipliers = overrideRibbon,
            betButton = if (overridePkg == "com.betpawa.app" && !overrideCancel && !overrideCashOut && overridePhase == GamePhase.BETTING_OPEN) betBtn() else null,
            cancelButton = if (overrideCancel) cancelBtn() else null,
            cashOutButton = if (overrideCashOut) cashOutBtn() else null,
            stakeField = if (overridePkg == "com.betpawa.app") stakeField() else null,
            cashedOutMultiplier = overrideCashOutMult,
            winBannerAmount = overrideWinBanner,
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
            val b = betBtn().bounds
            if (b.containsPoint(x, y)) {
                betTaps++
                recordedStakesAtTap.add(stakeText)
                hasCancelButton = true
            }
            return true
        }
        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = nowMs
    }

    private suspend fun setupEngine(platform: FakeEnginePlatform, autostart: Boolean = false): Pair<AutomationEngine, ScanScheduler> {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                autoBalanceBaseStakeEnabled = false,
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
        if (autostart) {
            engine.start()
        }
        scheduler.stopHeartbeat()
        return engine to scheduler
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

    private suspend fun callRecordCurrentCrashAndSettle(
        engine: AutomationEngine,
        crashMult: Double,
        map: ScreenMap
    ): Unit = suspendCoroutineUninterceptedOrReturn { cont: Continuation<Unit> ->
        val cfg = runBlocking { repository.getConfig() }
        val method = AutomationEngine::class.java.getDeclaredMethod(
            "recordCurrentCrashAndSettle",
            Double::class.javaPrimitiveType,
            String::class.java,
            StrategyConfig::class.java,
            ScreenMap::class.java,
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Continuation::class.java
        )
        method.isAccessible = true
        method.invoke(engine, crashMult, map.siteUrl, cfg, map, map.timestampMs, true, cont)
    }

    @Test
    fun applyOutcome_doublesOnConfirmedLoss_skipsDuplicateAndLogsSkipCategory() = runBlocking {
        val platform = FakeEnginePlatform()
        val (engine, _) = setupEngine(platform)

        val bet = ActiveBetRecord(
            roundSignature = "round-loss-1",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            placedAtMs = platform.nowMs,
            roundEpochId = 1L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            stopAfterLossesAtBet = 5,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )

        val first = callApplyOutcome(engine, bet, won = false, actualProfit = -20.0)
        assertEquals(40.0, first.nextStake, 0.001)
        assertEquals(1, first.consecutiveLosses)
        assertEquals(40.0, repository.getAuthoritativeProgression(20.0).currentStake, 0.001)

        // Duplicate application of the exact same roundSignature must NOT double again and must log SKIP.
        val duplicate = callApplyOutcome(engine, bet, won = false, actualProfit = -20.0)
        assertEquals(40.0, duplicate.nextStake, 0.001)
        assertEquals(1, duplicate.consecutiveLosses)
        assertEquals(40.0, repository.getAuthoritativeProgression(20.0).currentStake, 0.001)

        val logs = database.betManagerDao().observeLogs().first()
        assertTrue(
            "Expected LogCategory.SKIP with alreadyApplied reason, got: ${logs.map { "${it.category}:${it.message}:${it.details}" }}",
            logs.any { it.category == LogCategory.SKIP && it.details.contains("alreadyApplied") }
        )

        // Next distinct loss doubles 40 -> 80.
        val bet2 = bet.copy(
            roundSignature = "round-loss-2",
            stake = 40.0,
            roundEpochId = 2L,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )
        val second = callApplyOutcome(engine, bet2, won = false, actualProfit = -40.0)
        assertEquals(80.0, second.nextStake, 0.001)
        assertEquals(2, second.consecutiveLosses)

        // Verified win resets back to base stake 20.0 and 0 losses.
        val bet3 = bet.copy(
            roundSignature = "round-win-3",
            stake = 80.0,
            roundEpochId = 3L,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )
        val win = callApplyOutcome(engine, bet3, won = true, actualProfit = 80.0)
        assertEquals(20.0, win.nextStake, 0.001)
        assertEquals(0, win.consecutiveLosses)
    }

    @Test
    fun roundedBalanceDeduction_withinHalfUnitTolerance_settlesLossAndDoublesStake() = runBlocking {
        val platform = FakeEnginePlatform(balance = 1000.0)
        val (engine, _) = setupEngine(platform)

        // Game displays rounded balance 980.35 (delta = 19.65 vs stake 20.00 -> diff 0.35 <= 0.50 tolerance).
        val pending = ActiveBetRecord(
            roundSignature = "round-rounded-1",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            placedAtMs = 20_000L,
            balanceBeforeBet = 1000.0,
            latestObservedBalance = 980.35,
            roundEpochId = 1L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            stopAfterLossesAtBet = 5,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )
        ReflectionHelpers.setField(engine, "activeBet", pending)
        ReflectionHelpers.setField(engine, "roundEpochCounter", 1L)

        platform.nowMs = 23_000L
        val crashedMap = platform.currentMap(
            overridePhase = GamePhase.CRASHED,
            overrideBalance = 980.35,
            overrideLastCrash = 1.40,
            overrideRibbon = listOf(1.40, 1.20, 1.30)
        )
        callRecordCurrentCrashAndSettle(engine, 1.40, crashedMap)

        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals("Expected rounded deduction within 0.50 to settle LOSS and double 20 -> 40", 40.0, auth.currentStake, 0.001)
        assertEquals(1, auth.consecutiveLosses)
    }

    @Test
    fun delayedCrashChip_afterEarlyBettingOpen_settlesLossAndDoublesStake() = runBlocking {
        val platform = FakeEnginePlatform(balance = 1000.0)
        val (engine, _) = setupEngine(platform)

        // Bet placed in epoch 1, game quickly returns to BETTING_OPEN (epoch advances to 2)
        // before the 1.35x crash chip appears in the ribbon.
        val pending = ActiveBetRecord(
            roundSignature = "round-delayed-1",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            placedAtMs = 20_000L,
            balanceBeforeBet = 1000.0,
            balanceAfterConfirm = 980.0,
            latestObservedBalance = 980.0,
            balanceDeductedConfirmed = true,
            awaitingDelayedCrashRead = true,
            canClaimScreenBanner = true,
            roundEpochId = 1L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            stopAfterLossesAtBet = 5,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )
        @Suppress("UNCHECKED_CAST")
        val pendingList = ReflectionHelpers.getField<CopyOnWriteArrayList<ActiveBetRecord>>(engine, "pendingSettlementBets")
        pendingList.add(pending)
        ReflectionHelpers.setField(engine, "roundEpochCounter", 2L)

        platform.nowMs = 22_000L
        val earlyOpenWithChip = platform.currentMap(
            overridePhase = GamePhase.BETTING_OPEN,
            overrideBalance = 980.0,
            overrideLastCrash = 1.35,
            overrideRibbon = listOf(1.35, 1.20, 1.30)
        )
        callRecordCurrentCrashAndSettle(engine, 1.35, earlyOpenWithChip)

        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals("Expected delayed crash chip from epoch-1 to settle LOSS and double 20 -> 40", 40.0, auth.currentStake, 0.001)
        assertEquals(1, auth.consecutiveLosses)
    }

    @Test
    fun unverifiedOutcome_withoutDeductionOrCrashEvidence_staysPendingAndDoesNotMoveProgression() = runBlocking {
        val platform = FakeEnginePlatform(balance = 1000.0)
        val (engine, _) = setupEngine(platform)

        // Tap uncertain, no balance deduction, no confirmed balanceAfterConfirm.
        val unverified = ActiveBetRecord(
            roundSignature = "round-unverified-1",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            placedAtMs = 20_000L,
            balanceBeforeBet = 1000.0,
            balanceAfterConfirm = null,
            latestObservedBalance = 1000.0,
            balanceDeductedConfirmed = false,
            isTapUncertain = true,
            roundEpochId = 1L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            stopAfterLossesAtBet = 5,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )
        @Suppress("UNCHECKED_CAST")
        val pendingList = ReflectionHelpers.getField<CopyOnWriteArrayList<ActiveBetRecord>>(engine, "pendingSettlementBets")
        pendingList.add(unverified)
        ReflectionHelpers.setField(engine, "roundEpochCounter", 2L)

        platform.nowMs = 22_000L
        val chipMap = platform.currentMap(
            overridePhase = GamePhase.BETTING_OPEN,
            overrideBalance = 1000.0,
            overrideLastCrash = 1.25,
            overrideRibbon = listOf(1.25, 1.20, 1.30)
        )
        callRecordCurrentCrashAndSettle(engine, 1.25, chipMap)

        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals("Unverified outcome must NEVER move stake progression", 20.0, auth.currentStake, 0.001)
        assertEquals("Unverified outcome must keep consecutiveLosses at 0", 0, auth.consecutiveLosses)
    }

    @Test
    fun leavingGameNeverSetsIntentionallyStopped_onlyExplicitStopAndStopForExitDo() = runBlocking {
        val platform = FakeEnginePlatform()
        val (engine, _) = setupEngine(platform)

        val activeSnapshot = GameSessionSnapshot(
            sessionActive = true,
            intentionallyStopped = false,
            wasAutomationRunning = true,
            platformPackage = "com.betpawa.app",
            siteName = "BetPawa",
            gameId = "aviator",
            gameTitle = "Aviator"
        )
        ReflectionHelpers.setField(engine, "activeSessionSnapshot", activeSnapshot)
        repository.saveGameSessionSnapshot(activeSnapshot)

        // Simulate leaving game to launcher twice.
        platform.nowMs = 21_000L
        engine.handleScreenEvent(platform.currentMap(overridePkg = "com.google.android.apps.nexuslauncher"))
        platform.nowMs = 23_000L
        engine.handleScreenEvent(platform.currentMap(overridePkg = "com.google.android.apps.nexuslauncher"))

        val afterLeave = repository.getGameSessionSnapshot()
        assertFalse("Leaving the game must NEVER set intentionallyStopped", afterLeave?.intentionallyStopped == true)
        assertTrue("Engine should remain running during game departure", engine.state.value.isRunning)

        // Explicit stop() sets intentionallyStopped = true.
        engine.stop("user pressed stop")
        val afterStop = repository.getGameSessionSnapshot()
        assertTrue("Explicit stop() must set intentionallyStopped = true", afterStop?.intentionallyStopped == true)
        assertFalse(engine.state.value.isRunning)

        // Restart and verify stopForExit() also sets intentionallyStopped = true.
        engine.start()
        ReflectionHelpers.setField(engine, "activeSessionSnapshot", activeSnapshot)
        repository.saveGameSessionSnapshot(activeSnapshot)
        engine.stopForExit()
        val afterExit = repository.getGameSessionSnapshot()
        assertTrue("Explicit stopForExit() must set intentionallyStopped = true", afterExit?.intentionallyStopped == true)
        assertFalse(engine.state.value.isRunning)
    }

    @Test
    fun unconfirmedAttempt_timedOut_resolvesToNoBetAndClearsLockWithoutDouble() = runBlocking {
        val platform = FakeEnginePlatform(balance = 1000.0)
        val (engine, _) = setupEngine(platform)
        repository.setHandAutoBetEnabled(false)

        val unconfirmed = ActiveBetRecord(
            roundSignature = "round-unconfirmed-timeout-1",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            placedAtMs = 20_000L,
            createdAtMs = 20_000L,
            balanceBeforeBet = 1000.0,
            balanceAfterConfirm = null,
            latestObservedBalance = 1000.0,
            balanceDeductedConfirmed = false,
            isTapUncertain = false,
            roundEpochId = 1L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            stopAfterLossesAtBet = 0,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )
        @Suppress("UNCHECKED_CAST")
        val pendingList = ReflectionHelpers.getField<CopyOnWriteArrayList<ActiveBetRecord>>(engine, "pendingSettlementBets")
        pendingList.add(unconfirmed)
        ReflectionHelpers.setField(engine, "lockedRoundKey", "round-unconfirmed-timeout-1")
        ReflectionHelpers.setField(engine, "roundEpochCounter", 2L)

        // Advance time > 4_000L
        platform.nowMs = 25_000L
        val openMap = platform.currentMap(
            overridePhase = GamePhase.BETTING_OPEN,
            overrideBalance = 1000.0,
            overrideCancel = false,
            overrideCashOut = false
        )
        engine.handleScreenEvent(openMap)

        // Lock must be cleared, pending list empty, and authoritative progression unchanged
        assertFalse("Bet lock must be cleared on unconfirmed timeout", engine.hasActiveBetLock())
        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals("Progression stake must remain base stake (20.0)", 20.0, auth.currentStake, 0.001)
        assertEquals("Consecutive losses must remain 0", 0, auth.consecutiveLosses)
    }
}
