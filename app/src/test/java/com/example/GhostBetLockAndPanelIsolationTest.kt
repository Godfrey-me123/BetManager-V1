package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetSequence
import com.example.data.engine.FloatingHandState
import com.example.data.engine.GameSessionRecoveryManager
import com.example.data.engine.RecoveryActionPlan
import com.example.data.engine.StrategyDecision
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.GameRecoveryState
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.StrategyConfig
import com.example.service.AccessibilityController
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.GestureDispatchStatus
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScannedNode
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import com.example.service.ocr.ArgbRegion
import com.example.service.ocr.OcrFrame
import com.example.service.ocr.OcrLine
import com.example.service.ocr.OcrMapEnricher
import com.example.service.ocr.PixelSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GhostBetLockAndPanelIsolationTest {

    private class GhostLockFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example"
        override val preferRealTouchGesture: Boolean = true

        val stakeBounds = RectBounds(100, 900, 320, 980)
        val betBounds = RectBounds(340, 900, 620, 1020)

        var phase: GamePhase = GamePhase.BETTING_OPEN
        var liveMultiplier: Double? = null
        var balance: Double? = 5000.0
        var ribbon: List<Double> = listOf(2.15, 1.44, 3.02)
        var currentFieldText: String = "10.00"
        var hasCancelButton: Boolean = false
        var hasCashOutButton: Boolean = false
        var exposeDomBetButton: Boolean = true
        var acceptBetOnClick: Boolean = false
        var balanceAfterTapOverride: Double? = null
        var throwOnTap: Boolean = false
        var autoCashOutState: SwitchState = SwitchState.ON
        var autoCashOutTarget: Double? = 2.00
        var gestureStatusToReturn: GestureDispatchStatus = GestureDispatchStatus.COMPLETED
        val betClickCount = AtomicInteger(0)
        var simulatedNowMs: Long = 10_000L

        fun buildMap(ts: Long = simulatedNowMs): ScreenMap {
            val stakeTarget = UiTarget(
                nodeId = "stake_field_1",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true,
                viewId = "stake_input"
            )
            val betTarget = if (exposeDomBetButton && phase == GamePhase.BETTING_OPEN && !hasCancelButton) {
                UiTarget("bet_btn_1", betBounds, "BET", isEnabled = true, isVisible = true, isClickable = true)
            } else {
                null
            }
            val cancelTarget = if (hasCancelButton) {
                UiTarget("cancel_btn_1", betBounds, "CANCEL", isEnabled = true, isVisible = true, isClickable = true)
            } else {
                null
            }
            val cashTarget = if (hasCashOutButton) {
                UiTarget("cash_btn_1", betBounds, "CASHOUT", isEnabled = true, isVisible = true, isClickable = true)
            } else {
                null
            }
            return ScreenMap(
                timestampMs = ts,
                packageName = "com.android.chrome",
                gameName = "Aviator",
                siteUrl = "SportyBet",
                fullUrl = "https://sportybet.com/aviator",
                platformHost = "sportybet.com",
                detectedGameId = "aviator",
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                phase = phase,
                balance = balance,
                currency = "TSh",
                lastCrashMultiplier = ribbon.firstOrNull(),
                ribbonMultipliers = ribbon,
                liveMultiplier = liveMultiplier,
                stakeField = stakeTarget,
                betButton = betTarget,
                cancelButton = cancelTarget,
                cashOutButton = cashTarget,
                autoCashOutState = autoCashOutState,
                autoCashOutTarget = autoCashOutTarget,
                autoCashOutSwitchTarget = UiTarget(
                    nodeId = "aco_switch_1",
                    bounds = RectBounds(400, 1010, 480, 1050),
                    text = "Auto Cash Out",
                    isClickable = true,
                    isVisible = true,
                    isEnabled = true,
                    isChecked = (autoCashOutState == SwitchState.ON)
                ),
                autoCashOutTargetField = UiTarget(
                    nodeId = "aco_target_1",
                    bounds = RectBounds(500, 1010, 600, 1050),
                    text = autoCashOutTarget?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "2.00",
                    isEditable = true,
                    isVisible = true,
                    isEnabled = true
                ),
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap {
            simulatedNowMs += 10L
            return buildMap(simulatedNowMs)
        }

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? =
            if (editableOnly) buildMap().stakeField else buildMap().betButton

        override fun findFocusedInput(): UiTarget? = buildMap().stakeField

        override fun refreshNode(
            nodeId: String,
            expectedBounds: RectBounds?,
            preferredViewId: String?
        ): UiTarget? = buildMap().stakeField

        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            betClickCount.incrementAndGet()
            if (acceptBetOnClick) hasCancelButton = true
            return true
        }

        override fun performFocus(nodeId: String): Boolean = true

        override fun performSetText(nodeId: String, text: String): Boolean {
            currentFieldText = text
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            return dispatchTapGestureDetailed(x, y, durationMs) == GestureDispatchStatus.COMPLETED
        }

        override suspend fun dispatchTapGestureDetailed(
            x: Float,
            y: Float,
            durationMs: Long
        ): GestureDispatchStatus {
            if (throwOnTap) {
                throw IllegalStateException("simulated accessibility tap failure")
            }
            betClickCount.incrementAndGet()
            if (balanceAfterTapOverride != null) {
                balance = balanceAfterTapOverride
            }
            if (gestureStatusToReturn == GestureDispatchStatus.COMPLETED && acceptBetOnClick) {
                hasCancelButton = true
            }
            return gestureStatusToReturn
        }

        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = simulatedNowMs
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: GhostLockFakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = GhostLockFakePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = AutomationEngine(repository = repository, scope = engineScope)
        engine.attachExitAlarmContext(context)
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
    fun accessibilityScanNodes_isolatesPanel1BetFromPanel2CancelAndBrowserSearchCancel() {
        val nodes = listOf(
            ScannedNode(
                id = "n_header",
                target = UiTarget("n_header", RectBounds(20, 40, 220, 100), "Aviator", isVisible = true)
            ),
            ScannedNode(
                id = "n_bal",
                target = UiTarget("n_bal", RectBounds(760, 40, 1040, 100), "5,000.00 TZS", isVisible = true)
            ),
            ScannedNode(
                id = "n_ribbon_1",
                target = UiTarget("n_ribbon_1", RectBounds(40, 120, 130, 165), "2.15x", isVisible = true)
            ),
            ScannedNode(
                id = "n_ribbon_2",
                target = UiTarget("n_ribbon_2", RectBounds(150, 120, 240, 165), "1.40x", isVisible = true)
            ),
            ScannedNode(
                id = "n_ribbon_3",
                target = UiTarget("n_ribbon_3", RectBounds(260, 120, 350, 165), "3.20x", isVisible = true)
            ),
            // Stray browser/search "Cancel" button at top toolbar (should be ignored)
            ScannedNode(
                id = "n_search_cancel",
                target = UiTarget(
                    nodeId = "n_search_cancel",
                    bounds = RectBounds(900, 10, 1060, 70),
                    text = "Cancel",
                    viewId = "cancel_search_btn",
                    className = "android.widget.Button",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            ),
            // Panel 1: enabled BET button + stake field
            ScannedNode(
                id = "n_p1_stake",
                target = UiTarget(
                    nodeId = "n_p1_stake",
                    bounds = RectBounds(80, 960, 340, 1050),
                    text = "10.00",
                    className = "android.widget.EditText",
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                )
            ),
            ScannedNode(
                id = "n_p1_bet",
                target = UiTarget(
                    nodeId = "n_p1_bet",
                    bounds = RectBounds(420, 950, 980, 1120),
                    text = "BET 10.00 TZS",
                    className = "android.widget.Button",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            ),
            // Panel 2: CANCEL button (active bet ONLY in Panel 2 during BETTING_OPEN)
            ScannedNode(
                id = "n_p2_cancel",
                target = UiTarget(
                    nodeId = "n_p2_cancel",
                    bounds = RectBounds(420, 1320, 980, 1490),
                    text = "CANCEL",
                    className = "android.widget.Button",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            )
        )

        val bettingOpenMap = AccessibilityController.scanNodes(
            packageName = "com.android.chrome",
            nodes = nodes,
            nowMs = 1_000L,
            preferredBetPanelBounds = RectBounds(420, 950, 980, 1120)
        )

        assertNotNull("Panel 1 BET button must remain detected", bettingOpenMap.betButton)
        assertNull("Panel 2 or search CANCEL must NOT leak onto Panel 1", bettingOpenMap.cancelButton)
        assertNull("Panel 1 must have no Cash Out button", bettingOpenMap.cashOutButton)
        assertEquals(GamePhase.BETTING_OPEN, bettingOpenMap.phase)

        // Now verify Panel 2 showing CASH OUT never leaks cashOutButton onto Panel 1's BET slot
        val inFlightOtherPanelNodes = nodes.dropLast(1) + ScannedNode(
            id = "n_p2_cashout",
            target = UiTarget(
                nodeId = "n_p2_cashout",
                bounds = RectBounds(420, 1320, 980, 1490),
                text = "CASH OUT",
                className = "android.widget.Button",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
        )
        val mixedPanelMap = AccessibilityController.scanNodes(
            packageName = "com.android.chrome",
            nodes = inFlightOtherPanelNodes,
            nowMs = 1_200L,
            preferredBetPanelBounds = RectBounds(420, 950, 980, 1120)
        )
        assertNotNull("Panel 1 BET button must remain detected", mixedPanelMap.betButton)
        assertNull("Panel 2 CASH OUT must NOT leak onto Panel 1", mixedPanelMap.cashOutButton)
        assertNull("Search Cancel must NOT leak onto Panel 1", mixedPanelMap.cancelButton)
    }

    @Test
    fun ocrEnricher_ignoresSplitAutoCashOutRowAndPanel2CancelOrCashOut() {
        val lines = listOf(
            OcrLine("Aviator", RectBounds(40, 60, 220, 100), 0.95f),
            OcrLine("2.10x", RectBounds(40, 130, 140, 165), 0.95f),
            OcrLine("1.45x", RectBounds(160, 130, 260, 165), 0.95f),
            OcrLine("3.80x", RectBounds(280, 130, 380, 165), 0.95f),
            // Panel 1
            OcrLine("Bet", RectBounds(260, 740, 420, 790), 0.95f),
            OcrLine("Auto", RectBounds(560, 740, 720, 790), 0.95f),
            OcrLine("10.00", RectBounds(120, 860, 280, 910), 0.95f),
            OcrLine("BET", RectBounds(520, 840, 920, 960), 0.95f),
            // Split "Auto" + "Cash Out" row inside Panel 1
            OcrLine("Auto", RectBounds(420, 1010, 500, 1050), 0.95f),
            OcrLine("Cash Out", RectBounds(510, 1010, 660, 1050), 0.95f),
            OcrLine("2.00", RectBounds(760, 1010, 860, 1050), 0.95f),
            // Panel 2
            OcrLine("Bet", RectBounds(260, 1180, 420, 1230), 0.95f),
            OcrLine("Auto", RectBounds(560, 1180, 720, 1230), 0.95f),
            OcrLine("Cancel", RectBounds(520, 1280, 920, 1400), 0.95f),
            OcrLine("Cash Out", RectBounds(520, 1420, 920, 1520), 0.95f)
        )
        val pxSource = PixelSource { req ->
            ArgbRegion(req.width, req.height, IntArray(req.width * req.height) { 0xFF141517.toInt() })
        }
        val frame = OcrFrame(
            lines = lines,
            width = 1080,
            height = 1920,
            capturedAtMs = 5_000L,
            pixels = pxSource
        )
        val baseMap = ScreenMap(
            timestampMs = 5_000L,
            packageName = "com.android.chrome",
            platformHost = "betpawa.co.tz",
            platformScreenType = PlatformScreenType.GAME_ACTIVE,
            phase = GamePhase.BETTING_OPEN,
            betButton = UiTarget("dom_p1_bet", RectBounds(520, 840, 920, 960), "BET", isEnabled = true, isVisible = true, isClickable = true)
        )

        val enriched = OcrMapEnricher().enrich(baseMap, frame, nowMs = 5_000L)

        assertNotNull(enriched.betButton)
        assertNull("Split Auto + Cash Out row and Panel 2 Cash Out must not set cashOutButton", enriched.cashOutButton)
        assertNull("Panel 2 Cancel must not leak into Panel 1 cancelButton", enriched.cancelButton)
    }

    @Test
    fun uncertainTimeoutGhostLock_healsAfter800msAndOnManualTap_allowingNextBet() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        platform.gestureStatusToReturn = GestureDispatchStatus.UNCERTAIN_TIMEOUT
        platform.acceptBetOnClick = false
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        // Initial tap times out unconfirmed -> round locked immediately (within 800ms)
        val t0 = platform.currentTimeMs()
        engine.handleScreenEvent(platform.buildMap(t0))
        assertEquals(1, platform.betClickCount.get())

        engine.handleScreenEvent(platform.buildMap(t0 + 40L))
        assertEquals("Should stay locked immediately within 800ms", 1, platform.betClickCount.get())

        // After >= 800ms in clean idle BETTING_OPEN without deduction or Cancel, ghost lock clears and places bet
        platform.gestureStatusToReturn = GestureDispatchStatus.COMPLETED
        platform.acceptBetOnClick = true
        engine.handleScreenEvent(platform.buildMap(t0 + 900L))
        assertEquals("Healed ghost lock must allow auto-bet without false active-round block", 2, platform.betClickCount.get())

        // Also test manual floating BET hand heals an uncertain ghost lock when balance is unchanged
        platform.hasCancelButton = false
        platform.acceptBetOnClick = false
        platform.gestureStatusToReturn = GestureDispatchStatus.UNCERTAIN_TIMEOUT
        platform.ribbon = listOf(1.88, 2.15, 1.44)
        engine.handleScreenEvent(platform.buildMap(t0 + 2_000L))
        assertEquals(3, platform.betClickCount.get())

        platform.gestureStatusToReturn = GestureDispatchStatus.COMPLETED
        platform.acceptBetOnClick = true
        val manualOutcome = CompletableDeferred<Pair<Boolean, String>>()
        engine.triggerManualHandBet { ok, msg -> manualOutcome.complete(ok to msg) }
        val (ok, msg) = manualOutcome.await()
        assertTrue("Manual BET hand should heal ghost lock and place bet, got: $msg", ok)
        assertEquals(4, platform.betClickCount.get())
    }

    @Test
    fun staleWallClockActionLock_clearsUnderMonotonicScanClockSkew_onManualHandTap() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = false
            )
        )
        platform.acceptBetOnClick = true
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false
        platform.simulatedNowMs = 5_000L // Monotonic clock << epoch millis

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        // Simulate wedged action lock stamped with System.currentTimeMillis() > 10s ago
        engine.markBetActionLocksForTest(
            pending = true,
            queued = true,
            sinceMs = System.currentTimeMillis() - 12_000L
        )
        assertTrue(engine.clearStaleBetActionLocksIfTimedOut(5_000L))
        assertFalse(engine.hasStaleBetActionLockFlag())

        // Re-arm wedged lock right before manual tap to verify triggerManualHandBet clears it too
        engine.markBetActionLocksForTest(
            pending = true,
            queued = true,
            sinceMs = System.currentTimeMillis() - 12_000L
        )
        val outcome = CompletableDeferred<Pair<Boolean, String>>()
        engine.triggerManualHandBet { ok, msg -> outcome.complete(ok to msg) }
        val (ok, msg) = outcome.await()
        assertTrue("Manual tap must clear stale wall-clock action lock instead of failing with active-round error: $msg", ok)
        assertEquals(1, platform.betClickCount.get())
    }

    @Test
    fun genuineActiveBet_withCancelButton_stillBlocksDuplicateAndManualBets() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        platform.acceptBetOnClick = true
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        val t0 = platform.currentTimeMs()
        engine.handleScreenEvent(platform.buildMap(t0))
        assertEquals(1, platform.betClickCount.get())
        assertEquals(FloatingHandState.LOCKED, engine.state.value.handState)

        // Even 2 seconds later while CANCEL is visible, round must remain locked against duplicate bets
        engine.handleScreenEvent(platform.buildMap(t0 + 2_000L))
        assertEquals(1, platform.betClickCount.get())

        val manualOutcome = CompletableDeferred<Pair<Boolean, String>>()
        engine.triggerManualHandBet { ok, msg -> manualOutcome.complete(ok to msg) }
        val (ok, msg) = manualOutcome.await()
        assertFalse("Genuine active bet with Cancel button MUST block manual duplicate tap", ok)
        assertTrue("Expected active bet block message, got: $msg", msg.contains("already active", ignoreCase = true))
        assertEquals(1, platform.betClickCount.get())
    }

    @Test
    fun orphanedRoundLockAndTapKey_clearImmediatelyOnIdleOpenBetButton_withoutActiveBetAbort() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        platform.acceptBetOnClick = true
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        val t0 = platform.currentTimeMs()
        val initialMap = platform.buildMap(t0)
        // Seed ghost lockedRoundKey + lastBetTapRoundKey + accepted signature only 50ms old (no activeBet, no pending)
        engine.seedGhostRoundLockForTest(initialMap, lockAtMs = t0, includeAcceptedSignature = true)

        engine.handleScreenEvent(platform.buildMap(t0 + 50L))
        assertEquals(
            "Ghost round lock with enabled Bet button and no active/deducted bet must clear immediately and bet",
            1,
            platform.betClickCount.get()
        )
        assertFalse(
            "Should not log false 'Bet already active for this round' abort",
            engine.state.value.statusLine.contains("already active", ignoreCase = true) ||
                engine.state.value.statusLine.contains("already attempted", ignoreCase = true)
        )
    }

    @Test
    fun executeBetForMap_clearsBetActionPendingOnExceptionAndAbortExitPaths() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false
        platform.throwOnTap = true

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        val t0 = platform.currentTimeMs()
        engine.handleScreenEvent(platform.buildMap(t0))
        assertFalse(
            "isBetActionPending and isBetExecutionQueuedOrRunning MUST be cleared after tap exception exit",
            engine.hasStaleBetActionLockFlag()
        )

        // Immediately in the same open round (+20ms, long before 10s timeout), next attempt must succeed cleanly
        platform.throwOnTap = false
        platform.acceptBetOnClick = true
        engine.handleScreenEvent(platform.buildMap(t0 + 20L))
        assertEquals("Next scan after exception exit must place bet cleanly", 1, platform.betClickCount.get())
        assertFalse(engine.hasStaleBetActionLockFlag())
    }

    @Test
    fun deductedPendingSettlement_stillBlocksDuplicateBetInSameRound() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false
        platform.balance = 4990.0

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        val t0 = platform.currentTimeMs()
        val sampleMap = platform.buildMap(t0)
        val roundKey = engine.seedGhostRoundLockForTest(sampleMap, lockAtMs = t0, includeAcceptedSignature = true)
        engine.seedPendingBetForTest(
            com.example.data.engine.ActiveBetRecord(
                roundSignature = roundKey,
                stake = 10.0,
                targetMultiplier = 2.0,
                strategyName = "Every Round",
                placedAtMs = System.currentTimeMillis() - 1_200L,
                balanceBeforeBet = 5000.0,
                balanceAfterConfirm = 4990.0,
                latestObservedBalance = 4990.0,
                balanceDeductedConfirmed = true,
                roundEpochId = 1L,
                isTapUncertain = true,
                createdAtMs = t0 - 1_200L,
                gameId = "aviator"
            )
        )

        // Even after > 800ms with an enabled Bet button and no Cancel button, confirmed deduction MUST still block
        engine.handleScreenEvent(platform.buildMap(t0 + 2_000L))
        assertEquals("Confirmed balance deduction must preserve duplicate-bet block", 0, platform.betClickCount.get())
        assertTrue(engine.hasActiveBetLock())
    }

    @Test
    fun roundEpochAdvancesAcrossIntermediateUnknownFrames_allowingLossDoublingAndNextBet() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                afterLoss = com.example.data.model.AfterLossMode.DOUBLE,
                multiplierProgression = 2.0,
                isMartingaleEnabled = true,
                lossProgressionEnabled = true,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        platform.acceptBetOnClick = true
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false
        platform.balance = 5000.0
        platform.ribbon = listOf(2.15, 1.44, 3.02)

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        // Round 1 bet (stake 10.00)
        val t0 = platform.currentTimeMs()
        engine.handleScreenEvent(platform.buildMap(t0))
        assertEquals(1, platform.betClickCount.get())

        // Flight starts
        platform.hasCancelButton = false
        platform.exposeDomBetButton = false
        platform.hasCashOutButton = true
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.25
        platform.balance = 4990.0
        engine.handleScreenEvent(platform.buildMap(t0 + 400L))

        // Intermediate UNKNOWN transition scan (previously wiped previousPhase before BETTING_OPEN)
        platform.hasCashOutButton = false
        platform.phase = GamePhase.UNKNOWN
        platform.liveMultiplier = null
        engine.handleScreenEvent(platform.buildMap(t0 + 1_200L))

        // Next round opens with 1.25x crash recorded -> must advance roundEpochCounter, settle loss, double stake to 20.00, and bet
        platform.ribbon = listOf(1.25, 2.15, 1.44, 3.02)
        platform.phase = GamePhase.BETTING_OPEN
        platform.exposeDomBetButton = true
        platform.hasCancelButton = false
        engine.handleScreenEvent(platform.buildMap(t0 + 1_800L))

        assertEquals(
            "New BETTING_OPEN after intermediate UNKNOWN frame must advance round and place doubled bet",
            2,
            platform.betClickCount.get()
        )
        val updatedField = AccessibilityController.parseNumericValue(platform.currentFieldText)
        assertNotNull(updatedField)
        assertEquals("Loss recovery must double stake from 10.0 to 20.0", 20.0, updatedField!!, 0.05)
    }

    @Test
    fun uncertainTapWithNoisyOcrBalanceFluctuation_healsAfter800msAndPlacesBet() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false
        platform.balance = 5000.0
        platform.gestureStatusToReturn = GestureDispatchStatus.UNCERTAIN_TIMEOUT
        platform.acceptBetOnClick = false

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        val t0 = platform.currentTimeMs()
        engine.handleScreenEvent(platform.buildMap(t0))
        assertEquals(1, platform.betClickCount.get())

        // Noisy OCR balance read (partial fluctuation 4995.0 != 4990.0, or slight uptick 5002.0) while BET button stays idle/enabled
        platform.balance = 4995.0
        platform.gestureStatusToReturn = GestureDispatchStatus.COMPLETED
        platform.acceptBetOnClick = true
        engine.handleScreenEvent(platform.buildMap(t0 + 950L))
        assertEquals(
            "Noisy partial OCR balance fluctuation must not permanently lock an uncertain tap",
            2,
            platform.betClickCount.get()
        )
    }

    @Test
    fun accessibilityScanNodes_panel2CashOutDoesNotFlipPanel1BettingOpenToInFlight() {
        val nodes = listOf(
            ScannedNode(
                id = "n_header",
                target = UiTarget("n_header", RectBounds(20, 40, 220, 100), "Aviator", isVisible = true)
            ),
            ScannedNode(
                id = "n_bal",
                target = UiTarget("n_bal", RectBounds(760, 40, 1040, 100), "5,000.00 TZS", isVisible = true)
            ),
            ScannedNode(
                id = "n_ribbon_1",
                target = UiTarget("n_ribbon_1", RectBounds(40, 120, 130, 165), "2.15x", isVisible = true)
            ),
            ScannedNode(
                id = "n_ribbon_2",
                target = UiTarget("n_ribbon_2", RectBounds(150, 120, 240, 165), "1.40x", isVisible = true)
            ),
            // Panel 1: clean idle BET button
            ScannedNode(
                id = "n_p1_stake",
                target = UiTarget(
                    nodeId = "n_p1_stake",
                    bounds = RectBounds(80, 960, 340, 1050),
                    text = "10.00",
                    className = "android.widget.EditText",
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                )
            ),
            ScannedNode(
                id = "n_p1_bet",
                target = UiTarget(
                    nodeId = "n_p1_bet",
                    bounds = RectBounds(420, 950, 980, 1120),
                    text = "BET 10.00 TZS",
                    className = "android.widget.Button",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            ),
            // Panel 2: CASH OUT button while Panel 1 still shows BET and no live multiplier
            ScannedNode(
                id = "n_p2_cashout",
                target = UiTarget(
                    nodeId = "n_p2_cashout",
                    bounds = RectBounds(420, 1320, 980, 1490),
                    text = "CASH OUT",
                    className = "android.widget.Button",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            )
        )

        val panel1Map = AccessibilityController.scanNodes(
            packageName = "com.android.chrome",
            nodes = nodes,
            nowMs = 2_000L,
            preferredBetPanelBounds = RectBounds(420, 950, 980, 1120)
        )

        assertNotNull(panel1Map.betButton)
        assertNull("Panel 2 Cash Out must not leak into Panel 1", panel1Map.cashOutButton)
        assertEquals(
            "Panel 2 Cash Out must not flip Panel 1 BETTING_OPEN to IN_FLIGHT",
            GamePhase.BETTING_OPEN,
            panel1Map.phase
        )
    }

    @Test
    fun betSequence_ocrBalanceJitterDuringOpenBetButton_doesNotFalselyConfirmBet() = runBlocking {
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false
        platform.hasCashOutButton = false
        platform.exposeDomBetButton = true
        platform.balance = 5000.0
        platform.acceptBetOnClick = false
        // Simulate noisy OCR balance dropping by >= 90% of stake right after tap while BET button stays enabled & no CANCEL appears
        platform.balanceAfterTapOverride = 4990.0

        val betSequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            timeProvider = { System.currentTimeMillis() }
        )
        val result = betSequence.execute(
            config = StrategyConfig(
                baseStake = 10.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            ),
            stake = 10.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(
                shouldBet = true,
                triggeredRuleName = "Every Round",
                reason = "Test"
            ),
            preferredBetBounds = platform.betBounds
        )

        assertFalse("OCR balance jitter during clean enabled BET button must NOT falsely confirm bet", result.confirmed)
        assertFalse(result.placed)
    }

    @Test
    fun lobbyAutoReturn_findsExactGameInDenseLobby_andTapsGameCard() {
        val recoveryManager = GameSessionRecoveryManager()
        val saved = GameSessionSnapshot(
            sessionActive = true,
            intentionallyStopped = false,
            wasAutomationRunning = true,
            platformPackage = "com.android.chrome",
            siteName = "SportyBet",
            gameTitle = "Aviator",
            gameId = "aviator",
            suspectedExitNormX = 0.5f,
            suspectedExitNormY = 0.5f,
            suspectedExitGameId = "aviator",
            recoveryState = GameRecoveryState.GAME_MISSING
        )

        // Generate 80 dummy targets (simulating a dense platform lobby with casino games, promos, sports)
        val dummyTargets = (1..80).map { i ->
            UiTarget(
                nodeId = "dummy_card_$i",
                bounds = RectBounds(20, 100 + i * 20, 200, 120 + i * 20),
                text = "Casino Game $i",
                isClickable = true,
                isVisible = true,
                isEnabled = true
            )
        }
        val aviatorCard = UiTarget(
            nodeId = "aviator_game_card",
            bounds = RectBounds(500, 900, 700, 1000), // Overlaps near center (0.5, 0.5)
            text = "Aviator\nSpribe",
            isClickable = true,
            isVisible = true,
            isEnabled = true
        )
        val lobbyMap = ScreenMap(
            timestampMs = 20_000L,
            packageName = "com.android.chrome",
            gameName = "Lobby",
            siteUrl = "SportyBet",
            platformScreenType = PlatformScreenType.GAME_LOBBY,
            clickableTargets = dummyTargets + aviatorCard,
            viewportBounds = RectBounds(0, 0, 1080, 1920)
        )

        val plan = recoveryManager.planReconnectionAction(
            saved = saved,
            map = lobbyMap,
            ownAppPackageName = "com.example",
            eventTimeMs = 20_000L
        )

        assertTrue("Plan must be TapTarget for Aviator card in lobby, got: $plan", plan is RecoveryActionPlan.TapTarget)
        val tapPlan = plan as RecoveryActionPlan.TapTarget
        assertTrue(
            "Target description must select Aviator card, got: ${tapPlan.description}",
            tapPlan.description.contains("Aviator", ignoreCase = true)
        )
        assertEquals("Target node must match Aviator card", "aviator_game_card", tapPlan.target.nodeId)
    }

    @Test
    fun bettingUnblocked_idleBetButtonNeverBlockedByGhostRoundLock_andWaitsForAcoReady() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.0
            )
        )
        platform.acceptBetOnClick = true
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false
        platform.balance = 5000.0

        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        val t0 = platform.currentTimeMs()
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        engine.handleScreenEvent(platform.buildMap(t0))
        assertEquals("Betting must wait until ACO is READY", 0, platform.betClickCount.get())

        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        engine.handleScreenEvent(platform.buildMap(t0 + 100L))
        assertEquals(
            "Once ACO is READY, bet must be placed (status=${engine.state.value.statusLine}, acoStatus=${engine.state.value.gameAutoCashOutStatus})",
            1,
            platform.betClickCount.get()
        )
    }
}
