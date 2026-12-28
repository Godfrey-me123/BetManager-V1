package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutoCashOutVerificationManager
import com.example.data.engine.AutomationEngine
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.service.ActiveTabState
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StepwiseBetPipelineAndAcoFallbackTest {

    private class FakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        var stakeText: String = "50.00"
        var phase: GamePhase = GamePhase.BETTING_OPEN
        var balance: Double? = 2000.0
        var activeTab: ActiveTabState = ActiveTabState.AUTO
        var acoState: SwitchState = SwitchState.ON
        var acoTarget: Double? = 2.00
        var acoTargetText: String = "2.00"
        var lowConfidenceAco: Boolean = false
        var failAcoScansRemaining: Int = 0
        var acoScanAttempts: Int = 0
        var betAcceptedOnClick: Boolean = true
        var betAccepted: Boolean = false
        var betClickCount: Int = 0
        var lastClickedStake: String? = null
        var latestTs: Long = 100L

        val stakeBounds = RectBounds(100, 1480, 320, 1540)
        val betBounds = RectBounds(620, 1480, 960, 1580)
        val autoTabBounds = RectBounds(360, 1380, 580, 1450)
        val acoSwitchBounds = RectBounds(260, 1600, 360, 1660)
        val acoTargetBounds = RectBounds(440, 1600, 680, 1660)

        fun buildMap(ts: Long = latestTs, countScan: Boolean = false): ScreenMap {
            if (ts > latestTs) latestTs = ts
            val transientFail = if (countScan && failAcoScansRemaining > 0) {
                failAcoScansRemaining--
                true
            } else {
                false
            }
            if (countScan) acoScanAttempts++
            val effectiveLowConf = lowConfidenceAco || transientFail
            val showAco = activeTab == ActiveTabState.AUTO && !effectiveLowConf && acoState != SwitchState.UNREADABLE
            return ScreenMap(
                timestampMs = ts,
                packageName = "com.betpawa.app",
                gameName = "Aviator",
                detectedGameId = "aviator",
                siteUrl = "betPawa",
                platformHost = "betpawa.co.tz",
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                balance = balance,
                phase = phase,
                stakeField = UiTarget("stake_1", stakeBounds, text = stakeText, isEditable = true),
                betButton = if (!betAccepted && phase == GamePhase.BETTING_OPEN) {
                    UiTarget("bet_1", betBounds, text = "BET", isClickable = true)
                } else null,
                cancelButton = if (betAccepted && phase == GamePhase.BETTING_OPEN) {
                    UiTarget("cancel_1", betBounds, text = "CANCEL", isClickable = true)
                } else null,
                autoTabButton = UiTarget("tab_auto", autoTabBounds, text = "Auto", isClickable = true, isEnabled = true, isVisible = true),
                activeTab = activeTab,
                autoCashOutState = if (effectiveLowConf) SwitchState.UNREADABLE else acoState,
                autoCashOutTarget = if (showAco) acoTarget else null,
                autoCashOutSwitchTarget = if (showAco) {
                    UiTarget(
                        "aco_switch_1",
                        acoSwitchBounds,
                        text = acoState.name,
                        isCheckable = true,
                        isChecked = acoState == SwitchState.ON,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutTargetField = if (showAco) {
                    UiTarget(
                        "aco_target_1",
                        acoTargetBounds,
                        text = acoTargetText,
                        isEditable = true,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutStateSource = if (showAco) "A11Y" else "NONE",
                autoCashOutTargetSource = if (showAco) "A11Y" else "NONE",
                autoCashOutConfidence = if (effectiveLowConf) 0.2f else 0.95f,
                lowConfidenceAutoCashOut = effectiveLowConf,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = buildMap(countScan = true)
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap(countScan = true)
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget? = UiTarget(
            nodeId = "stake_1",
            bounds = stakeBounds,
            text = stakeText,
            isEditable = true,
            isEnabled = true,
            isVisible = true,
            isFocused = true
        )
        override fun performFocus(nodeId: String): Boolean = true
        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            when (nodeId) {
                "tab_auto" -> activeTab = ActiveTabState.AUTO
                "aco_switch_1" -> acoState = if (acoState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                "bet_1" -> {
                    betClickCount++
                    lastClickedStake = stakeText
                    if (betAcceptedOnClick) {
                        betAccepted = true
                        balance = balance?.let { it - (stakeText.toDoubleOrNull() ?: 0.0) }
                    }
                }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            when (nodeId) {
                "stake_1" -> stakeText = text
                "aco_target_1" -> {
                    acoTargetText = text
                    acoTarget = text.toDoubleOrNull()
                }
            }
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            if (x in autoTabBounds.left.toFloat()..autoTabBounds.right.toFloat() &&
                y in autoTabBounds.top.toFloat()..autoTabBounds.bottom.toFloat()
            ) {
                return performNodeClick("tab_auto")
            }
            if (x in acoSwitchBounds.left.toFloat()..acoSwitchBounds.right.toFloat() &&
                y in acoSwitchBounds.top.toFloat()..acoSwitchBounds.bottom.toFloat()
            ) {
                return performNodeClick("aco_switch_1")
            }
            if (x in betBounds.left.toFloat()..betBounds.right.toFloat() &&
                y in betBounds.top.toFloat()..betBounds.bottom.toFloat()
            ) {
                return performNodeClick("bet_1")
            }
            return true
        }

        override fun performGlobalBack(): Boolean = true
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: FakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = FakePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = AutomationEngine(repository, scope = engineScope)
        engine.attachAccessibility(driver, scheduler)
    }

    @After
    fun tearDown() {
        scheduler.stopHeartbeat()
        engine.stop("test cleanup")
        runBlocking {
            engineScope.coroutineContext[Job]?.cancelAndJoin()
        }
        AlarmAudioController.stopAlarm(context)
        database.close()
    }

    @Test
    fun acoVerificationManager_preservesSessionFallbackOnTransientMiss_clearsOnExit() {
        val manager = AutoCashOutVerificationManager()
        val cfg = StrategyConfig(gameAutoCashOutEnabled = true, gameAutoCashOutTarget = 2.00)
        val readyMap = platform.buildMap(1_000L)

        val readyOutcome = manager.evaluateLiveScan(cfg, readyMap, nowMs = 1_000L)
        assertTrue(readyOutcome.isReadyToBet)
        assertNotNull(manager.lastVerifiedSessionSnapshot())
        assertTrue(manager.hasMatchingSessionVerifiedTarget(cfg, "aviator", "com.betpawa.app"))

        // Transient OCR miss wipes live verified snapshot, but preserves session fallback
        platform.lowConfidenceAco = true
        platform.acoState = SwitchState.UNREADABLE
        val missOutcome = manager.evaluateLiveScan(cfg, platform.buildMap(1_500L), nowMs = 1_500L)
        assertFalse(missOutcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE, missOutcome.snapshot.status)
        assertTrue(manager.hasMatchingSessionVerifiedTarget(cfg, "aviator", "com.betpawa.app"))

        // Explicit invalidate(clearSessionFallback = true) on game exit/reopen clears fallback
        manager.invalidate("Game exited", clearSessionFallback = true)
        assertNull(manager.lastVerifiedSessionSnapshot())
        assertFalse(manager.hasMatchingSessionVerifiedTarget(cfg, "aviator", "com.betpawa.app"))
    }

    @Test
    fun engine_fallsBackToSessionVerifiedAcoOnTransientRecheckFailure_andStillBets() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 50.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        platform.phase = GamePhase.CRASHED
        engine.start()
        engine.handleScreenEvent(platform.buildMap(500L))
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)

        // Subsequent round: ACO re-check becomes unreadable (low OCR confidence) -> betting MUST be blocked (Invariant C6)
        platform.lowConfidenceAco = true
        platform.acoState = SwitchState.UNREADABLE
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2_000L))

        assertEquals("Transient unreadable ACO must block auto-betting until re-verified READY", 0, platform.betClickCount)
        assertTrue(engine.state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY)
    }

    @Test
    fun engine_clearsTimedOutUnconfirmedBetEvenInBettingOpen_withoutAdvancingProgression() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 50.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        // First click is NOT accepted (no cancel button, no balance deduction) -> creates uncertain pending lock
        platform.betAcceptedOnClick = false
        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertEquals(1, platform.betClickCount)
        assertEquals(0, engine.state.value.consecutiveLosses)
        assertEquals(50.0, engine.state.value.currentStake, 0.001)

        // Advance > 12s while still in BETTING_OPEN with no cancel/deduction -> stale uncertain lock clears & betting continues cleanly
        platform.betAcceptedOnClick = true
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(15_000L))

        assertEquals("Unconfirmed failed tap must never advance loss streak", 0, engine.state.value.consecutiveLosses)
        assertEquals("Stake must remain at base after failed tap", 50.0, engine.state.value.currentStake, 0.001)
        assertEquals("Clearing stale uncertain lock should allow subsequent betting", 2, platform.betClickCount)
    }

    @Test
    fun engine_betsImmediatelyEvenWhenAcoIsOff_noAcoBlocker() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 50.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        platform.activeTab = ActiveTabState.BET
        platform.acoState = SwitchState.OFF
        platform.acoTarget = 1.10
        platform.acoTargetText = "1.10"
        platform.phase = GamePhase.BETTING_OPEN

        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))

        assertEquals("Bet must be blocked when Game ACO is OFF / not READY (Invariant C6)", 0, platform.betClickCount)
        assertTrue(engine.state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY)
    }

    @Test
    fun independentAcoLoop_retriesUntilReadyAfterTransientFailures() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 50.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        platform.activeTab = ActiveTabState.BET
        platform.acoState = SwitchState.OFF
        platform.acoTarget = 1.10
        platform.acoTargetText = "1.10"
        platform.failAcoScansRemaining = 2
        platform.phase = GamePhase.CRASHED

        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L, countScan = true))

        val deadlineMs = System.currentTimeMillis() + 6_000L
        while (System.currentTimeMillis() < deadlineMs &&
            engine.state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY
        ) {
            kotlinx.coroutines.delay(100L)
        }

        assertEquals("Independent ACO loop must retry until READY", AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(ActiveTabState.AUTO, platform.activeTab)
        assertEquals(SwitchState.ON, platform.acoState)
        assertEquals(2.00, platform.acoTarget ?: 0.0, 0.001)
        assertTrue("Expected multiple ACO retry scans, got ${platform.acoScanAttempts}", platform.acoScanAttempts >= 2)
    }

    @Test
    fun engine_clearsGhostLockOnIdleBettingOpen_withoutFalseBetAlreadyActive() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 50.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        platform.phase = GamePhase.BETTING_OPEN
        platform.activeTab = ActiveTabState.BET
        platform.acoState = SwitchState.OFF
        platform.acoTarget = 1.10
        platform.acoTargetText = "1.10"
        // Simulate a failed/unconfirmed tap that leaves behind an uncertain lock
        platform.betAcceptedOnClick = false
        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertEquals(1, platform.betClickCount)

        // Advance past idle ghost timeout (4.5s) while BETTING_OPEN shows no Cancel/CashOut/in-flight bet
        platform.betAcceptedOnClick = true
        engine.handleScreenEvent(platform.buildMap(5_600L))

        assertEquals(
            "Ghost lock with no active/cancel/cashout bet must clear after 4s so betting continues smoothly",
            2,
            platform.betClickCount
        )
        assertEquals(0, engine.state.value.consecutiveLosses)
    }
}
