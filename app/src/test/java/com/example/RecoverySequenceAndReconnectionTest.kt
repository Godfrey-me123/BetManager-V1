package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutomationEngine
import com.example.data.engine.FloatingHandState
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.GameRecoveryState
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyRule
import com.example.data.model.StrategyRuleType
import com.example.service.ActiveTabState
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.FloatingHandsOverlayManager
import com.example.service.GamePhase
import com.example.service.OverlayInfo
import com.example.service.OverlayInteractionController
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecoverySequenceAndReconnectionTest {

    private class FlowFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "20.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var acceptBetOnClick: Boolean = true
        @Volatile var activeTab: ActiveTabState = ActiveTabState.BET
        @Volatile var autoCashOutState: SwitchState = SwitchState.OFF
        @Volatile var autoCashOutTarget: Double? = 1.10
        @Volatile var autoCashOutTargetText: String = "1.10"
        @Volatile var ribbonMultipliers: List<Double> = listOf(2.50, 3.10, 4.20)
        @Volatile var lastCrashMultiplier: Double? = null
        @Volatile var packageName: String = "com.android.chrome"
        @Volatile var gameName: String = "Aviator"
        @Volatile var detectedGameId: String? = "aviator"
        @Volatile var siteUrl: String = "SportyBet"
        @Volatile var fullUrl: String? = "https://www.sportybet.com/ke/games/aviator"
        @Volatile var platformHost: String? = "sportybet.com"
        @Volatile var platformScreenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE
        @Volatile var gameWindowVisible: Boolean = true
        @Volatile var lobbyCards: List<UiTarget> = emptyList()
        @Volatile var latestTimestampMs: Long = 500L

        val stakeBounds = RectBounds(100, 1480, 320, 1540)
        val betBounds = RectBounds(620, 1480, 960, 1580)
        val betTabBounds = RectBounds(120, 1380, 340, 1450)
        val autoTabBounds = RectBounds(360, 1380, 580, 1450)
        val autoSwitchBounds = RectBounds(260, 1600, 360, 1660)
        val autoTargetBounds = RectBounds(440, 1600, 680, 1660)

        var betClickCount = 0
        var lastClickedStakeText: String? = null
        var switchTapCount = 0
        var autoTabTapCount = 0
        var setTextAcoCount = 0
        var backPressCount = 0
        val tappedCoordinates = mutableListOf<Pair<Float, Float>>()

        fun buildMap(timestampMs: Long = latestTimestampMs): ScreenMap {
            if (timestampMs > latestTimestampMs) {
                latestTimestampMs = timestampMs
            }
            if (!gameWindowVisible) {
                return ScreenMap(
                    timestampMs = timestampMs,
                    packageName = packageName,
                    gameName = if (platformScreenType == PlatformScreenType.GAME_ACTIVE) gameName else "OtherScreen",
                    detectedGameId = if (platformScreenType == PlatformScreenType.GAME_ACTIVE) detectedGameId else null,
                    siteUrl = siteUrl,
                    fullUrl = fullUrl,
                    platformHost = platformHost,
                    platformScreenType = platformScreenType,
                    phase = GamePhase.UNKNOWN,
                    clickableTargets = lobbyCards,
                    viewportBounds = RectBounds(0, 0, 1080, 1920)
                )
            }
            val showAutoControls = activeTab == ActiveTabState.AUTO
            val stakeField = UiTarget(
                nodeId = "stake_field_1",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true
            )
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
                timestampMs = timestampMs,
                packageName = packageName,
                gameName = gameName,
                detectedGameId = detectedGameId,
                siteUrl = siteUrl,
                fullUrl = fullUrl,
                platformHost = platformHost,
                platformScreenType = platformScreenType,
                balance = balance,
                phase = phase,
                liveMultiplier = if (phase == GamePhase.IN_FLIGHT) 1.50 else null,
                lastCrashMultiplier = lastCrashMultiplier,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                betTabButton = UiTarget("tab_bet", betTabBounds, text = "Bet", isClickable = true, isEnabled = true, isVisible = true),
                autoTabButton = UiTarget("tab_auto", autoTabBounds, text = "Auto", isClickable = true, isEnabled = true, isVisible = true),
                activeTab = activeTab,
                autoCashOutState = if (showAutoControls) autoCashOutState else SwitchState.UNREADABLE,
                autoCashOutTarget = if (showAutoControls) autoCashOutTarget else null,
                autoCashOutSwitchTarget = if (showAutoControls) {
                    UiTarget(
                        nodeId = "aco_switch_1",
                        bounds = autoSwitchBounds,
                        text = autoCashOutState.name,
                        isCheckable = true,
                        isChecked = autoCashOutState == SwitchState.ON,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutTargetField = if (showAutoControls) {
                    UiTarget(
                        nodeId = "aco_target_1",
                        bounds = autoTargetBounds,
                        text = autoCashOutTargetText,
                        isEditable = true,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutStateSource = if (showAutoControls) "A11Y" else "NONE",
                autoCashOutTargetSource = if (showAutoControls) "A11Y" else "NONE",
                autoCashOutConfidence = 0.95f,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = buildMap()
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap()
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget = UiTarget(
            nodeId = "stake_field_1",
            bounds = stakeBounds,
            text = currentFieldText,
            isEditable = true,
            isEnabled = true,
            isVisible = true,
            isFocused = true
        )
        override fun performFocus(nodeId: String): Boolean = true
        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            when (nodeId) {
                "tab_auto" -> {
                    autoTabTapCount++
                    activeTab = ActiveTabState.AUTO
                }
                "tab_bet" -> {
                    activeTab = ActiveTabState.BET
                }
                "aco_switch_1" -> {
                    switchTapCount++
                    autoCashOutState = if (autoCashOutState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                }
                "bet_button_1" -> {
                    betClickCount++
                    lastClickedStakeText = currentFieldText
                    if (acceptBetOnClick) {
                        betAcceptedByGame = true
                        val stake = currentFieldText.toDoubleOrNull() ?: 0.0
                        balance = balance?.let { it - stake }
                    }
                }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            when (nodeId) {
                "stake_field_1" -> currentFieldText = text
                "aco_target_1" -> {
                    setTextAcoCount++
                    autoCashOutTargetText = text
                    autoCashOutTarget = text.toDoubleOrNull()
                }
            }
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            tappedCoordinates += x to y
            if (x in lobbyCards.firstOrNull()?.bounds?.let { it.left.toFloat()..it.right.toFloat() } ?: -1f..-1f) {
                return true
            }
            if (activeTab == ActiveTabState.AUTO &&
                x in autoSwitchBounds.left.toFloat()..autoSwitchBounds.right.toFloat() &&
                y in autoSwitchBounds.top.toFloat()..autoSwitchBounds.bottom.toFloat()
            ) {
                switchTapCount++
                autoCashOutState = if (autoCashOutState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                return true
            }
            if (x in autoTabBounds.left.toFloat()..autoTabBounds.right.toFloat() &&
                y in autoTabBounds.top.toFloat()..autoTabBounds.bottom.toFloat()
            ) {
                autoTabTapCount++
                activeTab = ActiveTabState.AUTO
                return true
            }
            if (phase == GamePhase.BETTING_OPEN &&
                x in betBounds.left.toFloat()..betBounds.right.toFloat() &&
                y in betBounds.top.toFloat()..betBounds.bottom.toFloat()
            ) {
                betClickCount++
                lastClickedStakeText = currentFieldText
                if (acceptBetOnClick) {
                    betAcceptedByGame = true
                    val stake = currentFieldText.toDoubleOrNull() ?: 0.0
                    balance = balance?.let { it - stake }
                }
                return true
            }
            return true
        }

        override fun performGlobalBack(): Boolean {
            backPressCount++
            return true
        }
    }

    private class FakeOverlayController(
        private val rects: List<RectBounds>
    ) : OverlayInteractionController {
        var hideCalls = 0
        var restoreCalls = 0
        var currentlyHidden = false

        override fun overlappingBounds(targetBounds: RectBounds?): List<RectBounds> {
            if (currentlyHidden) return emptyList()
            if (targetBounds == null) return rects
            return rects.filter { it.overlaps(targetBounds) }
        }

        override suspend fun hideTemporarily(targetBounds: RectBounds?): Boolean {
            hideCalls++
            currentlyHidden = true
            return true
        }

        override suspend fun restoreAfterInteraction(waitForKeyboardClose: Boolean): Boolean {
            restoreCalls++
            currentlyHidden = false
            return true
        }
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: FlowFakePlatform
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
        platform = FlowFakePlatform()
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

    private suspend fun startAndDetectGame(syncTimestampMs: Long = 500L) {
        val savedPhase = platform.phase
        platform.phase = GamePhase.UNKNOWN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(syncTimestampMs))
        scheduler.stopHeartbeat()
        platform.phase = savedPhase
    }

    private suspend fun enableTwoLowStrategy(threshold: Double = 2.0, count: Int = 2) {
        repository.insertRule(
            StrategyRule(
                name = "After $count Lows",
                description = "Wait for $count consecutive < ${threshold}x",
                type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                enabled = true,
                thresholdMultiplier = threshold,
                consecutiveCount = count
            )
        )
    }

    // 1. Fresh launch and supported game detection
    @Test
    fun scenario01_freshLaunchAndSupportedGameDetection() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        platform.phase = GamePhase.BETTING_OPEN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(1000L))
        scheduler.stopHeartbeat()

        val ui = engine.state.value
        assertTrue(ui.isRunning)
        assertTrue(ui.phase == GamePhase.BETTING_OPEN)
        assertEquals(GameRecoveryState.SESSION_ACTIVE, ui.recoveryState)
        assertTrue(ui.gameName.contains("Aviator", ignoreCase = true))
        val snapshot = repository.getGameSessionSnapshot()
        assertNotNull(snapshot)
        assertEquals(GameRecoveryState.SESSION_ACTIVE, snapshot?.recoveryState)
        assertEquals("aviator", snapshot?.gameId)
        assertEquals(0, platform.betClickCount)
    }

    // 2. Automatic ACO setup without touching or dragging a betting hand
    @Test
    fun scenario02_automaticAcoSetupWithoutTouchingBettingHand() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        // Deliberately do NOT calibrate/place any floating betting or cashout hand bounds.
        assertEquals(0, repository.getAllNormalizedRois().size)

        startAndDetectGame(syncTimestampMs = 500L)
        assertEquals(0, platform.betClickCount)

        val acoReady = engine.verifyAndConfigureAutoCashOutNow(preferredBounds = null)
        assertTrue("ACO must configure independently without hand calibration", acoReady)
        assertEquals(ActiveTabState.AUTO, platform.activeTab)
        assertEquals(SwitchState.ON, platform.autoCashOutState)
        assertEquals(2.00, platform.autoCashOutTarget ?: 0.0, 0.001)
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(0, platform.betClickCount)
    }

    // 3. Betting starts only after ACO is verified and a strategy signal exists
    @Test
    fun scenario03_bettingStartsOnlyAfterAcoVerifiedAndStrategySignal() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        enableTwoLowStrategy(threshold = 2.0, count = 2)
        startAndDetectGame(syncTimestampMs = 500L)

        // First: strategy signal becomes valid while ACO is still OFF -> must NOT bet.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 1.35
        platform.ribbonMultipliers = listOf(1.35, 2.40)
        engine.handleScreenEvent(platform.buildMap(1500L))

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 1.45
        platform.ribbonMultipliers = listOf(1.45, 1.35, 2.40)
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals("ACO OFF must block betting even with valid strategy signal", 0, platform.betClickCount)

        // Second: Reset with high crash (no strategy signal), configure ACO in BETTING_OPEN -> must NOT bet merely because ACO is READY.
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 3.20
        platform.ribbonMultipliers = listOf(3.20, 1.45, 1.35)
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        engine.handleScreenEvent(platform.buildMap(3500L))
        assertEquals("Must never bet merely because ACO is READY when no strategy signal exists", 0, platform.betClickCount)

        // Third: ACO READY + 2 consecutive lows -> places exactly 1 bet.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(4000L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 3.20)
        engine.handleScreenEvent(platform.buildMap(4500L))
        assertEquals(0, platform.betClickCount)

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(5000L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 1.60
        platform.ribbonMultipliers = listOf(1.60, 1.50, 3.20)
        engine.handleScreenEvent(platform.buildMap(5500L))
        assertEquals("ACO READY + valid strategy signal should place 1 bet", 1, platform.betClickCount)
    }

    // 4. Correct stake placement and duplicate prevention
    @Test
    fun scenario04_correctStakePlacementAndDuplicatePrevention() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 35.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        platform.activeTab = ActiveTabState.AUTO
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"
        platform.currentFieldText = "10.00"

        startAndDetectGame(syncTimestampMs = 500L)
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)
        assertEquals("35.00", platform.lastClickedStakeText)

        // Repeated scans in the same BETTING_OPEN round must NEVER place a duplicate bet.
        engine.handleScreenEvent(platform.buildMap(1300L))
        engine.handleScreenEvent(platform.buildMap(1600L))
        assertEquals("Duplicate scans in same round must not re-bet", 1, platform.betClickCount)
    }

    // 5. Confirmed loss advances recovery correctly (and unplaced bet does not)
    @Test
    fun scenario05_confirmedLossAdvancesRecoveryAndUnplacedDoesNot() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        startAndDetectGame(syncTimestampMs = 500L)

        // Bet 1: 20.00 -> confirmed loss at 1.40x
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        if (platform.betClickCount != 1) {
            val logs = database.betManagerDao().observeLogs().first().take(10).map { "${it.category}: ${it.message} (${it.details})" }
            assertEquals("status=${engine.state.value.statusLine} logs=$logs", 1, platform.betClickCount)
        }
        assertEquals("20.00", platform.lastClickedStakeText)

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1500L))
        platform.betAcceptedByGame = false
        platform.lastCrashMultiplier = 1.40
        platform.ribbonMultipliers = listOf(1.40, 2.50)
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(2000L))

        assertEquals(1, engine.state.value.consecutiveLosses)
        assertEquals(40.0, engine.state.value.currentStake, 0.001)

        // Next round click NOT accepted -> resolve as unplaced -> recovery must NOT advance!
        platform.acceptBetOnClick = false
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals(2, platform.betClickCount)
        assertEquals("40.00", platform.lastClickedStakeText)
        assertEquals(1, engine.state.value.consecutiveLosses)
        assertEquals(40.0, engine.state.value.currentStake, 0.001)

        // Accept bet at 40.00 -> confirmed loss at 1.25x -> advances to 80.00
        platform.acceptBetOnClick = true
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(3000L))
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(3200L))
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(3600L))
        assertEquals(3, platform.betClickCount)
        assertEquals("40.00", platform.lastClickedStakeText)

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(4000L))
        platform.betAcceptedByGame = false
        platform.lastCrashMultiplier = 1.25
        platform.ribbonMultipliers = listOf(1.25, 1.40)
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(4500L))

        assertEquals(2, engine.state.value.consecutiveLosses)
        assertEquals(80.0, engine.state.value.currentStake, 0.001)
    }

    // 6. Confirmed win resets recovery correctly when configured
    @Test
    fun scenario06_confirmedWinResetsRecoveryWhenConfigured() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                afterLoss = AfterLossMode.DOUBLE,
                resetAfterWin = true,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        platform.activeTab = ActiveTabState.AUTO
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"
        startAndDetectGame(syncTimestampMs = 500L)
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())

        // Round 1: Bet 20 -> confirmed loss -> next stake = 40
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1500L))
        platform.betAcceptedByGame = false
        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 2.50)
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals(40.0, engine.state.value.currentStake, 0.001)

        // Round 2: Bet 40 -> confirmed win at 2.40x -> resets stake to base 20.00
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals("40.00", platform.lastClickedStakeText)

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(3000L))
        platform.betAcceptedByGame = false
        platform.balance = (platform.balance ?: 940.0) + 80.0
        platform.lastCrashMultiplier = 2.40
        platform.ribbonMultipliers = listOf(2.40, 1.50)
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(3500L))

        assertEquals(0, engine.state.value.consecutiveLosses)
        assertEquals(20.0, engine.state.value.currentStake, 0.001)
    }

    // 7. No betting during flight
    @Test
    fun scenario07_noBettingDuringFlight() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        platform.activeTab = ActiveTabState.AUTO
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"
        startAndDetectGame(syncTimestampMs = 500L)
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        engine.handleScreenEvent(platform.buildMap(1400L))
        engine.handleScreenEvent(platform.buildMap(1800L))

        assertEquals("Must never bet during IN_FLIGHT", 0, platform.betClickCount)
    }

    // 8. No betting while settlement is unresolved (even after timeout)
    @Test
    fun scenario08_noBettingWhileSettlementUnresolved() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                afterLoss = AfterLossMode.DOUBLE,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        startAndDetectGame(syncTimestampMs = 500L)

        // Place Round 1 bet at t=1000 (balance goes 1000 -> 980)
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount)
        assertEquals(980.0, platform.balance ?: 0.0, 0.001)

        // Flight starts, then new round opens WITHOUT crash multiplier or balance resolution;
        // even >35s later, bet stays pending and must NOT be guessed or replaced with a new bet.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1500L))

        platform.betAcceptedByGame = false
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(40_000L))

        assertEquals("Must not place a new bet while prior settlement is unresolved", 1, platform.betClickCount)
        assertEquals("Unresolved bet must not change loss streak", 0, engine.state.value.consecutiveLosses)
        assertEquals("Unresolved bet must not double stake", 20.0, engine.state.value.currentStake, 0.001)
        assertTrue(engine.pendingSettlementCount() >= 1)

        // Once resolved (confirmed loss -> balance stays 980 + crash 1.30x), progression updates once & new bet unlocks.
        assertTrue(engine.resolvePendingSettlementManually(won = false))
        assertEquals(0, engine.pendingSettlementCount())
        assertEquals(1, engine.state.value.consecutiveLosses)
        assertEquals(40.0, engine.state.value.currentStake, 0.001)

        engine.handleScreenEvent(platform.buildMap(41_000L))
        assertEquals("Betting resumes once pending settlement is resolved", 2, platform.betClickCount)
        assertEquals("40.00", platform.lastClickedStakeText)
    }

    // 9. Accidental game exit triggers automatic return
    @Test
    fun scenario09_accidentalGameExitTriggersAutomaticReturn() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        var launchedPkg: String? = null
        var launchedUrl: String? = null
        var launchCount = 0
        engine.appLauncher = { pkg, url ->
            launchCount++
            launchedPkg = pkg
            launchedUrl = url
            true
        }

        platform.phase = GamePhase.BETTING_OPEN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(1000L))
        scheduler.stopHeartbeat()

        // Accidental exit to device home / external app (2 scans across MAX_CONFIRM_MISSING_MS)
        platform.gameWindowVisible = false
        platform.packageName = "com.sec.android.app.launcher"
        platform.fullUrl = null
        platform.platformHost = null
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        engine.handleScreenEvent(platform.buildMap(2500L))
        val exitMap = platform.buildMap(4000L)
        engine.handleScreenEvent(exitMap)

        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)
        var attemptOk = engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 4100L)
        if (!attemptOk && launchCount == 0) {
            val deadline = System.currentTimeMillis() + 600L
            while (!attemptOk && launchCount == 0 && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(25L)
                if (launchCount == 0) {
                    attemptOk = engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 4100L)
                }
            }
        }
        assertTrue(attemptOk || (launchCount == 1 && engine.state.value.recoveryState == GameRecoveryState.VERIFYING_GAME))
        assertEquals(1, launchCount)
        assertEquals("com.android.chrome", launchedPkg)
        assertEquals("https://www.sportybet.com/ke/games/aviator", launchedUrl)
        assertEquals(GameRecoveryState.VERIFYING_GAME, engine.state.value.recoveryState)

        // Immediate duplicate call within cooldown must be ignored (prevents competing reconnection attempts)
        assertFalse(engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 4300L))
        assertEquals(1, launchCount)
    }

    // 10. Reopened game triggers ACO verification and setup again before betting
    @Test
    fun scenario10_reopenedGameInvalidatesAcoAndReconfiguresBeforeBetting() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        engine.appLauncher = { _, _ -> true }
        platform.activeTab = ActiveTabState.AUTO
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"
        startAndDetectGame(syncTimestampMs = 500L)
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)

        // Simulate accidental game exit (browser reloads / drops to launcher)
        platform.gameWindowVisible = false
        platform.packageName = "com.sec.android.app.launcher"
        platform.fullUrl = null
        platform.platformHost = null
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        engine.handleScreenEvent(platform.buildMap(2000L))
        engine.handleScreenEvent(platform.buildMap(3500L))
        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)
        assertFalse(
            "Exit must invalidate prior ACO READY status",
            engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY
        )

        // Game reloads with ACO toggle back OFF and default target 1.10 on Bet tab
        platform.gameWindowVisible = true
        platform.packageName = "com.android.chrome"
        platform.fullUrl = "https://www.sportybet.com/ke/games/aviator"
        platform.platformHost = "sportybet.com"
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        platform.activeTab = ActiveTabState.BET
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.10
        platform.autoCashOutTargetText = "1.10"
        platform.phase = GamePhase.BETTING_OPEN

        engine.handleScreenEvent(platform.buildMap(5000L))
        assertEquals(GameRecoveryState.SESSION_ACTIVE, engine.state.value.recoveryState)
        assertEquals("Betting must stay blocked on reopened game until ACO is re-verified", 0, platform.betClickCount)

        // Independent ACO controller reconfigures switch & target, then betting proceeds normally
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(SwitchState.ON, platform.autoCashOutState)
        assertEquals(2.00, platform.autoCashOutTarget ?: 0.0, 0.001)

        engine.handleScreenEvent(platform.buildMap(5500L))
        assertEquals("Betting resumes after ACO re-verification", 1, platform.betClickCount)
    }

    // 11. Recovery progression and pending settlement survive reconnection
    @Test
    fun scenario11_recoveryAndPendingSettlementSurviveReconnection() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        engine.appLauncher = { _, _ -> true }
        startAndDetectGame(syncTimestampMs = 500L)

        // Round 1: confirmed loss at 1.30x -> streak=1, stake=40
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1500L))
        platform.betAcceptedByGame = false
        platform.lastCrashMultiplier = 1.30
        platform.ribbonMultipliers = listOf(1.30, 2.50)
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals(40.0, engine.state.value.currentStake, 0.001)

        // Round 2: places 40.00 bet, enters flight, then game accidentally exits while unresolved!
        platform.lastCrashMultiplier = null
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals("40.00", platform.lastClickedStakeText)
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(3000L))

        platform.gameWindowVisible = false
        platform.packageName = "com.sec.android.app.launcher"
        platform.fullUrl = null
        platform.platformHost = null
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        engine.handleScreenEvent(platform.buildMap(3500L))
        val exitMap = platform.buildMap(5000L)
        engine.handleScreenEvent(exitMap)
        assertTrue(engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 5100L))

        // Return to game -> streak, stake=40, and unresolved pending settlement MUST all be intact
        platform.gameWindowVisible = true
        platform.packageName = "com.android.chrome"
        platform.fullUrl = "https://www.sportybet.com/ke/games/aviator"
        platform.platformHost = "sportybet.com"
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(6500L))

        assertEquals(1, engine.state.value.consecutiveLosses)
        assertEquals(40.0, engine.state.value.currentStake, 0.001)
        assertEquals(1, engine.pendingSettlementCount())
        assertEquals("Pending settlement surviving reconnection must still block new bet", 2, platform.betClickCount)

        // Confirm Round 2 lost (balance unchanged + crash) -> advances to 80.00
        assertTrue(engine.resolvePendingSettlementManually(won = false))
        assertEquals(2, engine.state.value.consecutiveLosses)
        assertEquals(80.0, engine.state.value.currentStake, 0.001)
        assertEquals(0, engine.pendingSettlementCount())
    }

    // 12. Overlay does not block controls or overwrite actual system state
    @Test
    fun scenario12_overlayDoesNotBlockControlsAndBubbleColorMatchesAuthoritativeState() = runBlocking {
        // Part A: Authoritative bubble color reflects engine readiness/alarm/recovery,
        // NOT transient per-round FloatingHandState changes.
        val readyUi = OverlayInfo(
            isRunning = true,
            serviceConnected = true,
            recoveryState = GameRecoveryState.SESSION_ACTIVE,
            gameAutoCashOutEnabled = true,
            gameAutoCashOutStatus = AutoCashOutConfigStatus.READY,
            handState = FloatingHandState.READY
        )
        val sameSessionWaitingHand = readyUi.copy(handState = FloatingHandState.WAITING)
        val sameSessionLockedHand = readyUi.copy(handState = FloatingHandState.LOCKED)
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_READY,
            FloatingHandsOverlayManager.resolveBubbleStrokeColor(readyUi)
        )
        assertEquals(
            "Transient handState must not flicker BM bubble color",
            FloatingHandsOverlayManager.resolveBubbleStrokeColor(readyUi),
            FloatingHandsOverlayManager.resolveBubbleStrokeColor(sameSessionWaitingHand)
        )
        assertEquals(
            FloatingHandsOverlayManager.resolveBubbleStrokeColor(readyUi),
            FloatingHandsOverlayManager.resolveBubbleStrokeColor(sameSessionLockedHand)
        )
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_WAITING,
            FloatingHandsOverlayManager.resolveBubbleStrokeColor(
                readyUi.copy(recoveryState = GameRecoveryState.GAME_MISSING)
            )
        )
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_ALERT,
            FloatingHandsOverlayManager.resolveBubbleStrokeColor(
                readyUi.copy(isAlarmActive = true)
            )
        )

        // Part B: Overlapping overlay hides temporarily during verified ACO control interaction, then restores.
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        val blockingOverlay = FakeOverlayController(
            rects = listOf(RectBounds(250, 1590, 380, 1670)) // overlaps ACO switch at 260..360
        )
        engine.overlayBoundsProvider = { blockingOverlay.overlappingBounds(null) }
        engine.overlayController = blockingOverlay

        startAndDetectGame(syncTimestampMs = 500L)
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertTrue(blockingOverlay.hideCalls >= 1)
        assertTrue(blockingOverlay.restoreCalls >= 1)
        assertFalse("Overlay must be restored after ACO configuration completes", blockingOverlay.currentlyHidden)
        assertEquals(SwitchState.ON, platform.autoCashOutState)
        assertEquals(2.00, platform.autoCashOutTarget ?: 0.0, 0.001)
    }
}
