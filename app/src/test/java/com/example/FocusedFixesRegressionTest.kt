package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetSequence
import com.example.data.engine.GameSessionRecoveryManager
import com.example.data.engine.LiveCrashSample
import com.example.data.engine.RecoveryActionPlan
import com.example.data.engine.StrategyDecision
import com.example.data.engine.StrategyEvaluator
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.GameRecoveryState
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.LogCategory
import com.example.data.model.PatternComparator
import com.example.data.model.PatternCondition
import com.example.data.model.StrategyConfig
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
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
class FocusedFixesRegressionTest {

    private class FocusedPlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "20.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.40, 1.30, 3.20)
        @Volatile var lastCrashMultiplier: Double? = 1.40
        @Volatile var packageName: String = "com.betpawa.app"
        @Volatile var gameName: String = "Aviator"
        @Volatile var siteUrl: String = "betPawa"
        @Volatile var fullUrl: String? = "https://www.betpawa.co.tz/casino/aviator"
        @Volatile var platformHost: String? = "betpawa.co.tz"
        @Volatile var detectedGameId: String? = null
        @Volatile var platformScreenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE
        @Volatile var gameWindowVisible: Boolean = true
        @Volatile var exposeStakeField: Boolean = true
        @Volatile var imeWindowOpen: Boolean = false
        @Volatile var dismissImeOnGlobalBack: Boolean = true
        @Volatile var autoCashOutState: SwitchState = SwitchState.UNREADABLE
        @Volatile var nowMs: Long = 10_000L

        val stakeBounds = RectBounds(100, 100, 300, 150)
        val betBounds = RectBounds(100, 160, 300, 220)
        val betClickCount = AtomicInteger(0)
        val setTextCount = AtomicInteger(0)
        val focusCount = AtomicInteger(0)
        val globalBackCount = AtomicInteger(0)
        var imeOpenDuringBetClick: Boolean? = null

        override fun currentTimeMs(): Long {
            nowMs += 10L
            return nowMs
        }

