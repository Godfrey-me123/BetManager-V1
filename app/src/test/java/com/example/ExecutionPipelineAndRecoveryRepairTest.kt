package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetSequence
import com.example.data.engine.GameSessionRecoveryManager
import com.example.data.engine.RecoveryActionPlan
import com.example.data.engine.StrategyDecision
import com.example.data.engine.StrategyEvaluator
import com.example.data.local.AuthoritativeProgression
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.GameRecoveryState
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.MultiplierRuleSubtype
import com.example.data.model.PatternComparator
import com.example.data.model.PatternCondition
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyGroup
import com.example.data.model.StrategyMode
import com.example.data.model.StrategyRule
import com.example.data.model.StrategyRuleType
import com.example.service.AutoTouchDriver
import com.example.service.DetectedCashOutTarget
import com.example.service.DetectedHandTarget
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExecutionPipelineAndRecoveryRepairTest {

    private class RepairFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "20.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var liveMultiplier: Double? = null
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.50, 1.40, 1.35)
        @Volatile var gameWindowFound: Boolean = true
        @Volatile var packageName: String = "com.betpawa.app"
        @Volatile var gameName: String = "Aviator"
        @Volatile var platformScreenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE
        @Volatile var autoCashOutState: SwitchState = SwitchState.ON
        @Volatile var autoCashOutTarget: Double? = 2.00
        @Volatile var rejectSetText: Boolean = false
        @Volatile var nowMs: Long = 10_000L

        val stakeBounds = RectBounds(100, 100, 300, 150)
        val betBounds = RectBounds(100, 160, 300, 220)
        val switchBounds = RectBounds(320, 100, 420, 150)
        val targetBounds = RectBounds(430, 100, 560, 150)
        val viewportBounds = RectBounds(0, 0, 1080, 1920)

        val betClickCount = AtomicInteger(0)
        val stakeSetTextCount = AtomicInteger(0)

        fun buildMap(ts: Long = currentTimeMs()): ScreenMap {
            if (!gameWindowFound) {
                return ScreenMap(
                    timestampMs = ts,
                    packageName = packageName,
                    gameName = gameName,
                    siteUrl = "betPawa",
                    platformHost = "betpawa.co.tz",
                    detectedGameId = null,
                    platformScreenType = platformScreenType,
                    phase = GamePhase.UNKNOWN,
                    viewportBounds = viewportBounds
                )
            }
            val stakeField = UiTarget(
                nodeId = "stake_field_1",
                viewId = "stake_input",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true
            )
            val betBtn = if (!betAcceptedByGame && phase == GamePhase.BETTING_OPEN) {
                UiTarget(
                    nodeId = "bet_button_1",
                    viewId = "bet_btn",
                    bounds = betBounds,
                    text = "BET",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val cancelBtn = if (betAcceptedByGame && phase == GamePhase.BETTING_OPEN) {
                UiTarget(
                    nodeId = "cancel_button_1",
                    viewId = "cancel_btn",
                    bounds = betBounds,
                    text = "CANCEL",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val switchNode = UiTarget(
                nodeId = "auto_switch_1",
                viewId = "auto_cashout_switch",
                bounds = switchBounds,
                text = "Auto Cash Out",
                isCheckable = true,
                isChecked = when (autoCashOutState) {
                    SwitchState.ON -> true
                    SwitchState.OFF -> false
                    SwitchState.UNREADABLE -> null
                },
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
            val targetNode = UiTarget(
                nodeId = "auto_target_1",
                viewId = "auto_cashout_target",
                bounds = targetBounds,
                text = autoCashOutTarget?.let { String.format(java.util.Locale.US, "%.2f", it) }.orEmpty(),
                isEditable = true,
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
            return ScreenMap(
                timestampMs = ts,
                packageName = packageName,
                gameName = gameName,
                siteUrl = "betPawa",
                platformHost = "betpawa.co.tz",
                detectedGameId = gameName.lowercase(),
                platformScreenType = platformScreenType,
                phase = phase,
                balance = balance,
                currency = "TZS",
                liveMultiplier = liveMultiplier,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                autoCashOutSwitchTarget = switchNode,
                autoCashOutTargetField = targetNode,
                autoCashOutState = autoCashOutState,
                autoCashOutStateSource = "ACCESSIBILITY",
                autoCashOutTarget = autoCashOutTarget,
                autoCashOutTargetSource = "ACCESSIBILITY",
                viewportBounds = viewportBounds,
                panelCount = 1,
                usingHandIndex = 1
            )
        }

        override fun currentTimeMs(): Long {
            nowMs += 5L
            return nowMs
        }

        override fun scanScreen(): ScreenMap = buildMap(currentTimeMs())
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap(currentTimeMs())
        override fun detectBetTargetAt(handBounds: RectBounds): DetectedHandTarget? = null
        override fun detectCashOutTargetAt(handBounds: RectBounds): DetectedCashOutTarget? = null
        override fun hasExternalWindowAt(bounds: RectBounds): Boolean = gameWindowFound
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget? = null
        override fun hasImeWindow(): Boolean = false
        override fun performFocus(nodeId: String): Boolean = nodeId.isNotBlank()

        override fun performSetText(nodeId: String, text: String): Boolean {
            if (nodeId == "stake_field_1") {
                stakeSetTextCount.incrementAndGet()
                if (rejectSetText) return false
                currentFieldText = text
                return true
            }
            if (nodeId == "auto_target_1") {
                autoCashOutTarget = text.replace("x", "", ignoreCase = true).replace(',', '.').trim().toDoubleOrNull()
                return true
            }
            return false
        }

        override fun performPaste(nodeId: String, text: String): Boolean = performSetText(nodeId, text)

        override fun performNodeClick(nodeId: String): Boolean {
            return when (nodeId) {
                "bet_button_1" -> {
                    betClickCount.incrementAndGet()
                    val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                    betAcceptedByGame = true
                    balance = balance?.let { it - staked }
                    true
                }
                "auto_switch_1" -> {
                    autoCashOutState = if (autoCashOutState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                    true
                }
                "auto_target_1" -> true
                else -> false
            }
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            if (y >= betBounds.top && y <= betBounds.bottom) {
                betClickCount.incrementAndGet()
                betAcceptedByGame = true
                return true
            }
            return true
        }

        override fun refreshNode(nodeId: String, expectedBounds: RectBounds?, preferredViewId: String?): UiTarget? {
            return when (nodeId) {
                "stake_field_1" -> UiTarget(
                    nodeId = "stake_field_1",
                    viewId = "stake_input",
                    bounds = stakeBounds,
                    text = currentFieldText,
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                )
                "bet_button_1" -> if (!betAcceptedByGame && phase == GamePhase.BETTING_OPEN) {
                    UiTarget(
                        nodeId = "bet_button_1",
                        viewId = "bet_btn",
                        bounds = betBounds,
                        text = "BET",
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null
                "auto_switch_1" -> UiTarget(
                    nodeId = "auto_switch_1",
                    viewId = "auto_cashout_switch",
                    bounds = switchBounds,
                    text = "Auto Cash Out",
                    isCheckable = true,
                    isChecked = autoCashOutState == SwitchState.ON,
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
                "auto_target_1" -> UiTarget(
                    nodeId = "auto_target_1",
                    viewId = "auto_cashout_target",
                    bounds = targetBounds,
                    text = autoCashOutTarget?.let { String.format(java.util.Locale.US, "%.2f", it) }.orEmpty(),
                    isEditable = true,
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
                else -> null
            }
        }

        override fun performGlobalBack(): Boolean = true
    }

    private lateinit var context: Context
    private lateinit var db: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: RepairFakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var engine: AutomationEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, db.betManagerDao())
        platform = RepairFakePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = Dispatchers.Unconfined,
            heartbeatIntervalMs = 60_000L,
            timeProvider = { platform.currentTimeMs() }
        )
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        engine = AutomationEngine(
            repository = repository,
            scope = scope,
            elapsedRealtimeProvider = { platform.nowMs }
        )
        engine.attachAccessibility(driver, scheduler)
    }

    @After
    fun tearDown() {
        engine.setAcoConfigRunningForTest(false)
        scheduler.stopHeartbeat()
        engine.stop("test cleanup")
        scope.cancel()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        db.close()
    }

    // 1. Prepared stake fast path reuses verified stake without redundant edit and emits all timing log labels
    @Test
    fun preparedStakeFastPath_reusesStakeAndLogsRequiredTimingFields() = runBlocking {
        val logs = mutableListOf<String>()
        val cfg = StrategyConfig(
            baseStake = 50.0,
            autoBalanceBaseStakeEnabled = false,
            bettingMode = BettingMode.BET_EVERY_ROUND,
            gameAutoCashOutEnabled = false
        )
        platform.currentFieldText = "50.00"
        driver.recordVerifiedPreparedStake(
            value = 50.0,
            text = "50.00",
            formattedStake = "50.00",
            fieldTarget = platform.buildMap().stakeField!!,
            progressionVersion = 3L,
            gameId = "aviator",
            packageName = "com.betpawa.app",
            sessionGeneration = 1L
        )
        val seq = BetSequence(
            driver = driver,
            scheduler = scheduler,
            timeProvider = { platform.currentTimeMs() },
            onLog = { _, title, detail -> logs.add("$title | $detail") }
        )
        val res = seq.execute(
            config = cfg,
            stake = 50.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "TestRule", "ok"),
            signalDetectedAtMs = platform.nowMs - 20L,
            signalQualifiedAtMs = platform.nowMs - 15L,
            executionRequestedAtMs = platform.nowMs - 10L,
            ownershipRequestedAtMs = platform.nowMs - 8L,
            ownershipAcquiredAtMs = platform.nowMs - 5L,
            authoritativeProgressionProvider = {
                AuthoritativeProgression(currentStake = 50.0, consecutiveLosses = 0, recoveryDeficit = 0.0, version = 3L)
            },
            gameId = "aviator",
            sessionPackage = "com.betpawa.app",
            sessionGeneration = 1L,
            preEditWaitMs = 0L
        )
        assertTrue(res.placed)
        assertTrue(res.confirmed)
        assertTrue(res.timings.usedPreparedStakeFastPath)
        assertEquals(0, platform.stakeSetTextCount.get())
        assertEquals(1, platform.betClickCount.get())
        assertTrue(res.timings.signalToTapTotalMs <= 4_000L)
        val summary = res.timings.stagesTimingSummary()
        listOf(
            "strategyToRequest=",
            "lockWait=",
            "preEditWait=",
            "stakeSync=",
            "readBack=",
            "layoutSettle=",
            "freshScan=",
            "progressionCheck=",
            "betTap=",
            "tapToConfirmation=",
            "totalSignalToTap="
        ).forEach { key ->
            assertTrue("Missing timing key $key in $summary", summary.contains(key))
        }
        assertTrue(logs.any { it.contains("totalSignalToTap=") })
    }

    // 2. Wrong/stale stake rejected before tap; changed progression version forces re-sync to new stake
    @Test
    fun stakePipeline_rejectsFailedEditAndResyncsOnProgressionVersionChange() = runBlocking {
        val cfg = StrategyConfig(
            baseStake = 20.0,
            autoBalanceBaseStakeEnabled = false,
            bettingMode = BettingMode.BET_EVERY_ROUND,
            gameAutoCashOutEnabled = false
        )
        platform.currentFieldText = "99.00"
        platform.rejectSetText = true
        val seqFail = BetSequence(driver, scheduler, { platform.currentTimeMs() }, { _, _, _ -> })
        val failRes = seqFail.execute(
            config = cfg,
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "Test", "ok"),
            authoritativeProgressionProvider = {
                AuthoritativeProgression(currentStake = 20.0, consecutiveLosses = 0, recoveryDeficit = 0.0, version = 1L)
            }
        )
        assertFalse(failRes.placed)
        assertEquals(0, platform.betClickCount.get())

        // Now progression version changes between initial read (v1, 20.0) and pre-click check (v2, 40.0)
        platform.rejectSetText = false
        platform.currentFieldText = "20.00"
        val authCalls = AtomicInteger(0)
        val seqResync = BetSequence(driver, scheduler, { platform.currentTimeMs() }, { _, _, _ -> })
        val resyncRes = seqResync.execute(
            config = cfg,
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "Test", "ok"),
            authoritativeProgressionProvider = {
                if (authCalls.incrementAndGet() == 1) {
                    AuthoritativeProgression(currentStake = 20.0, consecutiveLosses = 0, recoveryDeficit = 0.0, version = 1L)
                } else {
                    AuthoritativeProgression(currentStake = 40.0, consecutiveLosses = 1, recoveryDeficit = 20.0, version = 2L)
                }
            }
        )
        assertTrue("resyncRes failed: reason=${resyncRes.reason} stakeWanted=${resyncRes.stakeWanted} field=${platform.currentFieldText}", resyncRes.placed)
        assertEquals(40.0, resyncRes.stakeWanted, 0.01)
        assertEquals("40.00", platform.currentFieldText)
        assertEquals(1, platform.betClickCount.get())
    }

    // 3. Recovery planReconnectionAction: explicit wrong-game NavigateBack & browser URL win over blind coordinate fallback
    @Test
    fun recoveryPlan_prioritizesNavigationAndUrlOverCoordinateFallback() {
        val manager = GameSessionRecoveryManager()
        val vp = RectBounds(0, 0, 1080, 1920)
        val wrongGameSnap = GameSessionSnapshot(
            sessionActive = true,
            platformPackage = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteName = "betPawa",
            isBrowserPlatform = false,
            gameId = "aviator",
            gameTitle = "Aviator",
            recoveryState = GameRecoveryState.GAME_MISSING,
            suspectedExitNormX = 0.5f,
            suspectedExitNormY = 0.5f
        )
        val wrongGameMap = ScreenMap(
            timestampMs = 5_000L,
            packageName = "com.betpawa.app",
            gameName = "JetX",
            detectedGameId = "jetx",
            platformHost = "betpawa.co.tz",
            platformScreenType = PlatformScreenType.GAME_ACTIVE,
            viewportBounds = vp
        )
        val wrongPlan = manager.planReconnectionAction(wrongGameSnap, wrongGameMap, "com.example.betmanager", 5_000L)
        assertTrue("Expected NavigateBack on wrong game, got $wrongPlan", wrongPlan is RecoveryActionPlan.NavigateBack)

        val browserSnap = wrongGameSnap.copy(
            platformPackage = "com.android.chrome",
            platformHost = "sportybet.com",
            isBrowserPlatform = true,
            fullGameUrl = "https://www.sportybet.com/ke/games/aviator"
        )
        val otherPageMap = ScreenMap(
            timestampMs = 6_000L,
            packageName = "com.android.chrome",
            platformHost = "sportybet.com",
            platformScreenType = PlatformScreenType.GAME_LOBBY,
            viewportBounds = vp
        )
        val urlPlan = manager.planReconnectionAction(browserSnap, otherPageMap, "com.example.betmanager", 6_000L)
        assertTrue("Expected LaunchAppOrUrl before blind fallback, got $urlPlan", urlPlan is RecoveryActionPlan.LaunchAppOrUrl)

        // Coordinate fallback IS used only on native app with saved exit coordinates and no explicit nav target
        val fallbackSnap = wrongGameSnap.copy(recoveryAttemptCount = 1)
        val unknownSamePkgMap = ScreenMap(
            timestampMs = 7_000L,
            packageName = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            platformScreenType = PlatformScreenType.GAME_LOBBY,
            viewportBounds = vp
        )
        val fallbackPlan = manager.planReconnectionAction(fallbackSnap, unknownSamePkgMap, "com.example.betmanager", 7_000L)
        assertTrue("Expected coordinate fallback TapTarget, got $fallbackPlan", fallbackPlan is RecoveryActionPlan.TapTarget)
        assertEquals("fallback_game_card_coordinate", (fallbackPlan as RecoveryActionPlan.TapTarget).target.nodeId)

        // Never blind-tap on LOGIN_SCREEN
        val loginMap = unknownSamePkgMap.copy(platformScreenType = PlatformScreenType.LOGIN_SCREEN)
        val loginPlan = manager.planReconnectionAction(fallbackSnap, loginMap, "com.example.betmanager", 8_000L)
        assertFalse(loginPlan is RecoveryActionPlan.TapTarget)
    }

    // 4. Recovery exit & return restores same session, preserves stake & losses, clears blocking after confirmed return
    @Test
    fun recoveryExitAndReturn_preservesStakeLossesAndTriggersAcoReverification() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 25.0,
                autoBalanceBaseStakeEnabled = false,
                afterLoss = AfterLossMode.DOUBLE,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        repository.saveAuthoritativeProgression(currentStake = 50.0, consecutiveLosses = 1, recoveryDeficit = 25.0)
        engine.appLauncher = { _, _ -> true }
        engine.start()

        platform.nowMs = 10_000L
        engine.handleScreenEvent(platform.buildMap(10_000L))
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(50.0, engine.state.value.currentStake, 0.01)
        assertEquals(1, engine.state.value.consecutiveLosses)

        // Depart game with monotonic timestamps matching platform clock
        platform.gameWindowFound = false
        platform.packageName = "com.sec.android.app.launcher"
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        platform.nowMs = 11_500L
        engine.handleScreenEvent(platform.buildMap(11_500L))
        platform.nowMs = 14_000L
        val exitMap = platform.buildMap(14_000L)
        engine.handleScreenEvent(exitMap)
        if (engine.state.value.recoveryState == GameRecoveryState.GAME_MISSING) {
            val stepped = engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 16_000L)
            assertTrue("attemptGameReconnectionStep returned false; state=${engine.state.value.recoveryState} msg=${engine.state.value.recoveryStatusMessage}", stepped)
        }

        // Return to game
        platform.gameWindowFound = true
        platform.packageName = "com.betpawa.app"
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        platform.nowMs = 18_000L
        engine.handleScreenEvent(platform.buildMap(18_000L))

        assertEquals(GameRecoveryState.SESSION_ACTIVE, engine.state.value.recoveryState)
        assertEquals(AutoCashOutConfigStatus.SCAN_REQUIRED, engine.state.value.gameAutoCashOutStatus)
        assertEquals(50.0, engine.state.value.currentStake, 0.01)
        assertEquals(1, engine.state.value.consecutiveLosses)
        assertEquals(25.0, engine.state.value.recoveryDeficit, 0.01)
    }

    // 5. StrategyEvaluator populates IDs on early returns and normalizes float signature
    @Test
    fun strategyEvaluator_populatesIdsAndNormalizesThresholdSignature() {
        val ruleLowInvalid = StrategyRule(
            id = 11L,
            name = "Invalid Low",
            description = "",
            type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
            enabled = true,
            consecutiveCount = 0
        )
        val resInvalid = StrategyEvaluator.evaluateWithProgress(
            config = StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES),
            rules = listOf(ruleLowInvalid),
            recentRoundsNewestFirst = emptyList(),
            consumedSignatures = emptySet()
        )
        assertEquals(11L, resInvalid.primaryProgress.strategyDbId)

        val ruleCustom = StrategyRule(
            id = 12L,
            name = "Custom Short",
            description = "",
            type = StrategyRuleType.CUSTOM_PATTERN,
            enabled = true,
            customPattern = "B,B,B"
        )
        val resShort = StrategyEvaluator.evaluateWithProgress(
            config = StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES),
            rules = listOf(ruleCustom),
            recentRoundsNewestFirst = listOf(RoundRecord(roundId = "r1", crashMultiplier = 1.2, timestampMs = 1_000L)),
            consumedSignatures = emptySet()
        )
        assertEquals(12L, resShort.primaryProgress.strategyDbId)

        val ruleThresh = StrategyRule(
            id = 13L,
            name = "Thresh",
            description = "",
            type = StrategyRuleType.MULTIPLIER_THRESHOLD,
            enabled = true,
            thresholdMultiplier = 2.0
        )
        val resThresh = StrategyEvaluator.evaluateWithProgress(
            config = StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES),
            rules = listOf(ruleThresh),
            recentRoundsNewestFirst = listOf(RoundRecord(roundId = "r2", crashMultiplier = 1.5, timestampMs = 2_000L)),
            consumedSignatures = emptySet()
        )
        assertEquals("thresh_13_r2_1.50", resThresh.primaryProgress.triggerSignature)
    }

    // 6. Temporary ACO block does NOT consume a qualified strategy signal or wipe a valid prepared stake
    @Test
    fun temporaryAcoBlock_preservesSignalAndPreparedStake_thenBetsWhenReady() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        repository.insertRule(
            StrategyRule(
                name = "Two Lows",
                description = "2 consecutive lows",
                type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                enabled = true,
                thresholdMultiplier = 2.0,
                consecutiveCount = 2
            )
        )
        platform.currentFieldText = "20.00"
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.ribbonMultipliers = listOf(3.00, 4.00)

        engine.start()
        val firstMap = platform.buildMap(1_000L)
        engine.handleScreenEvent(firstMap)

        // Record a prepared stake and verify it survives ACO block while a live qualifying signal arrives
        val liveGen = engine.state.value.gameAutoCashOutSessionGeneration
        val preBlockCache = driver.recordVerifiedPreparedStake(
            value = 20.0,
            text = "20.00",
            formattedStake = "20.00",
            fieldTarget = firstMap.stakeField!!,
            progressionVersion = repository.getAuthoritativeProgression(20.0).version,
            gameId = "aviator",
            packageName = "com.betpawa.app",
            sessionGeneration = liveGen
        )
        assertNotNull(preBlockCache)
        engine.setAcoConfigRunningForTest(true)
        platform.ribbonMultipliers = listOf(1.20, 1.30, 3.00, 4.00)
        engine.handleScreenEvent(platform.buildMap(1_200L))
        assertEquals("Bet must execute immediately without waiting for ACO READY", 1, platform.betClickCount.get())
        val logs = repository.logsFlow.first()
        assertTrue(
            "Logs must never contain 'Blocked: Auto Cash Out'",
            logs.none {
                it.message.contains("Blocked: Auto Cash Out", ignoreCase = true) ||
                    it.details.contains("Blocked: Auto Cash Out", ignoreCase = true)
            }
        )

        // Independent ACO controller can still verify/configure READY once free
        engine.setAcoConfigRunningForTest(false)
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
    }

    // 7. Priority rule ordering: higher priority enabled rule is recorded with name & DB ID
    @Test
    fun enabledStrategyPriority_recordsCorrectRuleNameAndId() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = false
            )
        )
        val lowPrioId = repository.insertRule(
            StrategyRule(
                name = "LowPriorityRule",
                description = "",
                type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                enabled = true,
                thresholdMultiplier = 2.0,
                consecutiveCount = 2,
                priority = 10
            )
        )
        val highPrioId = repository.insertRule(
            StrategyRule(
                name = "HighPriorityRule",
                description = "",
                type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                enabled = true,
                thresholdMultiplier = 2.0,
                consecutiveCount = 2,
                priority = 1
            )
        )
        assertTrue(highPrioId != lowPrioId)
        val rules = repository.getRules()
        val eval = StrategyEvaluator.evaluateFromMultipliers(
            config = repository.getConfig(),
            rules = rules,
            multipliersNewestFirst = listOf(1.20, 1.30),
            consumedSignatures = emptySet()
        )
        assertTrue(eval.decision.shouldBet)
        assertEquals("HighPriorityRule", eval.decision.triggeredRuleName)
        assertEquals(highPrioId, eval.decision.strategyDbId)
    }

    // 8. Custom pattern strategy is evaluated and triggers without needing legacy rules
    @Test
    fun customPatternStrategy_triggersAndRecordsName() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = false
            )
        )
        val custom = CustomPatternStrategy(
            name = "CustomTwoBlues",
            targetGameId = "ALL",
            strategyGroup = StrategyGroup.MULTIPLIER_INTERVAL,
            strategyMode = StrategyMode.STRATEGY_A_CONSECUTIVE_LOWS,
            multiplierRuleSubtype = MultiplierRuleSubtype.LOW_MULTIPLIER,
            isEnabled = true,
            belowThresholdY = 2.0,
            belowConsecutiveCount = 2,
            conditionsJson = CustomPatternStrategy.serializeConditions(
                listOf(
                    PatternCondition(
                        comparator = PatternComparator.LESS_THAN,
                        threshold = 2.0,
                        consecutiveRounds = 2
                    )
                )
            ),
            sortOrder = 0
        )
        val savedId = repository.saveCustomStrategy(custom)
        assertTrue(savedId > 0L)

        platform.currentFieldText = "20.00"
        platform.ribbonMultipliers = listOf(3.00, 4.00)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertEquals(0, platform.betClickCount.get())

        // Feed two consecutive new low crashes
        platform.ribbonMultipliers = listOf(1.30, 1.40, 3.00, 4.00)
        engine.handleScreenEvent(platform.buildMap(2_000L))
        assertEquals(1, platform.betClickCount.get())
        val logs = repository.logsFlow.first()
        assertTrue(logs.any { it.message.contains("CustomTwoBlues") || it.details.contains("CustomTwoBlues") })
    }
}
