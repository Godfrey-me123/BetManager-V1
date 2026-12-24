package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetSequence
import com.example.data.engine.StakeCalculator
import com.example.data.engine.StrategyDecision
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.CrashColorCategory
import com.example.data.model.CrashRecord
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.MultiplierRecord
import com.example.data.model.NotificationDeliveryStatus
import com.example.data.model.NotificationHistoryRecord
import com.example.data.model.PatternOccurrenceRecord
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyGroup
import com.example.data.model.StrategyMode
import com.example.data.model.StrategyNotificationType
import com.example.data.model.StrategyRule
import com.example.data.model.StrategyRuleType
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.ClickOutcome
import com.example.service.DriverPlatform
import com.example.service.FloatingHandsOverlayManager
import com.example.service.GamePhase
import com.example.service.GestureDispatchStatus
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.StakeSyncResult
import com.example.service.SwitchState
import com.example.service.TouchActionType
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ControlledImprovementTask4To14Test {

    private class FakeTaskPlatform : DriverPlatform {
        override val ownPackageName: String = "com.example"
        override val preferRealTouchGesture: Boolean = true

        val stakeBounds = RectBounds(100, 900, 320, 980)
        val betBounds = RectBounds(340, 900, 620, 1020)
        val cancelBounds = RectBounds(340, 900, 620, 1020)
        val cashOutBounds = RectBounds(340, 900, 620, 1020)

        var phase: GamePhase = GamePhase.BETTING_OPEN
        var balance: Double? = 5000.0
        var liveMultiplier: Double? = null
        var ribbon: List<Double> = listOf(2.5, 1.3)
        var currentFieldText: String = "1.50"
        var hasCancelButton: Boolean = false
        var hasCashOutButton: Boolean = false
        var winBannerAmount: Double? = null
        var cashedOutMultiplier: Double? = null
        var acceptBetOnClick: Boolean = true
        var dedupStakeOnBet: Boolean = true
        var scanScreenCount: AtomicInteger = AtomicInteger(0)
        var betClickCount: AtomicInteger = AtomicInteger(0)
        var nodeClickFallbackCount: AtomicInteger = AtomicInteger(0)
        var gestureStatusToReturn: GestureDispatchStatus = GestureDispatchStatus.COMPLETED
        var lastGestureDurationMs: Long = -1L
        var refreshedNodeText: String? = null
        var refreshedNodeCount: AtomicInteger = AtomicInteger(0)
        var focusInputTarget: UiTarget? = null
        var simulatedNowMs: Long = 1_000_000L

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
            val betTarget = if (phase == GamePhase.BETTING_OPEN && !hasCancelButton) {
                UiTarget("bet_btn_1", betBounds, "BET", isEnabled = true, isVisible = true, isClickable = true)
            } else {
                null
            }
            val cancelTarget = if (hasCancelButton) {
                UiTarget("cancel_btn_1", cancelBounds, "CANCEL", isEnabled = true, isVisible = true, isClickable = true)
            } else {
                null
            }
            val cashTarget = if (hasCashOutButton) {
                UiTarget("cash_btn_1", cashOutBounds, "CASHOUT", isEnabled = true, isVisible = true, isClickable = true)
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
                liveMultiplier = liveMultiplier,
                lastCrashMultiplier = ribbon.firstOrNull(),
                ribbonMultipliers = ribbon,
                stakeField = stakeTarget,
                betButton = betTarget,
                cancelButton = cancelTarget,
                cashOutButton = cashTarget,
                cashedOutMultiplier = cashedOutMultiplier,
                winBannerAmount = winBannerAmount,
                autoCashOutState = SwitchState.OFF,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap {
            scanScreenCount.incrementAndGet()
            simulatedNowMs += 10L
            return buildMap(simulatedNowMs)
        }

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? {
            if (editableOnly) return buildMap().stakeField
            return buildMap().betButton
        }

        override fun findFocusedInput(): UiTarget? =
            focusInputTarget ?: UiTarget(
                nodeId = "stake_field_1",
                bounds = stakeBounds,
                text = currentFieldText,
                viewId = "stake_input",
                isEditable = true,
                isEnabled = true,
                isVisible = true,
                isFocused = true
            )

        override fun refreshNode(
            nodeId: String,
            expectedBounds: RectBounds?,
            preferredViewId: String?
        ): UiTarget? {
            refreshedNodeCount.incrementAndGet()
            val textOverride = refreshedNodeText ?: return null
            return UiTarget(
                nodeId = nodeId,
                bounds = expectedBounds ?: stakeBounds,
                text = textOverride,
                viewId = preferredViewId ?: "stake_input",
                isEditable = true,
                isEnabled = true,
                isVisible = true,
                isFocused = true
            )
        }

        override fun hasImeWindow(): Boolean = false
        override fun performNodeClick(nodeId: String): Boolean {
            nodeClickFallbackCount.incrementAndGet()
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
            lastGestureDurationMs = durationMs
            betClickCount.incrementAndGet()
            if (gestureStatusToReturn == GestureDispatchStatus.COMPLETED && acceptBetOnClick) {
                hasCancelButton = true
                if (dedupStakeOnBet) {
                    val stakeVal = currentFieldText.toDoubleOrNull() ?: 0.0
                    balance = balance?.minus(stakeVal)
                }
            }
            return gestureStatusToReturn
        }

        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = simulatedNowMs
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: FakeTaskPlatform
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
        platform = FakeTaskPlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = AutomationEngine(repository, scope = engineScope)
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

    private suspend fun seedHistoryStrategiesAndTodayProfit(now: Long) {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 1.50,
                startingBalance = 5000.0,
                baseStakePercentage = 0.03,
                balanceGrowthRecalcPercentage = 20.0,
                balanceDropRecalcPercentage = 40.0,
                autoBalanceBaseStakeEnabled = true,
                minPermittedBaseStake = 1.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES
            )
        )
        database.betManagerDao().insertRules(
            listOf(
                StrategyRule(
                    id = 10L,
                    name = "Legacy Blue Rule",
                    description = "1 consecutive low",
                    type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                    consecutiveCount = 1,
                    thresholdMultiplier = 2.0,
                    enabled = true,
                    priority = 1
                )
            )
        )
        repository.saveCustomStrategy(
            CustomPatternStrategy(
                id = 20L,
                name = "Saved Strat",
                strategyGroup = StrategyGroup.TIME_INTERVAL,
                strategyMode = StrategyMode.STRATEGY_B_BIG_INTERVALS,
                bigMultiplierThreshold = 10.0,
                postBigWaitMinutes = 2,
                targetGameId = "aviator",
                isEnabled = true,
                sortOrder = 0
            )
        )
        repository.saveCalibratedHandBounds(300, 900, 500, 1000)
        repository.recordRound(
            RoundRecord(
                roundId = "R-TODAY",
                timestampMs = now,
                crashMultiplier = 2.50,
                stakePlaced = 20.0,
                targetMultiplier = 2.0,
                won = true,
                profitDelta = 20.0,
                strategyName = "Saved Strat",
                siteName = "SportyBet"
            )
        )
        repository.insertConfirmedCrashIfAbsent(
            CrashRecord(
                gameId = "aviator",
                gameName = "Aviator",
                sessionId = "s1",
                roundIdentifier = "c1",
                multiplier = 1.45,
                detectedColorHex = "#3498DB",
                colorCategory = CrashColorCategory.Blue,
                crashTimestamp = now - 5000L,
                hourStartTimestamp = now - 5000L,
                dedupKey = "c_1"
            ),
            MultiplierRecord(
                gameId = "aviator",
                sessionId = "s1",
                roundId = "c1",
                multiplier = 1.45,
                observationTimestampMs = now - 5000L,
                crashTimestamp = now - 5000L,
                platform = "SportyBet",
                dedupKey = "c_1"
            )
        )
        repository.recordPatternOccurrence(
            PatternOccurrenceRecord(
                occurrenceKey = "occ_hist",
                strategyId = 20L,
                strategyName = "Saved Strat",
                gameId = "aviator",
                gameName = "Aviator",
                patternType = "CUSTOM",
                triggerTimestampMs = now - 5000L,
                hourStartTimestamp = now - 5000L,
                detailsSummary = "Triggered",
                firstMatchedTimestampMs = now - 5000L
            )
        )
        database.betManagerDao().insertNotificationHistory(
            NotificationHistoryRecord(
                strategyId = 20L,
                strategyName = "Saved Strat",
                notificationType = StrategyNotificationType.STRATEGY_REACHED,
                title = "Ready",
                message = "Test alert",
                timestampMs = now - 4000L,
                deliveryStatus = NotificationDeliveryStatus.DELIVERED
            )
        )
        repository.saveAuthoritativeProgression(currentStake = 6.0, consecutiveLosses = 2, recoveryDeficit = 4.5)
    }

    // Task 4 (6): Clear History preserves today's profit, strategies, rules, settings, progression; clears recorded history/logs
    @Test
    fun task4_clearHistoryPreservesProfitStrategiesSettingsProgressionAndClearsRecordedData() = runBlocking {
        val now = System.currentTimeMillis()
        seedHistoryStrategiesAndTodayProfit(now)
        engine.syncStakeWithConfig(resetProgression = false)

        val cleared = engine.clearHistory()
        assertTrue(cleared)

        assertTrue(repository.getCrashRecords().isEmpty())
        assertTrue(repository.getMultiplierRecords().isEmpty())
        assertTrue(database.betManagerDao().getPatternOccurrences().isEmpty())
        assertTrue(database.betManagerDao().observeNotificationHistory().first().isEmpty())

        // Preserved items:
        assertEquals(20.0, repository.getTodayProfit(), 0.001)
        assertEquals(1, repository.getCustomStrategies().size)
        assertEquals(1, repository.getRules().size)
        assertEquals(RectBounds(300, 900, 500, 1000), repository.getCalibratedHandBounds())
        val auth = repository.getAuthoritativeProgression(1.5)
        assertEquals(2, auth.consecutiveLosses)
        assertEquals(6.0, auth.currentStake, 0.001)
        assertEquals(4.5, auth.recoveryDeficit, 0.001)
    }

    // Task 4 (7): Restart Session resets session/progression/stake to starting balance %, preserves strategies, rules, settings, calibration & today's profit
    @Test
    fun task4_restartSessionResetsSessionAndProgressionWhilePreservingStrategiesSettingsAndTodayProfit() = runBlocking {
        val now = System.currentTimeMillis()
        seedHistoryStrategiesAndTodayProfit(now)
        repository.saveCurrentCalculatedBaseStake(3.0)
        repository.saveLastAcceptedBalanceReference(10000.0)
        engine.syncStakeWithConfig(resetProgression = false)

        val restarted = engine.restartSession()
        assertTrue(restarted)

        val expectedInitialBase = StakeCalculator.calculatePercentageBaseStake(5000.0, 0.03)
        assertEquals(1.50, expectedInitialBase, 0.001)
        val auth = repository.getAuthoritativeProgression(expectedInitialBase)
        assertEquals(0, auth.consecutiveLosses)
        assertEquals(0.0, auth.recoveryDeficit, 0.001)
        assertEquals(1.50, auth.currentStake, 0.001)
        assertEquals(5000.0, repository.getLastAcceptedBalanceReference() ?: 0.0, 0.001)
        assertEquals(1.50, repository.getCurrentCalculatedBaseStake() ?: 0.0, 0.001)
        assertTrue(repository.getCrashRecords().isEmpty())
        assertTrue(database.betManagerDao().getPatternOccurrences().isEmpty())

        // Preserved items:
        assertEquals(20.0, repository.getTodayProfit(), 0.001)
        assertEquals(1, repository.getCustomStrategies().size)
        assertEquals(1, repository.getRules().size)
        assertEquals(RectBounds(300, 900, 500, 1000), repository.getCalibratedHandBounds())
    }

    // Task 4 (8): Active bet or pending settlement blocks both Clear History and Restart Session
    @Test
    fun task4_clearHistoryAndRestartSessionRefuseDuringActiveOrPendingBet() = runBlocking {
        repository.saveConfig(StrategyConfig(baseStake = 1.50, bettingMode = BettingMode.BET_EVERY_ROUND))
        platform.acceptBetOnClick = true
        platform.phase = GamePhase.BETTING_OPEN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)
        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 50L))
        assertEquals(1, platform.betClickCount.get())

        // Now activeBet is live -> both must refuse
        assertFalse("Clear History must refuse during active bet", engine.clearHistory())
        assertFalse("Restart Session must refuse during active bet", engine.restartSession())
    }

    // Task 5 (9, 10, 11): Percentage base stake, +20% growth recalculation, -40% drop with 1 TSh max downward protection & min floor
    @Test
    fun task5_balancePercentageGrowthRecalculationAndDownwardDropProtection() {
        val initial = StakeCalculator.calculatePercentageBaseStake(5000.0, 0.03)
        assertEquals(1.50, initial, 0.001)

        val growthPct = StakeCalculator.computeGrowthPercentage(6000.0, 5000.0)
        assertEquals(20.0, growthPct, 0.001)
        val grownStake = StakeCalculator.calculatePercentageBaseStake(6000.0, 0.03)
        assertEquals(1.80, grownStake, 0.001)

        // Drop from 10000 (stake 3.00) down 40% to 6000 (raw 1.80 -> -1.20) -> max 1 TSh reduction gives 2.00
        val dropPct = StakeCalculator.computeDropPercentage(6000.0, 10000.0)
        assertEquals(40.0, dropPct, 0.001)
        val rawDropped = StakeCalculator.calculatePercentageBaseStake(6000.0, 0.03)
        val protectedStake = StakeCalculator.applyDownwardStakeProtection(
            calculatedStake = rawDropped,
            currentBaseStake = 3.00,
            minPermittedBaseStake = 1.0
        )
        assertEquals(2.00, protectedStake, 0.001)

        // Min floor protection (1.50 dropping to 0.40 -> clamped at minPermittedBaseStake 1.0)
        val floored = StakeCalculator.applyDownwardStakeProtection(
            calculatedStake = 0.40,
            currentBaseStake = 1.50,
            minPermittedBaseStake = 1.0
        )
        assertEquals(1.00, floored, 0.001)
    }

    // Task 5 (12): +20% growth or -40% drop during active recovery is deferred and applied post-recovery on win reset
    @Test
    fun task5_balanceRecalculationDuringRecoveryIsDeferredUntilRecoveryEnds() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 1.50,
                startingBalance = 5000.0,
                baseStakePercentage = 0.03,
                balanceGrowthRecalcPercentage = 20.0,
                balanceDropRecalcPercentage = 40.0,
                autoBalanceBaseStakeEnabled = true,
                minPermittedBaseStake = 1.0,
                afterLoss = AfterLossMode.DOUBLE,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                cashOutTarget = 2.0
            )
        )
        repository.saveCurrentCalculatedBaseStake(1.50)
        repository.saveLastAcceptedBalanceReference(5000.0)

        platform.balance = 5000.0
        platform.currentFieldText = "1.50"
        platform.phase = GamePhase.BETTING_OPEN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        // Bet 1: 1.50
        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 50L))
        assertEquals(1, platform.betClickCount.get())

        // Crash at 1.20x -> Loss 1 -> recovery active (stake 3.00)
        platform.phase = GamePhase.CRASHED
        platform.hasCancelButton = false
        platform.ribbon = listOf(1.20, 2.50, 1.30)
        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 500L))
        assertEquals(1, engine.state.value.consecutiveLosses)
        assertEquals(3.00, engine.state.value.currentStake, 0.001)

        // Balance surges to 6500 (+30% >= +20% growth threshold) DURING recovery -> must DEFER recalculation!
        platform.balance = 6500.0
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 900L))
        assertEquals("Base stake recalc must defer during active recovery", 1.50, repository.getCurrentCalculatedBaseStake() ?: 0.0, 0.001)
        // Bet 2 uses recovery stake 3.00
        assertEquals(2, platform.betClickCount.get())
        assertEquals("3.00", platform.currentFieldText)

        // Bet 2 wins with cashout banner -> recovery resets and deferred growth (6506 * 0.03% = 1.95) applies now!
        platform.phase = GamePhase.CRASHED
        platform.hasCancelButton = false
        platform.cashedOutMultiplier = 2.0
        platform.winBannerAmount = 6.0
        platform.balance = 6506.0
        platform.ribbon = listOf(2.50, 1.20, 2.50)
        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 1400L))

        assertEquals(0, engine.state.value.consecutiveLosses)
        val expectedPostRecoveryBase = StakeCalculator.calculatePercentageBaseStake(6506.0, 0.03)
        assertEquals(expectedPostRecoveryBase, engine.state.value.currentStake, 0.01)
        assertEquals(expectedPostRecoveryBase, repository.getCurrentCalculatedBaseStake() ?: 0.0, 0.01)
    }

    // Task 6 (13, 14, 15, 16): Fail-closed safety stops (invalid balance, insufficient balance, invalid min>max, blocked reconnect)
    @Test
    fun task6_failClosedSafetyStopsAndReconnectBlock() = runBlocking {
        // 13. Invalid / unreadable live balance before bet
        repository.saveConfig(StrategyConfig(baseStake = 5.0, minStake = 1.0, maxStake = 100.0, bettingMode = BettingMode.BET_EVERY_ROUND))
        platform.balance = null
        platform.phase = GamePhase.BETTING_OPEN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)
        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 50L))
        assertFalse("Must fail-closed stop when live balance is unreadable before bet", engine.state.value.isRunning)
        assertTrue(repository.isStoppedInvalidBalanceOrStake())
        assertEquals(0, platform.betClickCount.get())

        // 16. Reconnect auto-resume must remain blocked while safety stop flag is set
        engine.start(fromReconnect = true)
        delay(60)
        assertFalse("Reconnect auto-resume must stay blocked under safety stop", engine.state.value.isRunning)

        // 14. Insufficient balance (balance < stake)
        repository.saveConfig(StrategyConfig(baseStake = 50.0, minStake = 1.0, maxStake = 100.0, bettingMode = BettingMode.BET_EVERY_ROUND))
        platform.balance = 10.0
        engine.start(fromReconnect = false) // Explicit user start clears flag
        delay(80)
        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 100L))
        assertFalse("Must stop when balance < stake", engine.state.value.isRunning)
        assertTrue(engine.state.value.statusLine.contains("Safety", ignoreCase = true))
        assertEquals(0, platform.betClickCount.get())

        // 15. Invalid stake config (minStake > maxStake) fails closed at start()
        repository.saveConfig(StrategyConfig(baseStake = 5.0, minStake = 50.0, maxStake = 10.0, bettingMode = BettingMode.BET_EVERY_ROUND))
        platform.balance = 5000.0
        engine.start(fromReconnect = false)
        delay(80)
        assertFalse("Must stop immediately on invalid minStake > maxStake", engine.state.value.isRunning)
        assertTrue(repository.isStoppedInvalidBalanceOrStake())
    }

    // Task 7 (17): verifyStakeImmediatelyBeforeTap verifies via refreshNode/focused without full scan & rejects stale knownLiveField/mismatch
    @Test
    fun task7_preTapStakeVerificationUsesLiveRefreshWithoutFullScan() {
        val target = UiTarget("stake_field_1", platform.stakeBounds, "1.50", viewId = "stake_input", isEditable = true, isEnabled = true, isVisible = true)
        platform.refreshedNodeText = "1.50"
        platform.scanScreenCount.set(0)

        val okRes = driver.verifyStakeImmediatelyBeforeTap(
            fieldTarget = target,
            expectedValue = 1.50,
            tolerance = 0.05,
            syncResult = StakeSyncResult(true, readBackText = "1.50", readBackValue = 1.50),
            requireLiveReadBack = true
        )
        assertTrue(okRes.verified)
        assertEquals(1, platform.refreshedNodeCount.get())
        assertEquals("Pre-tap live verification must never invoke full screen scan", 0, platform.scanScreenCount.get())

        // Even if caller passes a matching knownLiveField, if live node shows wrong stake, reject!
        platform.refreshedNodeText = "99.00"
        val badRes = driver.verifyStakeImmediatelyBeforeTap(
            fieldTarget = target,
            expectedValue = 1.50,
            tolerance = 0.05,
            syncResult = StakeSyncResult(true, readBackText = "1.50", readBackValue = 1.50),
            requireLiveReadBack = true,
            knownLiveField = target.copy(text = "1.50")
        )
        assertFalse(badRes.verified)
        assertEquals(0, platform.scanScreenCount.get())
    }

    // Task 8 (18): Fast-path polling in setVerifiedNumericField avoids full-tree scan and uses refreshNode/focus
    @Test
    fun task8_fastPollingUsesRefreshNodeWithoutFullTreeScan() = runBlocking {
        val target = UiTarget("stake_field_1", platform.stakeBounds, "5.00", viewId = "stake_input", isEditable = true, isEnabled = true, isVisible = true)
        platform.refreshedNodeText = "2.50"
        platform.scanScreenCount.set(0)

        val entry = driver.setVerifiedNumericField(
            fieldBounds = platform.stakeBounds,
            initialTarget = target,
            expectedValue = 2.50,
            formattedText = "2.50",
            fastOnly = true
        )
        assertTrue(entry.success)
        assertEquals(2.50, entry.readBackValue ?: 0.0, 0.001)
        assertEquals("Fast polling must NOT run full scanScreen()", 0, platform.scanScreenCount.get())
    }

    // Task 9 (19): confirmBetPlacement triggers immediate poll-1 OCR check on IN_FLIGHT and breaks as stage-out without waiting for poll 2
    @Test
    fun task9_confirmBetPlacementRunsImmediatePoll1OcrCheckOnInFlightStageOut() = runBlocking {
        platform.acceptBetOnClick = false
        val pollCounter = AtomicInteger(0)
        val ocrAtScan = mutableListOf<Int>()
        val countingPlatform = object : DriverPlatform by platform {
            override fun scanScreen(): ScreenMap {
                val c = pollCounter.incrementAndGet()
                // Call 1 = PRE_BET_S2 (BETTING_OPEN), Call >= 2 = CONFIRM_S3 poll 1 (IN_FLIGHT)
                if (c >= 2) {
                    platform.phase = GamePhase.IN_FLIGHT
                }
                return platform.buildMap(platform.simulatedNowMs + c * 20L)
            }

            override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = scanScreen()
        }
        val d2 = AutoTouchDriver(countingPlatform)
        val s2 = ScanScheduler(
            platform = countingPlatform,
            ocrEnricher = { map ->
                ocrAtScan.add(pollCounter.get())
                map
            }
        )
        val seq2 = BetSequence(d2, s2, onLog = { _, _, _ -> })
        val cfg = StrategyConfig(baseStake = 1.50, bettingMode = BettingMode.BET_EVERY_ROUND)

        val result = seq2.execute(
            config = cfg,
            stake = 1.50,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "Test", "Open")
        )

        assertFalse(result.confirmed)
        assertTrue(result.tapDispatched)
        assertTrue("Expected immediate stage-out reason", result.reason.contains("stage out", ignoreCase = true))
        // Call 1 = PRE_BET_S2, Call 2 = Confirm Poll 1 (skipOcr=true) -> sees IN_FLIGHT -> immediately runs Poll 1 OCR (Call 3), then breaks!
        assertTrue("Expected poll-1 immediate OCR + break (scans=${pollCounter.get()}, ocr=$ocrAtScan)", pollCounter.get() <= 3 && ocrAtScan.isNotEmpty())
    }

    // Task 10 (20): onAccessibilityInterrupt keeps running state and heartbeat alive
    @Test
    fun task10_accessibilityInterruptKeepsRunningAndMonitoringAlive() = runBlocking {
        repository.saveConfig(StrategyConfig(baseStake = 1.50, bettingMode = BettingMode.USE_STRATEGY_RULES))
        platform.phase = GamePhase.IN_FLIGHT
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)
        assertTrue(engine.state.value.isRunning)

        engine.onAccessibilityInterrupt("system transient interrupt")
        delay(40)

        assertTrue("Engine must remain running across onInterrupt()", engine.state.value.isRunning)
        assertFalse(engine.state.value.monitorStatusLabel.equals("Reconnecting", ignoreCase = true))
    }

    // Task 11 (21): Timed-out gesture callback releases gestureMutex, skips performNodeClick, returns UNCERTAIN_TIMEOUT / TAP_UNCERTAIN
    @Test
    fun task11_timedOutGestureReleasesMutexSkipsFallbackAndLocksRoundAsTapUncertain() = runBlocking {
        val target = UiTarget("bet_btn_1", platform.betBounds, "BET", isEnabled = true, isVisible = true, isClickable = true)
        platform.gestureStatusToReturn = GestureDispatchStatus.UNCERTAIN_TIMEOUT
        platform.nodeClickFallbackCount.set(0)

        val clickRes = driver.clickTarget(target, actionType = TouchActionType.BET_TAP)
        assertEquals(ClickOutcome.UNCERTAIN_TIMEOUT, clickRes.outcome)
        assertEquals(50L, platform.lastGestureDurationMs)
        assertEquals("Timed-out gesture must NEVER fall back to performNodeClick", 0, platform.nodeClickFallbackCount.get())

        // Verify mutex was released by performing another gesture immediately after
        platform.gestureStatusToReturn = GestureDispatchStatus.COMPLETED
        val nextTap = driver.tapCoordinates(100f, 100f, allowDebounceSkip = false, actionType = TouchActionType.BET_TAP)
        assertEquals(ClickOutcome.TAPPED_GESTURE, nextTap.outcome)

        // Now verify full engine flow with UNCERTAIN_TIMEOUT locks the round as TAP_UNCERTAIN without retry
        platform.gestureStatusToReturn = GestureDispatchStatus.UNCERTAIN_TIMEOUT
        platform.betClickCount.set(0)
        repository.saveConfig(StrategyConfig(baseStake = 1.50, bettingMode = BettingMode.BET_EVERY_ROUND))
        platform.phase = GamePhase.BETTING_OPEN
        platform.hasCancelButton = false
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        delay(80)

        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 50L))
        assertEquals(1, platform.betClickCount.get())

        // Another scan on the same open round must NOT retry the uncertain bet
        engine.handleScreenEvent(platform.buildMap(platform.currentTimeMs() + 80L))
        assertEquals("Round must remain locked after UNCERTAIN_TIMEOUT", 1, platform.betClickCount.get())
    }

    // Task 12 (22): Conditional overlay pass-through helper + 50ms BET tap duration
    @Test
    fun task12_conditionalOverlayOverlapHelperAndBetTapDuration() {
        val overlayRects = listOf(RectBounds(50, 50, 150, 150))
        assertFalse(FloatingHandsOverlayManager.rectOverlapsPoint(overlayRects, 450f, 950f, marginPx = 12))
        assertTrue(FloatingHandsOverlayManager.rectOverlapsPoint(overlayRects, 100f, 100f, marginPx = 12))
        assertTrue(FloatingHandsOverlayManager.rectOverlapsPoint(overlayRects, 158f, 150f, marginPx = 12))
    }

    // Task 13 (23): ScanScheduler slows heartbeat when GAME_MISSING and recovery is inactive
    @Test
    fun task13_scanSchedulerThrottlesHeartbeatDuringGameMissing(): Unit = runBlocking {
        var gameMissingFlag = true
        var recoveryFlag = false
        val scanTimes = mutableListOf<Long>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val fastScheduler = ScanScheduler(platform, heartbeatIntervalMs = 1500L)

        // With recovery=false & missingGame=true & missingGameIntervalMs=3200ms (min clamped 3000ms),
        // delaying 600ms must produce 0 scans (throttled), whereas if recovering=true with 350ms it produces >= 1 scan.
        fastScheduler.startHeartbeat(
            scope = scope,
            intervalMs = 1500L,
            activeRecoveryProvider = { recoveryFlag },
            recoveryIntervalMs = 350L,
            missingGameProvider = { gameMissingFlag },
            missingGameIntervalMs = 3200L,
            onHeartbeatScan = { scanTimes.add(System.currentTimeMillis()) }
        )
        delay(600L)
        assertEquals("Missing game must throttle heartbeat (>=3000ms)", 0, scanTimes.size)
        fastScheduler.stopHeartbeat()

        // Active recovery must override slow interval and pulse fast (~350ms)
        recoveryFlag = true
        fastScheduler.startHeartbeat(
            scope = scope,
            intervalMs = 1500L,
            activeRecoveryProvider = { recoveryFlag },
            recoveryIntervalMs = 350L,
            missingGameProvider = { gameMissingFlag },
            missingGameIntervalMs = 3200L,
            onHeartbeatScan = { scanTimes.add(System.currentTimeMillis()) }
        )
        delay(550L)
        fastScheduler.stopHeartbeat()
        assertTrue("Active recovery must use fast heartbeat interval even if gameMissingFlag=true", scanTimes.isNotEmpty())
        scope.coroutineContext[Job]!!.cancelAndJoin()
    }
}