        fun buildMap(ts: Long = currentTimeMs()): ScreenMap {
            if (!gameWindowVisible) {
                return ScreenMap(
                    timestampMs = ts,
                    packageName = packageName,
                    gameName = gameName,
                    siteUrl = siteUrl,
                    fullUrl = fullUrl,
                    platformHost = platformHost,
                    platformScreenType = platformScreenType,
                    hasImeWindow = imeWindowOpen,
                    phase = GamePhase.UNKNOWN,
                    viewportBounds = RectBounds(0, 0, 1080, 1920)
                )
            }
            val stakeField = if (exposeStakeField) {
                UiTarget(
                    nodeId = "stake_field_1",
                    bounds = stakeBounds,
                    text = currentFieldText,
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val betBtn = if (!betAcceptedByGame && phase == GamePhase.BETTING_OPEN) {
                UiTarget(
                    nodeId = "bet_button_1",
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
                    bounds = betBounds,
                    text = "CANCEL",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null

            return ScreenMap(
                timestampMs = ts,
                packageName = packageName,
                gameName = gameName,
                siteUrl = siteUrl,
                fullUrl = fullUrl,
                platformHost = platformHost,
                detectedGameId = detectedGameId,
                platformScreenType = platformScreenType,
                balance = balance,
                phase = phase,
                lastCrashMultiplier = lastCrashMultiplier,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                autoCashOutState = autoCashOutState,
                hasImeWindow = imeWindowOpen,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap()
        override fun detectBetTargetAt(handBounds: RectBounds): DetectedHandTarget? = null
        override fun detectCashOutTargetAt(handBounds: RectBounds): DetectedCashOutTarget? = null
        override fun hasExternalWindowAt(bounds: RectBounds): Boolean = gameWindowVisible
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget? = null
        override fun hasImeWindow(): Boolean = imeWindowOpen

        override fun performFocus(nodeId: String): Boolean {
            focusCount.incrementAndGet()
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            setTextCount.incrementAndGet()
            currentFieldText = text
            return true
        }

        override fun performNodeClick(nodeId: String): Boolean {
            if (nodeId == "bet_button_1") {
                imeOpenDuringBetClick = imeWindowOpen
                betClickCount.incrementAndGet()
                betAcceptedByGame = true
                val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                balance = balance?.let { it - staked }
            }
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            imeOpenDuringBetClick = imeWindowOpen
            betClickCount.incrementAndGet()
            betAcceptedByGame = true
            return true
        }

        override fun refreshNode(nodeId: String, expectedBounds: RectBounds?, preferredViewId: String?): UiTarget? {
            return when (nodeId) {
                "stake_field_1" -> if (exposeStakeField) {
                    UiTarget(
                        nodeId = "stake_field_1",
                        bounds = stakeBounds,
                        text = currentFieldText,
                        isEditable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null
                "bet_button_1" -> if (!betAcceptedByGame && phase == GamePhase.BETTING_OPEN) {
                    UiTarget(
                        nodeId = "bet_button_1",
                        bounds = betBounds,
                        text = "BET",
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null
                else -> null
            }
        }

        override fun performGlobalBack(): Boolean {
            globalBackCount.incrementAndGet()
            if (dismissImeOnGlobalBack) {
                imeWindowOpen = false
            }
            return true
        }
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: FocusedPlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = FocusedPlatform()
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
        database.close()
    }

    // FIX 1: Sticky session game identity resists generic "Crash Game" scans while allowing explicit JetX switch
    @Test
    fun stickyGameIdentity_resistsGenericCrashGameAndAllowsExplicitSwitch() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES
            )
        )
        engine.attachAccessibility(driver, scheduler)
        engine.start()

        platform.gameName = "Aviator"
        platform.fullUrl = "https://www.betpawa.co.tz/casino/aviator"
        platform.detectedGameId = null
        platform.phase = GamePhase.BETTING_OPEN
        platform.ribbonMultipliers = listOf(2.50, 3.10)
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertEquals("Aviator", engine.state.value.gameName)

        // Transition IN_FLIGHT -> CRASHED with generic/partial scan "Crash Game" — must NOT flip session identity away from Aviator
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1_500L))

        platform.gameName = "Crash Game"
        platform.fullUrl = null
        platform.detectedGameId = null
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.45
        platform.ribbonMultipliers = listOf(1.45, 2.50, 3.10)
        engine.handleScreenEvent(platform.buildMap(2_000L))

        assertEquals("Aviator", engine.state.value.gameName)
        val crashes = database.betManagerDao().observeCrashRecords().first()
        assertTrue(crashes.isNotEmpty())
        assertEquals("aviator", crashes.first().gameId)

        // Explicit switch to JetX MUST update gameName cleanly
        platform.gameName = "JetX"
        platform.fullUrl = "https://www.betpawa.co.tz/games/jetx"
        platform.detectedGameId = "jetx"
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(3_000L))
        assertEquals("JetX", engine.state.value.gameName)
    }

    // FIX 2: Auto-return loops unboundedly, resets attempt count on confirmed return, and never prioritizes Home
    @Test
    fun autoReturnManager_unboundedRetryNeverTapsHomeAndResetsOnReturn() = runBlocking {
        val manager = GameSessionRecoveryManager()
        var snapshot = GameSessionSnapshot(
            sessionActive = true,
            platformPackage = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteName = "betPawa",
            gameId = "aviator",
            gameTitle = "Aviator",
            fullGameUrl = "https://www.betpawa.co.tz/casino/aviator",
            recoveryState = GameRecoveryState.SESSION_ACTIVE,
            suspectedExitNormX = 0.5f,
            suspectedExitNormY = 0.5f,
            suspectedExitGameId = "aviator"
        )

        // Verify 5 consecutive exit -> recovery (at attempt 15) -> confirmed return cycles
        for (cycle in 1..5) {
            // Simulate exit onto lobby with only a "Home" node (must NEVER tap "Home")
            val homeOnlyLobby = ScreenMap(
                timestampMs = cycle * 100_000L + 1_000L,
                packageName = "com.betpawa.app",
                platformScreenType = PlatformScreenType.GAME_LOBBY,
                hasImeWindow = true, // non-login IME must not permanently freeze recovery
                phase = GamePhase.UNKNOWN,
                clickableTargets = listOf(
                    UiTarget(
                        nodeId = "home_btn",
                        text = "Home",
                        bounds = RectBounds(20, 1800, 200, 1900),
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                )
            )
            val missingEval = manager.evaluate(
                saved = snapshot,
                map = homeOnlyLobby,
                isRunning = true,
                driver = driver,
                eventTimeMs = homeOnlyLobby.timestampMs
            )
            snapshot = (missingEval.updatedSnapshot ?: snapshot).copy(recoveryAttemptCount = 15)

            val highAttemptPlan = manager.planReconnectionAction(
                saved = snapshot,
                map = homeOnlyLobby,
                ownAppPackageName = "com.example.betmanager",
                eventTimeMs = homeOnlyLobby.timestampMs + 3_000L
            )
            assertFalse("Unbounded loop must not return None at high attempt", highAttemptPlan is RecoveryActionPlan.None)
            if (highAttemptPlan is RecoveryActionPlan.TapTarget) {
                assertFalse("Must never tap Home as lobby navigation target", highAttemptPlan.target.primaryText().equals("Home", ignoreCase = true))
            }

            // Confirmed return to Aviator resets counters & clears suspectedExitNormX
            val returnedMap = ScreenMap(
                timestampMs = cycle * 100_000L + 6_000L,
                packageName = "com.betpawa.app",
                gameName = "Aviator",
                detectedGameId = "aviator",
                fullUrl = "https://www.betpawa.co.tz/casino/aviator",
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                phase = GamePhase.BETTING_OPEN,
                stakeField = UiTarget(nodeId = "s", bounds = RectBounds(10, 10, 100, 50), isEditable = true),
                betButton = UiTarget(nodeId = "b", bounds = RectBounds(10, 60, 100, 110), text = "BET", isClickable = true)
            )
            val returnEval = manager.evaluate(
                saved = snapshot,
                map = returnedMap,
                isRunning = true,
                driver = driver,
                eventTimeMs = returnedMap.timestampMs
            )
            snapshot = returnEval.updatedSnapshot ?: snapshot
            assertEquals(GameRecoveryState.SESSION_ACTIVE, snapshot.recoveryState)
            assertEquals(0, snapshot.recoveryAttemptCount)
            assertEquals(-1f, snapshot.suspectedExitNormX)
        }
    }

    // FIX 3: Single source of truth invariant + wrong-game explanation + unconsumed signature when IME blocks tap
    @Test
    fun unifiedEvaluation_enforcesInvariantWrongGameAndPreservesUnconsumedOnImeAbort() = runBlocking {
        val rule = StrategyRule(
            id = 1L,
            name = "2x Low",
            description = "Two low multipliers below 2.00x",
            type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
            thresholdMultiplier = 2.00,
            consecutiveCount = 2,
            enabled = true
        )
        val samples = listOf(
            LiveCrashSample(orderIndex = 2L, multiplier = 1.40, timestampMs = 2_000L, dedupKey = "r2"),
            LiveCrashSample(orderIndex = 1L, multiplier = 1.30, timestampMs = 1_000L, dedupKey = "r1")
        )
        val config = StrategyConfig(baseStake = 20.0, bettingMode = BettingMode.USE_STRATEGY_RULES)

        val matched = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = listOf(rule),
            customStrategies = emptyList(),
            liveSamplesNewestFirst = samples,
            consumedSignatures = emptySet(),
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator",
            nowMs = 2_000L
        )
        assertTrue(matched.decision.shouldBet)
        assertEquals(
            matched.primaryProgress.isMatched && !matched.primaryProgress.isConsumed,
            matched.decision.shouldBet
        )

        val consumed = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = listOf(rule),
            customStrategies = emptyList(),
            liveSamplesNewestFirst = samples,
            consumedSignatures = setOf(matched.primaryProgress.triggerSignature),
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator",
            nowMs = 2_000L
        )
        assertFalse(consumed.decision.shouldBet)
        assertTrue(consumed.primaryProgress.isConsumed)
        assertEquals(
            consumed.primaryProgress.isMatched && !consumed.primaryProgress.isConsumed,
            consumed.decision.shouldBet
        )

        // Wrong game explicit reason when enabled strategy targets jetx while in Aviator
        val jetxStrategy = CustomPatternStrategy(
            id = 99L,
            name = "JetX Only",
            isEnabled = true,
            strategyMode = StrategyMode.CUSTOM_CONDITION,
            targetGameId = "jetx",
            conditionsJson = CustomPatternStrategy.serializeConditions(
                listOf(PatternCondition(comparator = PatternComparator.LESS_THAN, threshold = 2.0, consecutiveRounds = 1))
            )
        )
        val wrongGame = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = emptyList(),
            customStrategies = listOf(jetxStrategy),
            liveSamplesNewestFirst = samples,
            consumedSignatures = emptySet(),
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator",
            nowMs = 2_000L
        )
        assertFalse(wrongGame.decision.shouldBet)
        assertEquals("wrong game (session=Aviator)", wrongGame.decision.reason)

        // Engine pipeline: if IME refuses to close, bet is NOT placed AND triggerSignature stays unconsumed -> succeeds once IME closes
        repository.saveConfig(config)
        database.betManagerDao().insertRule(rule)
        engine.attachAccessibility(driver, scheduler)
        engine.start()

        // Baseline scan (0 recorded live crashes yet) -> no bet.
        platform.phase = GamePhase.BETTING_OPEN
        platform.ribbonMultipliers = listOf(3.50, 2.80)
        engine.handleScreenEvent(platform.buildMap(3_000L))
        assertEquals(0, platform.betClickCount.get())

        // Round 1: 1.30x low crash -> 1 of 2 lows.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(3_500L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 1.30
        platform.ribbonMultipliers = listOf(1.30, 3.50, 2.80)
        engine.handleScreenEvent(platform.buildMap(4_000L))
        assertEquals(0, platform.betClickCount.get())

        // Round 2: 1.40x second consecutive low crash while IME refuses to close -> pattern matches, bet blocked by IME!
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(4_500L))
        platform.imeWindowOpen = true
        platform.dismissImeOnGlobalBack = false
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 1.40
        platform.ribbonMultipliers = listOf(1.40, 1.30, 3.50)
        engine.handleScreenEvent(platform.buildMap(5_000L))
        assertEquals("IME blocking bet must never tap Bet button", 0, platform.betClickCount.get())

        // Now allow IME to close on next scan; pattern must NOT have been consumed by the aborted attempt
        platform.imeWindowOpen = false
        platform.dismissImeOnGlobalBack = true
        engine.handleScreenEvent(platform.buildMap(5_500L))
        assertEquals("Unconsumed pattern must fire once IME is closed", 1, platform.betClickCount.get())
    }

