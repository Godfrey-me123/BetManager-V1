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
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * Fresh Robolectric regression tests for Issue 2:
 * - Consecutive recovery events progress cleanly after a fresh session start even when a prior
 *   session left persisted confirmed-win watermarks.
 * - Duplicate / delayed settlement events do not duplicate RoundRecord entries or double-apply progression.
 * - Persisted outcomeAppliedSignatures survive engine recreation/interruption.
 * - lastVerifiedGameBalance is restored into engine UI state on init().
 * - Exact stake deduction captures balanceAfterConfirm even when OCR misses Cancel/CashOut buttons.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecoveryAndBalanceConsistencyFreshTest {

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

    private class FakeRecoveryPlatform(
        var balance: Double = 1000.0
    ) : DriverPlatform {
        override val ownPackageName: String = "com.example"
        var nowMs: Long = System.currentTimeMillis()
        var stakeText: String = "20.00"
        var phase: GamePhase = GamePhase.BETTING_OPEN
        var ribbon: List<Double> = listOf(1.20, 1.30)

        private fun betBtn() = UiTarget(
            nodeId = "btn_bet",
            bounds = RectBounds(500, 1200, 900, 1360),
            text = "BET $stakeText",
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        override fun scanScreen(): ScreenMap = ScreenMap(
            timestampMs = nowMs,
            packageName = "com.betpawa.app",
            gameName = "Aviator",
            siteUrl = "https://www.betpawa.com",
            balance = balance,
            phase = phase,
            betButton = if (phase == GamePhase.BETTING_OPEN) betBtn() else null,
            ribbonMultipliers = ribbon,
            lastCrashMultiplier = ribbon.firstOrNull(),
            usingHandIndex = 1,
            panelCount = 1
        )

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = betBtn()
        override fun findFocusedInput(): UiTarget? = null
        override fun refreshNode(nodeId: String, expectedBounds: RectBounds?, preferredViewId: String?): UiTarget? = betBtn()
        override fun hasImeWindow(): Boolean = false
        override fun performNodeClick(nodeId: String): Boolean = true
        override fun performSetText(nodeId: String, text: String): Boolean = true
        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
        override fun performGlobalBack(): Boolean = false
        override fun currentTimeMs(): Long = nowMs
    }

    private suspend fun setupEngine(
        platform: FakeRecoveryPlatform,
        config: StrategyConfig = StrategyConfig(
            baseStake = 20.0,
            afterLoss = AfterLossMode.DOUBLE,
            stopAfterLosses = 6,
            bettingMode = BettingMode.BET_EVERY_ROUND,
            autoBalanceBaseStakeEnabled = false,
            startingBalance = 1000.0
        ),
        autostart: Boolean = true
    ): AutomationEngine {
        repository.ensureInitialized()
        repository.saveConfig(config)
        val driver = AutoTouchDriver(platform)
        val scheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = Dispatchers.Unconfined,
            timeProvider = { platform.currentTimeMs() }
        )
        val engine = AutomationEngine(
            repository = repository,
            scope = engineScope,
            elapsedRealtimeProvider = { platform.currentTimeMs() }
        )
        engine.attachAccessibility(driver, scheduler)
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "initJob")?.join()
        if (autostart) {
            engine.start()
            ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        }
        scheduler.stopHeartbeat()
        return engine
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

    private suspend fun callSettleWithoutCrashRead(
        engine: AutomationEngine,
        bet: ActiveBetRecord,
        config: StrategyConfig,
        latestMap: ScreenMap
    ): Boolean = suspendCoroutineUninterceptedOrReturn { cont: Continuation<Boolean> ->
        val method = AutomationEngine::class.java.getDeclaredMethod(
            "settleWithoutCrashRead",
            ActiveBetRecord::class.java,
            StrategyConfig::class.java,
            ScreenMap::class.java,
            Boolean::class.javaPrimitiveType,
            Continuation::class.java
        )
        method.isAccessible = true
        method.invoke(engine, bet, config, latestMap, false, cont)
    }

    private fun callEnrichBetWithScreenEvidence(
        engine: AutomationEngine,
        bet: ActiveBetRecord,
        map: ScreenMap,
        allowOutcomeBanners: Boolean = true,
        allowBalance: Boolean = true
    ): ActiveBetRecord? {
        val method = AutomationEngine::class.java.getDeclaredMethod(
            "enrichBetWithScreenEvidence",
            ActiveBetRecord::class.java,
            ScreenMap::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        method.isAccessible = true
        return method.invoke(engine, bet, map, allowOutcomeBanners, allowBalance) as ActiveBetRecord?
    }

    @Test
    fun freshSessionStart_clearsStaleConfirmedWinWatermarks_soConsecutiveRecoveryEventsNeverGetStuck() = runBlocking {
        // Simulate stale confirmed win watermarks persisted by a prior session at epoch 12 / version 50.
        repository.saveAuthoritativeProgression(
            currentStake = 20.0,
            consecutiveLosses = 0,
            recoveryDeficit = 0.0,
            markConfirmedWinClear = true,
            confirmedWinEpoch = 12L
        )
        assertTrue("Precondition: stale win epoch persisted", repository.getLastConfirmedWinEpoch() >= 12L)
        assertTrue("Precondition: stale win version persisted", repository.getLastConfirmedWinVersion() > 0L)

        // Start a brand-new session — stale watermarks must be cleared so epochs 1..4 are not dropped.
        val platform = FakeRecoveryPlatform()
        val engine = setupEngine(platform, autostart = true)
        assertEquals(0L, repository.getLastConfirmedWinEpoch())
        assertEquals(0L, repository.getLastConfirmedWinVersion())

        val expectedStakes = listOf(40.0, 80.0, 160.0, 320.0)
        var currentStake = 20.0
        expectedStakes.forEachIndexed { idx, expectedNext ->
            val bet = ActiveBetRecord(
                roundSignature = "fresh-loss-${idx + 1}",
                stake = currentStake,
                targetMultiplier = 2.0,
                strategyName = "Recovery",
                placedAtMs = platform.nowMs + (idx * 1000L),
                roundEpochId = (idx + 1).toLong(),
                baseStakeAtBet = 20.0,
                afterLossModeAtBet = AfterLossMode.DOUBLE,
                stopAfterLossesAtBet = 6,
                progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
            )
            val result = callApplyOutcome(engine, bet, won = false, actualProfit = -currentStake)
            assertTrue("Event ${idx + 1} must be applied (not dropped by stale watermark)", result.wasApplied)
            assertEquals("Event ${idx + 1} nextStake mismatch", expectedNext, result.nextStake, 0.001)
            assertEquals("Event ${idx + 1} loss count mismatch", idx + 1, result.consecutiveLosses)
            currentStake = result.nextStake
        }
    }

    @Test
    fun duplicateSettlement_doesNotCreateDuplicateRoundRecords_orSkewProfit() = runBlocking {
        val platform = FakeRecoveryPlatform(balance = 1000.0)
        val engine = setupEngine(platform)
        val bet = ActiveBetRecord(
            roundSignature = "dup-round-1",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            placedAtMs = platform.nowMs,
            roundEpochId = 1L,
            balanceBeforeBet = 1000.0,
            balanceAfterConfirm = 980.0,
            latestObservedBalance = 980.0,
            balanceDeductedConfirmed = true,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            stopAfterLossesAtBet = 6,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )
        val crashedMap = platform.scanScreen().copy(
            phase = GamePhase.CRASHED,
            balance = 980.0,
            lastCrashMultiplier = 1.40,
            ribbonMultipliers = listOf(1.40, 1.20)
        )

        // First settlement via recordCurrentCrashAndSettle
        ReflectionHelpers.setField(engine, "activeBet", bet)
        callRecordCurrentCrashAndSettle(engine, 1.40, crashedMap)
        assertEquals(1, repository.getRecentRounds().count { it.won != null })
        assertEquals(-20.0, repository.getTodayProfit(), 0.001)
        assertEquals(40.0, repository.getAuthoritativeProgression(20.0).currentStake, 0.001)

        // Replayed settlement of the same bet must NOT record a second RoundRecord or double again
        ReflectionHelpers.setField(engine, "activeBet", bet)
        callRecordCurrentCrashAndSettle(engine, 1.40, crashedMap)
        assertEquals("Duplicate settlement must not insert a second RoundRecord", 1, repository.getRecentRounds().count { it.won != null })
        assertEquals("Duplicate settlement must not skew todayProfit", -20.0, repository.getTodayProfit(), 0.001)
        assertEquals("Duplicate settlement must not double stake again", 40.0, repository.getAuthoritativeProgression(20.0).currentStake, 0.001)

        // Also verify settleWithoutCrashRead ignores an already-applied signature even if in-memory settledBetSignatures is cleared
        val settledSigs = ReflectionHelpers.getField<MutableSet<String>>(engine, "settledBetSignatures")
        settledSigs.clear()
        val handled = callSettleWithoutCrashRead(engine, bet.copy(observedCrashMultiplier = 1.40), repository.getConfig(), crashedMap)
        assertTrue(handled)
        assertEquals(1, repository.getRecentRounds().count { it.won != null })
        assertEquals(-20.0, repository.getTodayProfit(), 0.001)
    }

    @Test
    fun persistedOutcomeAppliedSignatures_preventReapplyAfterEngineRecreation() = runBlocking {
        val platform = FakeRecoveryPlatform(balance = 1000.0)
        val engine1 = setupEngine(platform)
        val bet = ActiveBetRecord(
            roundSignature = "restart-dedup-1",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            placedAtMs = platform.nowMs,
            roundEpochId = 1L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            stopAfterLossesAtBet = 6,
            progressionVersionAtBet = repository.getAuthoritativeProgression(20.0).version
        )
        val first = callApplyOutcome(engine1, bet, won = false, actualProfit = -20.0)
        assertTrue(first.wasApplied)
        assertEquals(40.0, first.nextStake, 0.001)
        assertTrue(
            "Applied signature must be persisted to SharedPreferences",
            repository.getOutcomeAppliedSignatures().contains("restart-dedup-1")
        )

        // Recreate engine (simulating process interruption/restart) WITHOUT starting a fresh session
        val engine2 = setupEngine(platform, autostart = false)
        val replayed = callApplyOutcome(engine2, bet, won = false, actualProfit = -20.0)
        assertFalse("Recreated engine must reject already-applied signature", replayed.wasApplied)
        assertEquals(40.0, replayed.nextStake, 0.001)
        assertEquals(1, replayed.consecutiveLosses)
    }

    @Test
    fun init_restoresLastVerifiedGameBalanceIntoEngineUiState() = runBlocking {
        repository.saveLastVerifiedGameBalance(742.50)
        val platform = FakeRecoveryPlatform(balance = 742.50)
        val engine = setupEngine(platform, autostart = false)
        assertEquals(742.50, engine.state.value.balance ?: -1.0, 0.001)
    }

    @Test
    fun enrichBetWithScreenEvidence_capturesBalanceAfterConfirmOnExactStakeDropWithoutCancelOrCashOut() = runBlocking {
        val platform = FakeRecoveryPlatform(balance = 980.0)
        val engine = setupEngine(platform, autostart = false)
        val bet = ActiveBetRecord(
            roundSignature = "bal-drop-no-cancel",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            placedAtMs = platform.nowMs,
            balanceBeforeBet = 1000.0
        )
        val scanMissingButtons = platform.scanScreen().copy(
            phase = GamePhase.IN_FLIGHT,
            balance = 980.0,
            cancelButton = null,
            cashOutButton = null
        )
        val enriched = callEnrichBetWithScreenEvidence(engine, bet, scanMissingButtons)
        assertNotNull(enriched)
        assertEquals(980.0, enriched!!.balanceAfterConfirm ?: -1.0, 0.001)
        assertTrue("Exact stake drop must confirm balance deduction even when Cancel/CashOut OCR is missed", enriched.balanceDeductedConfirmed)
    }

    @Test
    fun singleSourceOfTruth_screenshotSequence_matchesEffectiveBaseAndRecoveryStrip() = runBlocking {
        // Reproduces user screenshots: config.baseStake = 20.0, auto-balance effective base = 6.21
        val cfg = StrategyConfig(
            baseStake = 20.0,
            afterLoss = AfterLossMode.DOUBLE,
            stopAfterLosses = 0,
            bettingMode = BettingMode.BET_EVERY_ROUND,
            autoBalanceBaseStakeEnabled = true,
            baseStakePercentage = 0.03,
            minPermittedBaseStake = 1.0,
            startingBalance = 20715.21
        )
        repository.saveCurrentCalculatedBaseStake(6.21)
        repository.saveLastVerifiedGameBalance(20715.21)
        repository.saveLastAcceptedBalanceReference(20715.21)
        val platform = FakeRecoveryPlatform(balance = 20715.21)
        val engine = setupEngine(platform, config = cfg, autostart = true)

        assertEquals(6.21, engine.state.value.effectiveBaseStake, 0.001)
        assertEquals(6.21, engine.state.value.currentStake, 0.001)

        // L(-6.21), L(-12.42), W(+24.84), L(-6.21), L(-12.42)
        val outcomes = listOf(
            Triple(6.21, false, -6.21),
            Triple(12.42, false, -12.42),
            Triple(24.84, true, 24.84),
            Triple(6.21, false, -6.21),
            Triple(12.42, false, -12.42)
        )
        outcomes.forEachIndexed { idx, (stake, won, delta) ->
            val bet = ActiveBetRecord(
                roundSignature = "ssot-r-${idx + 1}",
                stake = stake,
                targetMultiplier = 2.0,
                strategyName = "Strategy 1",
                placedAtMs = platform.nowMs + (idx * 1000L),
                roundEpochId = (idx + 1).toLong(),
                baseStakeAtBet = 6.21,
                afterLossModeAtBet = AfterLossMode.DOUBLE,
                stopAfterLossesAtBet = 0,
                progressionVersionAtBet = repository.getAuthoritativeProgression(6.21).version
            )
            callApplyOutcome(engine, bet, won = won, actualProfit = delta)
            repository.recordRound(
                com.example.data.model.RoundRecord(
                    roundId = "SSOT-${idx + 1}",
                    timestampMs = platform.nowMs + (idx * 1000L),
                    crashMultiplier = if (won) 2.10 else 1.20,
                    stakePlaced = stake,
                    won = won,
                    profitDelta = delta
                )
            )
            if (idx == 3) {
                // Screenshot 1 moment (L L W L): DB day profit is 0.00 while active recovery debt is 6.21
                assertEquals(0.0, repository.getTodayProfit(), 0.001)
                val ui = engine.state.value
                assertEquals(6.21, ui.effectiveBaseStake, 0.001)
                assertEquals(12.42, ui.currentStake, 0.001)
                assertEquals(1, ui.consecutiveLosses)
                assertEquals(6.21, ui.recoveryDeficit, 0.001)
                val strip = com.example.data.engine.UiPresentationMapper.buildRecoveryStrip(
                    baseStake = ui.effectiveBaseStake,
                    nextStake = ui.currentStake,
                    consecutiveLosses = ui.consecutiveLosses,
                    recoveryDeficit = ui.recoveryDeficit,
                    currency = "TZS"
                )
                assertEquals("Base 6.21 TZS → Next 12.42 TZS  L:1  Debt 6.21 TZS", strip.toOverlayLine())
            }
        }
        // Screenshot 3 moment (L L W L L): recovery debt = 18.63, next stake = 24.84, effective base = 6.21
        assertEquals(-12.42, repository.getTodayProfit(), 0.001)
        val finalUi = engine.state.value
        assertEquals(6.21, finalUi.effectiveBaseStake, 0.001)
        assertEquals(24.84, finalUi.currentStake, 0.001)
        assertEquals(2, finalUi.consecutiveLosses)
        assertEquals(18.63, finalUi.recoveryDeficit, 0.001)
        val finalStrip = com.example.data.engine.UiPresentationMapper.buildRecoveryStrip(
            baseStake = finalUi.effectiveBaseStake,
            nextStake = finalUi.currentStake,
            consecutiveLosses = finalUi.consecutiveLosses,
            recoveryDeficit = finalUi.recoveryDeficit,
            currency = "TZS"
        )
        assertEquals("Base 6.21 TZS → Next 24.84 TZS  L:2  Debt 18.63 TZS", finalStrip.toOverlayLine())
    }

    @Test
    fun init_ignoresStaleGameSessionSnapshotRecoveryFields_whenAuthoritativeProgressionIsEmpty() = runBlocking {
        val prefs = context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        repository.saveGameSessionSnapshot(
            com.example.data.model.GameSessionSnapshot(
                sessionActive = true,
                intentionallyStopped = false,
                currentStake = 640.0,
                consecutiveLosses = 5,
                recoveryDeficit = 620.0
            )
        )
        val platform = FakeRecoveryPlatform(balance = 1000.0)
        val engine = setupEngine(platform, autostart = false)

        assertEquals(20.0, engine.state.value.currentStake, 0.001)
        assertEquals(0, engine.state.value.consecutiveLosses)
        assertEquals(0.0, engine.state.value.recoveryDeficit, 0.001)
    }

    @Test
    fun saveAuthoritativeProgression_removesLegacyFloatDuplicateKeys_andPreservesExactValues() {
        val prefs = context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE)
        prefs.edit()
            .putFloat("current_stake", 12.34f)
            .putFloat("recovery_deficit", 56.78f)
            .commit()
        val saved = repository.saveAuthoritativeProgression(
            currentStake = 24.84,
            consecutiveLosses = 2,
            recoveryDeficit = 18.63
        )
        assertFalse("Legacy float key current_stake must be removed", prefs.contains("current_stake"))
        assertFalse("Legacy float key recovery_deficit must be removed", prefs.contains("recovery_deficit"))
        val reloaded = repository.getAuthoritativeProgression(6.21)
        assertEquals(24.84, reloaded.currentStake, 0.001)
        assertEquals(2, reloaded.consecutiveLosses)
        assertEquals(18.63, reloaded.recoveryDeficit, 0.001)
        assertEquals(saved.version, reloaded.version)
    }
}
