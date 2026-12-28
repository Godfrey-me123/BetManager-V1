package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.FloatingHandState
import com.example.data.engine.RecoveryStageState
import com.example.data.engine.RoundTransitionStage
import com.example.data.engine.StakeCalculator
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.PatternComparator
import com.example.data.model.PatternCondition
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyGroup
import com.example.data.model.StrategyMode
import com.example.data.model.StrategyRule
import com.example.data.model.StrategyRuleType
import com.example.service.AlarmAudioController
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
import kotlinx.coroutines.delay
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
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PostCashOutRoundLockTest {

    private class PostCashOutFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "20.00"
        @Volatile var phase: GamePhase = GamePhase.UNKNOWN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var acceptBetOnClick: Boolean = true
        @Volatile var allowSetText: Boolean = true
        @Volatile var stakeEditableInFlight: Boolean = true
        @Volatile var exposeEnabledBetButtonDuringFlight: Boolean = false
        @Volatile var liveMultiplier: Double? = null
        @Volatile var cashedOutMultiplier: Double? = null
        @Volatile var winBannerAmount: Double? = null
        @Volatile var lastCrashMultiplier: Double? = null
        @Volatile var ribbonMultipliers: List<Double> = listOf(2.40, 3.10, 1.95)
        @Volatile var autoCashOutState: SwitchState = SwitchState.OFF
        @Volatile var autoCashOutTarget: Double? = null

        val betBounds = RectBounds(100, 160, 300, 220)
        val cashOutBounds = RectBounds(500, 160, 700, 220)
        val stakeBounds = RectBounds(100, 100, 300, 150)

        var betClickCount = 0
        var setTextAttemptCount = 0
        var cashOutClickCount = 0
        val placedStakes = mutableListOf<Double>()
        var onAfterSetText: ((String) -> Unit)? = null

        fun buildMap(timestampMs: Long = System.currentTimeMillis()): ScreenMap {
            val editableNow = when (phase) {
                GamePhase.IN_FLIGHT -> stakeEditableInFlight
                GamePhase.BETTING_OPEN, GamePhase.CRASHED -> true
                GamePhase.UNKNOWN -> false
            }
            val stakeField = UiTarget(
                nodeId = "stake_field_1",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = editableNow,
                isEnabled = editableNow,
                isVisible = true
            )
            val showBetBtn = !betAcceptedByGame &&
                (phase == GamePhase.BETTING_OPEN || (phase == GamePhase.IN_FLIGHT && exposeEnabledBetButtonDuringFlight))
            val betBtn = if (showBetBtn) {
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
            val cashOutBtn = if (betAcceptedByGame && phase == GamePhase.IN_FLIGHT) {
                UiTarget(
                    nodeId = "cashout_button_1",
                    bounds = cashOutBounds,
                    text = "CASH OUT",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null

            return ScreenMap(
                timestampMs = timestampMs,
                packageName = "com.android.chrome",
                gameName = "Aviator",
                siteUrl = "BetPawa",
                fullUrl = "https://www.betpawa.co.tz/aviator",
                platformHost = "betpawa.co.tz",
                detectedGameId = "aviator",
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                balance = balance,
                phase = phase,
                liveMultiplier = if (phase == GamePhase.IN_FLIGHT) (liveMultiplier ?: 1.50) else liveMultiplier,
                lastCrashMultiplier = lastCrashMultiplier,
                ribbonMultipliers = ribbonMultipliers,
                cashedOutMultiplier = cashedOutMultiplier,
                winBannerAmount = winBannerAmount,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                cashOutButton = cashOutBtn,
                autoCashOutState = autoCashOutState,
                autoCashOutTarget = autoCashOutTarget,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap()

        override fun detectBetTargetAt(handBounds: RectBounds): DetectedHandTarget? = null
        override fun detectCashOutTargetAt(handBounds: RectBounds): DetectedCashOutTarget? = null
        override fun hasExternalWindowAt(bounds: RectBounds): Boolean = true
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null

        override fun findFocusedInput(): UiTarget = UiTarget(
            nodeId = "stake_field_1",
            bounds = stakeBounds,
            text = currentFieldText,
            isEditable = if (phase == GamePhase.IN_FLIGHT) stakeEditableInFlight else true,
            isEnabled = if (phase == GamePhase.IN_FLIGHT) stakeEditableInFlight else true,
            isVisible = true,
            isFocused = true
        )

        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            when (nodeId) {
                "bet_button_1" -> {
                    betClickCount++
                    val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                    placedStakes += staked
                    if (acceptBetOnClick) {
                        betAcceptedByGame = true
                        balance = balance?.let { it - staked }
                    }
                    return true
                }
                "cashout_button_1" -> {
                    cashOutClickCount++
                    return true
                }
            }
            return false
        }

        override fun performFocus(nodeId: String): Boolean = nodeId == "stake_field_1"

        override fun performSetText(nodeId: String, text: String): Boolean {
            if (nodeId != "stake_field_1") return false
            setTextAttemptCount++
            if (!allowSetText) {
                // Simulate game ignoring edit and leaving the old stake in place
                return false
            }
            currentFieldText = text
            onAfterSetText?.invoke(text)
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = System.nanoTime() / 1_000_000L
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: PostCashOutFakePlatform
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
        platform = PostCashOutFakePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = AutomationEngine(
            repository = repository,
            scope = engineScope,
            elapsedRealtimeProvider = { System.nanoTime() / 1_000_000L }
        )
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

    private suspend fun startClean(
        config: StrategyConfig,
        rules: List<StrategyRule> = emptyList(),
        customStrategies: List<CustomPatternStrategy> = emptyList()
    ) {
        repository.saveConfig(config)
        database.betManagerDao().getRules().forEach { database.betManagerDao().deleteRule(it) }
        rules.forEach { repository.insertRule(it) }
        database.betManagerDao().getCustomStrategies().forEach {
            database.betManagerDao().deleteCustomStrategyById(it.id)
        }
        customStrategies.forEach { repository.saveCustomStrategy(it) }
        platform.phase = GamePhase.UNKNOWN
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = null
        platform.cashedOutMultiplier = null
        platform.winBannerAmount = null
        platform.currentFieldText = StakeCalculator.formatStake(
            repository.getAuthoritativeProgression(config.baseStake).currentStake
        )
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(500L))
        scheduler.stopHeartbeat()
    }

    // Scenario A: Bet placed, cashout succeeds, plane remains in flight -> no new bet.
    @Test
    fun scenarioA_betPlacedAndCashoutSucceeds_planeRemainsInFlight_noNewBet() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )

        // Round 1 opens -> places bet 1 (1000 -> 980)
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)
        assertEquals(RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT, engine.state.value.roundTransitionStage)

        // Plane takes off -> active bet awaiting result
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.25
        engine.handleScreenEvent(platform.buildMap(1500L))
        assertEquals(RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT, engine.state.value.roundTransitionStage)

        // Bet cashes out successfully while plane remains in flight (cashout marker + payout balance 1020)
        platform.betAcceptedByGame = false
        platform.cashedOutMultiplier = 2.00
        platform.winBannerAmount = 40.0
        platform.balance = 1020.0
        platform.liveMultiplier = 2.15
        engine.handleScreenEvent(platform.buildMap(2000L))

        assertEquals(RoundTransitionStage.CASHED_OUT_PLANE_IN_FLIGHT, engine.state.value.roundTransitionStage)
        assertEquals(FloatingHandState.LOCKED, engine.state.value.handState)
        assertEquals(1, platform.betClickCount)

        // Verify even manual BET hand tap is blocked during post-cashout flight
        var manualAllowed: Boolean? = null
        val manualLatch = CountDownLatch(1)
        engine.triggerManualHandBet { ok, _ ->
            manualAllowed = ok
            manualLatch.countDown()
        }
        assertTrue(manualLatch.await(2, TimeUnit.SECONDS))
        assertFalse("Manual hand tap must also be blocked while post-cashout plane is in flight", manualAllowed == true)
        assertEquals(1, platform.betClickCount)
    }

    // Scenario B: Plane multiplier continues rising after cashout (+ noisy enabled Bet button / single glitch frame) -> no new bet.
    @Test
    fun scenarioB_multiplierContinuesRisingWithEnabledBetAndNoisyScan_noNewBet() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)

        // Cashout succeeds at 1.60x while flight continues
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.60
        platform.cashedOutMultiplier = 1.60
        platform.balance = 1012.0
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals(RoundTransitionStage.CASHED_OUT_PLANE_IN_FLIGHT, engine.state.value.roundTransitionStage)

        // Multiplier rises continuously AND an isolated enabled BET button appears on screen during flight
        platform.exposeEnabledBetButtonDuringFlight = true
        for ((idx, mult) in listOf(2.10, 3.45, 5.80).withIndex()) {
            platform.liveMultiplier = mult
            engine.handleScreenEvent(platform.buildMap(2200L + idx * 300L))
            assertEquals("Must NOT bet while multiplier rises ($mult)", 1, platform.betClickCount)
            assertEquals(RoundTransitionStage.CASHED_OUT_PLANE_IN_FLIGHT, engine.state.value.roundTransitionStage)
        }

        // Single noisy scan where OCR glitches (phase misclassified BETTING_OPEN, liveMultiplier null, no crash evidence)
        platform.phase = GamePhase.BETTING_OPEN
        platform.liveMultiplier = null
        platform.cashedOutMultiplier = null
        engine.handleScreenEvent(platform.buildMap(3200L))
        assertEquals("Single noisy unconfirmed scan after cashout flight must NOT trigger a bet", 1, platform.betClickCount)
        assertEquals(RoundTransitionStage.CASHED_OUT_PLANE_IN_FLIGHT, engine.state.value.roundTransitionStage)

        // Next frame multiplier returns at 6.50x
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 6.50
        engine.handleScreenEvent(platform.buildMap(3500L))
        assertEquals(1, platform.betClickCount)
        assertEquals(RoundTransitionStage.CASHED_OUT_PLANE_IN_FLIGHT, engine.state.value.roundTransitionStage)

        // Contradictory scan: phase = BETTING_OPEN while liveMultiplier is still non-null (ambiguous indicator)
        platform.phase = GamePhase.BETTING_OPEN
        platform.liveMultiplier = 7.10
        engine.handleScreenEvent(platform.buildMap(3800L))
        assertEquals("Enabled Bet button while liveMultiplier still present must never bet", 1, platform.betClickCount)
    }

    // Scenario C: Recovery stake is calculated during flight -> preserve it without placing another bet.
    @Test
    fun scenarioC_recoveryStakeCalculatedDuringFlight_preservedWithoutNewBet() = runBlocking {
        // Active recovery with 2 losses, deficit = 60.0 -> currentStake = 40.0, resetAfterWin = true.
        // Win resets deficit and returns to base stake 20.0.
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)
        assertEquals(40.0, platform.placedStakes.last(), 0.01)
        assertEquals(960.0, platform.balance!!, 0.01)

        // Reset edit counter after Round 1 bet completes so we measure strictly in-flight edits
        platform.setTextAttemptCount = 0

        // Flight starts & stake field cannot be edited during flight initially
        platform.stakeEditableInFlight = false
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.50
        platform.betAcceptedByGame = false
        platform.cashedOutMultiplier = 1.50
        platform.winBannerAmount = 60.0 // resetAfterWin = true resets deficit to 0 and stake to base 20.0
        platform.balance = 1020.0
        engine.handleScreenEvent(platform.buildMap(2000L))

        val authDuringFlight = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, authDuringFlight.recoveryDeficit, 0.01)
        assertEquals(40.0, authDuringFlight.currentStake, 0.01)
        assertEquals(authDuringFlight.currentStake, engine.state.value.currentStake, 0.01)
        assertEquals("Stake field must NOT be edited when game prevents editing in flight", 0, platform.setTextAttemptCount)
        assertEquals("No second bet may be placed during remaining flight", 1, platform.betClickCount)
        assertEquals(RoundTransitionStage.CASHED_OUT_PLANE_IN_FLIGHT, engine.state.value.roundTransitionStage)

        // When game DOES permit safe pre-editing during flight, stake is pre-edited without betting
        platform.currentFieldText = "80.00" // force mismatch to verify safe pre-edit runs
        platform.stakeEditableInFlight = true
        platform.exposeEnabledBetButtonDuringFlight = true
        val preEditDone = CountDownLatch(1)
        val expectedFormatted = StakeCalculator.formatStake(authDuringFlight.currentStake)
        platform.onAfterSetText = { if (it == expectedFormatted) preEditDone.countDown() }
        platform.liveMultiplier = 2.80
        engine.handleScreenEvent(platform.buildMap(2600L))

        assertTrue("Safe pre-edit should prepare next stake while plane finishes flight", preEditDone.await(2, TimeUnit.SECONDS))
        assertEquals(expectedFormatted, platform.currentFieldText)
        assertEquals("Pre-editing recovery stake in flight must not place a new bet", 1, platform.betClickCount)
    }

    // Scenario D: Plane crashes and next betting window opens -> verify recovery stake before allowing valid signal to execute.
    @Test
    fun scenarioD_planeCrashesThenNextBettingOpens_verifiesRecoveryStakeBeforeNextBet() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Round 1 bets 40.0 and cashes out at 1.50x while flying (partial deficit reduction -> recovery stake stays active)
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)

        platform.betAcceptedByGame = false
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.50
        platform.cashedOutMultiplier = 1.50
        platform.winBannerAmount = 60.0
        platform.balance = 1020.0
        engine.handleScreenEvent(platform.buildMap(2000L))
        val expectedNextStake = repository.getAuthoritativeProgression(20.0).currentStake

        // Simulate stale/wrong stake sitting in field before round ends
        platform.stakeEditableInFlight = false
        platform.currentFieldText = "15.00"
        platform.liveMultiplier = 3.10
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals(1, platform.betClickCount)

        // Plane genuinely crashes -> stage moves to ROUND_ENDED_AWAITING_BETTING_OPEN (no bet yet!)
        platform.cashedOutMultiplier = null
        platform.winBannerAmount = null
        platform.phase = GamePhase.CRASHED
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = 4.20
        platform.ribbonMultipliers = listOf(4.20, 2.40, 3.10)
        engine.handleScreenEvent(platform.buildMap(3000L))
        assertEquals(RoundTransitionStage.ROUND_ENDED_AWAITING_BETTING_OPEN, engine.state.value.roundTransitionStage)
        assertEquals(1, platform.betClickCount)

        // Next betting window opens -> must synchronize & verify recovery stake before clicking BET
        driver.invalidateVerifiedStakeCache()
        platform.currentFieldText = "15.00"
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = null
        engine.handleScreenEvent(platform.buildMap(3500L))

        assertEquals(2, platform.betClickCount)
        assertEquals(expectedNextStake, platform.placedStakes.last(), 0.01)
        assertEquals(StakeCalculator.formatStake(expectedNextStake), platform.currentFieldText)
    }

    // Scenario E: Stake field still contains the old amount -> block the Bet tap until corrected and verified.
    @Test
    fun scenarioE_oldAmountRemainsInStakeField_blocksBetTapUntilCorrectedAndVerified() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Round opens expecting 40.00, but field holds old 20.00 and ignores/rejects text edits
        platform.currentFieldText = "20.00"
        platform.allowSetText = false
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))

        assertEquals("Bet tap must be BLOCKED while stake field still shows old 20.00", 0, platform.betClickCount)
        assertEquals(RoundTransitionStage.BETTING_OPEN_STAKE_UNVERIFIED, engine.state.value.roundTransitionStage)

        // Clear transient retry/no-bet round lock via next round after crash, allow text correction now
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.80
        engine.handleScreenEvent(platform.buildMap(1500L))
        platform.phase = GamePhase.CRASHED
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = 1.90
        platform.ribbonMultipliers = listOf(1.90, 2.40, 3.10)
        engine.handleScreenEvent(platform.buildMap(2000L))

        platform.allowSetText = true
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = null
        engine.handleScreenEvent(platform.buildMap(2500L))

        assertEquals(1, platform.betClickCount)
        assertEquals(40.0, platform.placedStakes.single(), 0.01)
        assertEquals("40.00", platform.currentFieldText)
    }

    // Scenario F: New betting window opens without a qualifying signal (including in-flight expired signals) -> do not bet.
    @Test
    fun scenarioF_newBettingWindowOpensWithoutQualifyingSignal_orAfterInFlightSignal_doesNotBet() = runBlocking {
        val lowCustomStrategy = CustomPatternStrategy(
            id = 76L,
            name = "Low <= 1.50",
            targetGameId = "aviator",
            strategyGroup = StrategyGroup.MULTIPLIER_INTERVAL,
            strategyMode = StrategyMode.CUSTOM_CONDITION,
            conditionsJson = CustomPatternStrategy.serializeConditions(
                listOf(
                    PatternCondition(
                        comparator = PatternComparator.LESS_OR_EQUAL,
                        threshold = 1.50,
                        consecutiveRounds = 1
                    )
                )
            ),
            isEnabled = true
        )
        // Also configure a custom schedule signal set for the current minute that triggers WHILE previous plane is flying
        val cal = Calendar.getInstance()
        val hhmm = String.format("%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        val inFlightTimeStrategy = CustomPatternStrategy(
            id = 77L,
            name = "Minute Window",
            targetGameId = "aviator",
            strategyGroup = StrategyGroup.TIME_INTERVAL,
            strategyMode = StrategyMode.STRATEGY_B_BIG_INTERVALS,
            specificAlertTimesCsv = hhmm,
            postBigWaitMinutes = 0,
            isEnabled = true
        )
        startClean(
            config = StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                afterLoss = AfterLossMode.DOUBLE
            ),
            rules = emptyList(),
            customStrategies = listOf(lowCustomStrategy)
        )

        // Qualifying crash 1.25x -> opens BETTING_OPEN -> Bet #1 placed
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.25
        platform.ribbonMultipliers = listOf(1.25, 2.40, 3.10)
        engine.handleScreenEvent(platform.buildMap(1000L))

        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = null
        engine.handleScreenEvent(platform.buildMap(1500L))
        assertEquals(1, platform.betClickCount)

        // Plane flies and cashes out at 1.90x -> round lock active
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.90
        platform.cashedOutMultiplier = 1.90
        platform.balance = 1018.0
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals(RoundTransitionStage.CASHED_OUT_PLANE_IN_FLIGHT, engine.state.value.roundTransitionStage)

        // Suppose an in-flight time signal fires while the plane is still flying (cannot bet in this flight)
        repository.saveCustomStrategy(inFlightTimeStrategy)
        platform.liveMultiplier = 2.60
        engine.handleScreenEvent(platform.buildMap(2400L))
        assertEquals(1, platform.betClickCount)

        // Plane crashes at 3.20x (> 1.50x -> does NOT qualify lowRule!) and next BETTING_OPEN arrives
        platform.cashedOutMultiplier = null
        platform.phase = GamePhase.CRASHED
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = 3.20
        platform.ribbonMultipliers = listOf(3.20, 1.25, 2.40)
        engine.handleScreenEvent(platform.buildMap(3000L))

        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = null
        engine.handleScreenEvent(platform.buildMap(3500L))

        assertEquals(
            "Reopening without a qualifying post-round signal must NOT bet (nor replay signal from in-flight)",
            1,
            platform.betClickCount
        )
    }

    // Scenario G: Cashout fails or is unconfirmed -> preserve existing settlement verification behaviour.
    @Test
    fun scenarioG_cashoutFailsOrUnconfirmed_preservesSettlementVerification() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Place 40.00 bet -> balance deducted 1000 -> 960
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)
        assertEquals(960.0, platform.balance!!, 0.01)

        // Flight starts, cashout banner appears, BUT balance STILL shows 960.0 (unconfirmed payout!)
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 2.10
        platform.cashedOutMultiplier = 2.10
        platform.balance = 960.0
        engine.handleScreenEvent(platform.buildMap(2000L))

        // Recovery must NOT reset on unconfirmed payout
        val authWhileUnconfirmed = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, authWhileUnconfirmed.currentStake, 0.01)
        assertEquals(1, authWhileUnconfirmed.consecutiveLosses)
        assertEquals(RecoveryStageState.OUTCOME_PENDING_VERIFICATION, engine.state.value.recoveryStageState)

        // Crash occurs while payout is STILL missing -> stays pending, never resets prematurely
        platform.cashedOutMultiplier = null
        platform.phase = GamePhase.CRASHED
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = 2.25
        platform.ribbonMultipliers = listOf(2.25, 2.40, 3.10)
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals(40.0, repository.getAuthoritativeProgression(20.0).currentStake, 0.01)
        assertEquals(RecoveryStageState.OUTCOME_PENDING_VERIFICATION, engine.state.value.recoveryStageState)

        // When payout balance later reflects (960 + 84 = 1044), settlement completes cleanly as verified WIN
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = null
        platform.balance = 1044.0
        engine.handleScreenEvent(platform.buildMap(3000L))

        val authAfterConfirmed = repository.getAuthoritativeProgression(20.0)
        assertEquals(20.0, authAfterConfirmed.currentStake, 0.01)
        assertEquals(0, authAfterConfirmed.consecutiveLosses)
        assertEquals(0.0, authAfterConfirmed.recoveryDeficit, 0.01)
    }

    // Scenario H: Normal loss followed by recovery -> preserve existing working recovery behaviour.
    @Test
    fun scenarioH_normalLossFollowedByRecovery_preservesRecoveryBehaviour() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 4,
                cashOutTarget = 2.0,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Round 1 bets 20.00 (1000 -> 980)
        platform.phase = GamePhase.BETTING_OPEN
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)
        assertEquals(980.0, platform.balance!!, 0.01)

        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.20
        engine.handleScreenEvent(platform.buildMap(1500L))

        // Crash at 1.30x < 2.00x -> verified loss -> doubles stake to 40.00
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = 1.30
        platform.ribbonMultipliers = listOf(1.30, 2.40, 3.10)
        engine.handleScreenEvent(platform.buildMap(2000L))

        assertEquals(40.0, engine.state.value.currentStake, 0.01)
        assertEquals(1, engine.state.value.consecutiveLosses)
        assertEquals(20.0, engine.state.value.recoveryDeficit, 0.01)

        // Round 2 opens -> syncs & places 40.00 recovery stake (980 -> 940)
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = null
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals(2, platform.betClickCount)
        assertEquals(40.0, platform.placedStakes.last(), 0.01)
        assertEquals(940.0, platform.balance!!, 0.01)

        // Round 2 wins cleanly at 2.40x with payout (940 + 80 = 1020) -> resets to 20.00
        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.90
        engine.handleScreenEvent(platform.buildMap(3000L))

        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = 2.40
        platform.ribbonMultipliers = listOf(2.40, 1.30, 2.40)
        platform.balance = 1020.0
        engine.handleScreenEvent(platform.buildMap(3500L))

        assertEquals(20.0, engine.state.value.currentStake, 0.01)
        assertEquals(0, engine.state.value.consecutiveLosses)
        assertEquals(0.0, engine.state.value.recoveryDeficit, 0.01)
    }

    // Scenario I: Normal bet without cashout (built-in auto cashout win & subsequent round) -> preserve round & settlement.
    @Test
    fun scenarioI_normalBetWithoutManualCashout_preservesRoundAndSettlement() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                cashOutTarget = 2.0,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Round 1 bets 20.00 with built-in Auto Cash Out at 2.00x
        platform.phase = GamePhase.BETTING_OPEN
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)
        assertEquals(980.0, platform.balance!!, 0.01)

        platform.phase = GamePhase.IN_FLIGHT
        platform.liveMultiplier = 1.65
        engine.handleScreenEvent(platform.buildMap(1500L))

        // Round crashes at 2.80x >= 2.00x with payout balance reflected (980 + 40 = 1020)
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = 2.80
        platform.ribbonMultipliers = listOf(2.80, 2.40, 3.10)
        platform.balance = 1020.0
        engine.handleScreenEvent(platform.buildMap(2000L))

        assertEquals(20.0, engine.state.value.currentStake, 0.01)
        assertEquals(0, engine.state.value.consecutiveLosses)
        assertEquals(RoundTransitionStage.ROUND_ENDED_AWAITING_BETTING_OPEN, engine.state.value.roundTransitionStage)

        // Round 2 opens cleanly and places Bet #2 without lingering lock
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = null
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals(2, platform.betClickCount)
        assertEquals(RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT, engine.state.value.roundTransitionStage)
    }
}