    // FIX 4: Pre-tap & calibrated IME dismissal without spurious stake edits when value already matches
    @Test
    fun keyboardDismissal_preventsStickyLockBeforeFastPathAndCalibratedTap() = runBlocking {
        val sequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            onLog = { _, _, _ -> },
            timeProvider = { platform.currentTimeMs() }
        )
        val config = StrategyConfig(baseStake = 20.0, bettingMode = BettingMode.BET_EVERY_ROUND)
        val decision = StrategyDecision(
            shouldBet = true,
            triggeredRuleName = "Bet Every Round",
            reason = "Matched"
        )

        // 1. Open IME + already-matching stake field ("20.00"): closes IME cleanly and skips unnecessary stake edit
        platform.currentFieldText = "20.00"
        platform.imeWindowOpen = true
        platform.dismissImeOnGlobalBack = true
        val fastResult = sequence.execute(
            config = config,
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = decision
        )
        assertTrue(fastResult.tapDispatched)
        assertEquals(false, platform.imeOpenDuringBetClick)
        assertFalse(platform.imeWindowOpen)
        assertEquals("Already matched stake must not trigger setText or focus", 0, platform.setTextCount.get())
        assertEquals(0, platform.focusCount.get())
        assertTrue(platform.globalBackCount.get() >= 1)

        // 2. Calibrated Bet tap (no stakeField) with persistent IME refusing to close -> aborts safely with 0 Bet clicks
        platform.betAcceptedByGame = false
        platform.exposeStakeField = false
        platform.imeWindowOpen = true
        platform.dismissImeOnGlobalBack = false
        val beforeClicks = platform.betClickCount.get()
        val blockedResult = sequence.execute(
            config = config,
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = decision,
            preferredBetBounds = platform.betBounds
        )
        assertFalse(blockedResult.tapDispatched)
        assertFalse(blockedResult.confirmed)
        assertEquals(beforeClicks, platform.betClickCount.get())
    }

    // FIX 5: Continuous streak signature advances per crash, expired consumed signatures clear on break,
    // and leaked ghost locks clear across 2 consecutive clean BETTING_OPEN scans even < 800ms
    @Test
    fun consumedSignatureAdvancesAndExpiresOnBreak_andConsecutiveCleanOpensClearLeakedLocks() = runBlocking {
        val rule = StrategyRule(
            id = 5L,
            name = "2x Low Continuous",
            description = "Two low multipliers below 2.00x",
            type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
            thresholdMultiplier = 2.00,
            consecutiveCount = 2,
            enabled = true
        )
        val config = StrategyConfig(baseStake = 20.0, bettingMode = BettingMode.USE_STRATEGY_RULES)

        val r1 = LiveCrashSample(orderIndex = 1L, multiplier = 1.20, timestampMs = 1_000L, dedupKey = "k1")
        val r2 = LiveCrashSample(orderIndex = 2L, multiplier = 1.30, timestampMs = 2_000L, dedupKey = "k2")
        val r3 = LiveCrashSample(orderIndex = 3L, multiplier = 1.40, timestampMs = 3_000L, dedupKey = "k3")

        val eval2 = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = listOf(rule),
            customStrategies = emptyList(),
            liveSamplesNewestFirst = listOf(r2, r1),
            consumedSignatures = emptySet(),
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator",
            nowMs = 2_000L
        )
        assertTrue(eval2.decision.shouldBet)
        val sig2 = eval2.primaryProgress.triggerSignature

        // Same round with sig2 consumed -> blocked
        val sameRoundBlocked = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = listOf(rule),
            customStrategies = emptyList(),
            liveSamplesNewestFirst = listOf(r2, r1),
            consumedSignatures = setOf(sig2),
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator",
            nowMs = 2_500L
        )
        assertFalse(sameRoundBlocked.decision.shouldBet)
        assertTrue(sameRoundBlocked.primaryProgress.isConsumed)

        // New low crash r3 continues streak -> signature advances cleanly so betting continues without waiting forever
        val continuedStreak = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = listOf(rule),
            customStrategies = emptyList(),
            liveSamplesNewestFirst = listOf(r3, r2, r1),
            consumedSignatures = setOf(sig2),
            sessionGameId = "aviator",
            sessionGameTitle = "Aviator",
            nowMs = 3_000L
        )
        assertTrue(
            "Continuing low streak with a new crash must advance signature and allow betting",
            continuedStreak.decision.shouldBet
        )
        assertTrue(continuedStreak.primaryProgress.triggerSignature != sig2)

        // Engine check: 2 consecutive clean BETTING_OPEN scans clear leaked lock even within 800ms
        repository.saveConfig(StrategyConfig(baseStake = 20.0, bettingMode = BettingMode.BET_EVERY_ROUND))
        engine.attachAccessibility(driver, scheduler)
        engine.start()

        platform.phase = GamePhase.BETTING_OPEN
        platform.betAcceptedByGame = false
        val t0 = 10_000L
        val m0 = platform.buildMap(t0)
        // Seed leaked lock only 10ms old
        engine.seedGhostRoundLockForTest(m0, lockAtMs = t0, includeAcceptedSignature = true)
        engine.markSignatureConsumed("stale_rule_sig")

        // First clean open (+50ms), then second consecutive clean open (+100ms, still < 800ms) -> clears lock and bets!
        engine.handleScreenEvent(platform.buildMap(t0 + 50L))
        engine.handleScreenEvent(platform.buildMap(t0 + 100L))
        assertTrue(
            "Two consecutive clean BETTING_OPEN scans must clear leaked lock even within 800ms",
            platform.betClickCount.get() >= 1
        )
    }

    @Test
    fun breakingCrashExpiresConsumedSignatureInEngineAndRepository() = runBlocking {
        val rule = StrategyRule(
            id = 6L,
            name = "2x Low Expire",
            description = "Two low multipliers below 2.00x",
            type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
            thresholdMultiplier = 2.00,
            consecutiveCount = 2,
            enabled = true
        )
        repository.saveConfig(StrategyConfig(baseStake = 20.0, bettingMode = BettingMode.USE_STRATEGY_RULES))
        database.betManagerDao().insertRule(rule)
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        val startDeadline = System.currentTimeMillis() + 2_000L
        while (!scheduler.isHeartbeatActive && System.currentTimeMillis() < startDeadline) {
            kotlinx.coroutines.delay(10L)
        }
        scheduler.stopHeartbeat()

        // Baseline scan
        platform.phase = GamePhase.BETTING_OPEN
        platform.betAcceptedByGame = false
        platform.ribbonMultipliers = listOf(1.20, 1.30, 3.00)
        engine.handleScreenEvent(platform.buildMap(1_000L))

        // Seed stale consumed signature while engine is actively running
        repository.saveConsumedTriggerSignature("6_low_old_stale_1.20")
        engine.markSignatureConsumed("6_low_old_stale_1.20")

        // Round transitions IN_FLIGHT -> high crash (4.50x) breaks pattern and must expire stale consumed signature
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1_500L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 4.50
        platform.ribbonMultipliers = listOf(4.50, 1.20, 1.30)
        engine.handleScreenEvent(platform.buildMap(2_000L))

        assertFalse(
            "Breaking high crash must evict stale consumed signature from repository",
            "6_low_old_stale_1.20" in repository.getConsumedTriggerSignatures()
        )
    }

    @Test
    fun pureDoubleOnLoss_andWrongGameExitsBeforeMatching_noLooseSubstring() {
        // Pure DOUBLE: always previous * 2 (never jumps via base * 2^newLossStreak when streak and previous differ)
        val res = com.example.data.engine.StakeCalculator.onLoss(
            previousStake = 40.0,
            baseStake = 20.0,
            mode = com.example.data.model.AfterLossMode.DOUBLE,
            previousConsecutiveLosses = 3,
            stopAfterLosses = 0
        )
        assertEquals(80.0, res.nextStake, 0.001)
        assertEquals(4, res.consecutiveLosses)

        // Wrong game must leave via lobby/Back BEFORE tapping any game card
        val manager = GameSessionRecoveryManager()
        val saved = GameSessionSnapshot(
            sessionActive = true,
            platformPackage = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteName = "betPawa",
            isBrowserPlatform = false,
            gameId = "aviator",
            gameTitle = "Aviator",
            recoveryState = GameRecoveryState.GAME_MISSING,
            recoveryAttemptCount = 0,
            gameMissingSinceMs = 1_000L
        )
        val wrongGameMap = ScreenMap(
            timestampMs = 5_000L,
            packageName = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteUrl = "betPawa",
            detectedGameId = "jetx",
            gameName = "JetX",
            platformScreenType = PlatformScreenType.GAME_ACTIVE,
            clickableTargets = listOf(
                UiTarget(
                    nodeId = "card_aviator",
                    text = "Aviator",
                    bounds = RectBounds(100, 200, 300, 350),
                    isClickable = true,
                    isVisible = true
                )
            )
        )
        val wrongGamePlan = manager.planReconnectionAction(saved, wrongGameMap, "com.example.betmanager", 5_000L)
        assertTrue("Wrong game must navigate Back/lobby before tapping game card, got $wrongGamePlan", wrongGamePlan is RecoveryActionPlan.NavigateBack)

        // Loose substring match ("AviatorCrash") must NOT be selected on lobby
        val looseCard = UiTarget(
            nodeId = "card_loose",
            text = "AviatorCrash",
            bounds = RectBounds(100, 200, 300, 350),
            isClickable = true,
            isVisible = true
        )
        val found = manager.findMatchingGameTarget(saved, listOf(looseCard))
        assertTrue("Loose substring card must not match saved game", found == null)
    }

    @Test
    fun delayedCrashChipAfterCancelAndEarlyOpen_stillSettlesLossAndDoublesStake() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = com.example.data.model.AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        platform.autoCashOutState = SwitchState.OFF
        platform.balance = 1000.0
        platform.currentFieldText = "20.00"
        platform.ribbonMultipliers = listOf(1.50, 2.10, 1.30)
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        val startDeadline = System.currentTimeMillis() + 2_000L
        while (!scheduler.isHeartbeatActive && System.currentTimeMillis() < startDeadline) {
            kotlinx.coroutines.delay(10L)
        }
        scheduler.stopHeartbeat()

        // Round 1: open -> bet placed (20.00 deducted -> 980.00, Cancel visible -> sawCancelOrFlightAfterBet=true)
        platform.phase = GamePhase.BETTING_OPEN
        platform.betAcceptedByGame = false
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertEquals(20.0, engine.state.value.currentStake, 0.001)
        assertTrue("Round 1 bet must be placed", platform.betClickCount.get() >= 1)

        // Confirm Cancel state visible during betting window
        platform.betAcceptedByGame = true
        platform.balance = 980.0
        engine.handleScreenEvent(platform.buildMap(1_500L))

        // Early return to BETTING_OPEN at +1800ms (inside old 1500..2499ms gap) WITHOUT flight frame or crash chip
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.BETTING_OPEN
        platform.ribbonMultipliers = listOf(1.50, 2.10, 1.30)
        engine.handleScreenEvent(platform.buildMap(2_800L))

        // Next scan: delayed loss crash chip 1.20x arrives in the ribbon after epoch advanced
        platform.lastCrashMultiplier = 1.20
        platform.ribbonMultipliers = listOf(1.20, 1.50, 2.10)
        engine.handleScreenEvent(platform.buildMap(3_200L))

        assertEquals(
            "Delayed loss crash chip after early BETTING_OPEN must settle and double stake",
            40.0,
            engine.state.value.currentStake,
            0.001
        )
        assertEquals(1, engine.state.value.consecutiveLosses)
    }

    @Test
    fun roundedBalanceDeductionWithinHalfUnit_stillSettlesDoubleOnLoss() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = com.example.data.model.AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        platform.autoCashOutState = SwitchState.OFF
        platform.balance = 1000.0
        platform.currentFieldText = "20.00"
        platform.ribbonMultipliers = listOf(1.50, 2.10, 1.30)
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        val startDeadline = System.currentTimeMillis() + 2_000L
        while (!scheduler.isHeartbeatActive && System.currentTimeMillis() < startDeadline) {
            kotlinx.coroutines.delay(10L)
        }
        scheduler.stopHeartbeat()

        // Round 1 bet placed at 20.00
        platform.phase = GamePhase.BETTING_OPEN
        platform.betAcceptedByGame = false
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertTrue("Round 1 bet must be placed", platform.betClickCount.get() >= 1)

        // Flight with slightly rounded balance (980.25 vs exact 980.00, drift = 0.25 <= 0.50)
        platform.phase = GamePhase.IN_FLIGHT
        platform.betAcceptedByGame = true
        platform.balance = 980.25
        engine.handleScreenEvent(platform.buildMap(2_000L))

        // Crash at 1.25x (loss) with same rounded balance
        platform.phase = GamePhase.CRASHED
        platform.betAcceptedByGame = false
        platform.lastCrashMultiplier = 1.25
        platform.ribbonMultipliers = listOf(1.25, 1.50, 2.10)
        platform.balance = 980.25
        engine.handleScreenEvent(platform.buildMap(3_000L))

        assertEquals(
            "Loss with rounded balance deduction within 0.50 tolerance must double stake",
            40.0,
            engine.state.value.currentStake,
            0.001
        )
        assertEquals(1, engine.state.value.consecutiveLosses)
    }
}

