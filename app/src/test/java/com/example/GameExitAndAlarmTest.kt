package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.GameAdapterRegistry
import com.example.data.engine.GameSessionRecoveryManager
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.GameRecoveryState
import com.example.data.model.StrategyConfig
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GameExitAndAlarmTest {

    private class RegressionPlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "20.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var autoCashOutState: SwitchState = SwitchState.OFF
        @Volatile var autoCashOutTarget: Double? = null
        @Volatile var ribbonMultipliers: List<Double> = listOf(2.50, 3.10, 4.20)
        @Volatile var lastCrashMultiplier: Double? = null
        @Volatile var packageName: String = "com.android.chrome"
        @Volatile var gameName: String = "Aviator"
        @Volatile var siteUrl: String = "SportyBet"
        @Volatile var fullUrl: String? = "https://www.sportybet.com/ke/games/aviator"
        @Volatile var platformHost: String? = "sportybet.com"
        @Volatile var detectedGameId: String? = null
        @Volatile var platformScreenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE
        @Volatile var gameWindowVisible: Boolean = true
        @Volatile var imeWindowOpen: Boolean = false
        @Volatile var activeTab: com.example.service.ActiveTabState = com.example.service.ActiveTabState.UNKNOWN
        @Volatile var exposeAutoControls: Boolean = false

        val betBounds = RectBounds(100, 160, 300, 220)
        val cashOutBounds = RectBounds(500, 160, 700, 220)
        val stakeBounds = RectBounds(100, 100, 300, 150)
        val autoTabBounds = RectBounds(340, 40, 500, 90)
        val autoSwitchBounds = RectBounds(340, 240, 420, 290)
        val autoTargetBounds = RectBounds(440, 240, 580, 290)

        var betClickedCount = 0
        var cashOutClickedCount = 0
        val tappedCoordinates = mutableListOf<Pair<Float, Float>>()

        fun buildMap(timestampMs: Long = System.currentTimeMillis()): ScreenMap {
            if (!gameWindowVisible) {
                return ScreenMap(
                    timestampMs = timestampMs,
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

            val showAcoRow = exposeAutoControls && activeTab == com.example.service.ActiveTabState.AUTO
            return ScreenMap(
                timestampMs = timestampMs,
                packageName = packageName,
                gameName = gameName,
                siteUrl = siteUrl,
                fullUrl = fullUrl,
                platformHost = platformHost,
                detectedGameId = detectedGameId,
                platformScreenType = platformScreenType,
                balance = balance,
                phase = phase,
                liveMultiplier = if (phase == GamePhase.IN_FLIGHT) 11.19 else null,
                lastCrashMultiplier = lastCrashMultiplier,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                cashOutButton = cashOutBtn,
                autoTabButton = if (exposeAutoControls) {
                    UiTarget(
                        nodeId = "auto_tab_1",
                        bounds = autoTabBounds,
                        text = "Auto",
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                activeTab = activeTab,
                autoCashOutState = if (!exposeAutoControls || showAcoRow) autoCashOutState else SwitchState.UNREADABLE,
                autoCashOutTarget = if (!exposeAutoControls || showAcoRow) autoCashOutTarget else null,
                autoCashOutSwitchTarget = if (showAcoRow) {
                    UiTarget(
                        nodeId = "auto_switch_1",
                        bounds = autoSwitchBounds,
                        text = "Auto Cash Out",
                        isCheckable = true,
                        isChecked = autoCashOutState == SwitchState.ON,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutTargetField = if (showAcoRow) {
                    UiTarget(
                        nodeId = "auto_target_1",
                        bounds = autoTargetBounds,
                        text = autoCashOutTarget?.toString().orEmpty(),
                        isEditable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                hasImeWindow = imeWindowOpen,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)

        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap()

        override fun detectBetTargetAt(handBounds: RectBounds): DetectedHandTarget? {
            if (!handBounds.overlaps(betBounds)) return null
            return DetectedHandTarget(
                betButton = UiTarget(
                    nodeId = "bet_button_1",
                    bounds = betBounds,
                    text = "BET",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                stakeField = UiTarget(
                    nodeId = "stake_field_1",
                    bounds = stakeBounds,
                    text = currentFieldText,
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                panelIndex = 1,
                matchReason = "Detected BET button"
            )
        }

        override fun detectCashOutTargetAt(handBounds: RectBounds): DetectedCashOutTarget? {
            if (!handBounds.overlaps(cashOutBounds)) return null
            return DetectedCashOutTarget(
                cashOutButton = UiTarget(
                    nodeId = "cashout_button_1",
                    bounds = cashOutBounds,
                    text = "CASH OUT",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                panelIndex = 2,
                matchReason = "Detected CASHOUT button"
            )
        }

        override fun hasExternalWindowAt(bounds: RectBounds): Boolean = true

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

        override fun hasImeWindow(): Boolean = imeWindowOpen

        override fun performNodeClick(nodeId: String): Boolean {
            when (nodeId) {
                "bet_button_1" -> {
                    betClickedCount++
                    betAcceptedByGame = true
                    val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                    balance = balance?.let { it - staked }
                }
                "cashout_button_1" -> {
                    cashOutClickedCount++
                    tappedCoordinates += cashOutBounds.centerX to cashOutBounds.centerY
                }
                "auto_tab_1" -> {
                    activeTab = com.example.service.ActiveTabState.AUTO
                }
                "auto_switch_1" -> {
                    autoCashOutState = if (autoCashOutState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            if (nodeId == "auto_target_1") {
                autoCashOutTarget = text.toDoubleOrNull()
            } else {
                currentFieldText = text
            }
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            tappedCoordinates += x to y
            if (x in cashOutBounds.left.toFloat()..cashOutBounds.right.toFloat() &&
                y in cashOutBounds.top.toFloat()..cashOutBounds.bottom.toFloat()
            ) {
                cashOutClickedCount++
            } else {
                betClickedCount++
                betAcceptedByGame = true
            }
            return true
        }

        override fun performGlobalBack(): Boolean = true
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: RegressionPlatform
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
        platform = RegressionPlatform()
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

    private suspend fun startAndSync(syncTimestampMs: Long = 500L) {
        val savedPhase = platform.phase
        platform.phase = GamePhase.UNKNOWN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(syncTimestampMs))
        scheduler.stopHeartbeat()
        platform.phase = savedPhase
    }

    // 1. Existing signal and pattern requirements remain enforced.
    @Test
    fun existingSignalAndPatternRequirementsRemainEnforced() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES
            )
        )
        repository.insertRule(
            StrategyRule(
                name = "After 2 Lows",
                description = "Wait for 2 consecutive < 2.00x",
                type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                enabled = true,
                thresholdMultiplier = 2.0,
                consecutiveCount = 2
            )
        )
        startAndSync()

        // Baseline scan (0 recorded live crashes yet) -> no bet.
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(0, platform.betClickedCount)

        // 1st low crash (1.40x) -> 1 of 2 lows, pattern not met yet -> no bet.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1500L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 1.40
        platform.ribbonMultipliers = listOf(1.40, 2.50, 3.10)
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals("Only 1 low crash observed, pattern requires 2", 0, platform.betClickedCount)

        // 2nd consecutive low crash (1.60x) -> pattern met -> engine bets!
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2500L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 1.60
        platform.ribbonMultipliers = listOf(1.60, 1.40, 2.50)
        engine.handleScreenEvent(platform.buildMap(3000L))
        assertEquals("2 consecutive low crashes satisfy rule and trigger 1 Bet", 1, platform.betClickedCount)
    }

    // 2. The app does not begin betting every round unless configured to do so.
    @Test
    fun appDoesNotBetEveryRoundUnlessConfigured() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES
            )
        )
        repository.insertRule(
            StrategyRule(
                name = "After 3 Lows",
                description = "Wait for 3 consecutive < 2.00x",
                type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                enabled = true,
                thresholdMultiplier = 2.0,
                consecutiveCount = 3
            )
        )
        startAndSync()

        // Run multiple BETTING_OPEN rounds with high (> 2.0x) crashes -> zero bets placed.
        engine.handleScreenEvent(platform.buildMap(1000L))
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1500L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 3.20
        platform.ribbonMultipliers = listOf(3.20, 2.50, 3.10)
        engine.handleScreenEvent(platform.buildMap(2000L))

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2500L))
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = 4.50
        platform.ribbonMultipliers = listOf(4.50, 3.20, 2.50)
        engine.handleScreenEvent(platform.buildMap(3000L))

        assertEquals(0, platform.betClickedCount)
    }

    // 3. Existing stake progression modes remain unchanged (DOUBLE, ADD, KEEP).
    @Test
    fun existingStakeProgressionModesRemainUnchanged() = runBlocking {
        // Verify ADD mode via real AutomationEngine bet + loss.
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.ADD,
                addAmount = 15.0,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        startAndSync()

        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        engine.handleScreenEvent(platform.buildMap(1000L))
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.20
        platform.ribbonMultipliers = listOf(1.20, 2.50, 3.10)
        engine.handleScreenEvent(platform.buildMap(3000L))
        assertEquals(35.0, engine.state.value.currentStake, 0.001)

        // Verify KEEP mode preserves base stake on loss.
        engine.stop()
        engine.resetProgressionToBase()
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.KEEP,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.BETTING_OPEN
        platform.balance = 1000.0
        startAndSync(syncTimestampMs = 3500L)
        engine.handleScreenEvent(platform.buildMap(4000L))
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(5000L))
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.30
        platform.ribbonMultipliers = listOf(1.30, 1.20, 2.50)
        engine.handleScreenEvent(platform.buildMap(6000L))
        assertEquals(20.0, engine.state.value.currentStake, 0.001)
    }

    // 4. Existing bet and cash-out hand coordinates remain unchanged.
    @Test
    fun existingBetAndCashOutHandCoordinatesRemainUnchanged() = runBlocking {
        repository.saveConfig(StrategyConfig(baseStake = 20.0))
        startAndSync()

        // Drag & drop BET hand onto BET button; confirm calibrated coordinates stay independent.
        val betDone = CountDownLatch(1)
        engine.onBetHandDraggedAndDropped(platform.betBounds) { _, _ -> betDone.countDown() }
        assertTrue(betDone.await(2, TimeUnit.SECONDS))
        assertEquals(platform.betBounds, engine.activeTargetBounds())

        // Drag & drop CASHOUT hand onto CASHOUT button; verify BET target didn't shift.
        val cashOutCalDone = CountDownLatch(1)
        engine.onCashOutHandDraggedAndDropped(platform.cashOutBounds) { ok, _ ->
            if (ok) cashOutCalDone.countDown()
        }
        assertTrue(cashOutCalDone.await(2, TimeUnit.SECONDS))
        assertEquals(platform.betBounds, engine.activeTargetBounds())
        assertEquals(platform.cashOutBounds, engine.activeCashOutTargetBounds())

        // Trigger manual CASHOUT during flight; verify only CASHOUT coordinates/button are clicked.
        val initialBetClicks = platform.betClickedCount
        platform.phase = GamePhase.IN_FLIGHT
        platform.betAcceptedByGame = true
        val cashOutClickDone = CountDownLatch(1)
        engine.triggerManualHandCashOut { _, _ -> cashOutClickDone.countDown() }
        assertTrue(cashOutClickDone.await(2, TimeUnit.SECONDS))

        assertEquals(initialBetClicks, platform.betClickedCount)
        assertEquals(1, platform.cashOutClickedCount)
    }

    // 5. Existing game detection remains functional.
    @Test
    fun existingGameDetectionRemainsFunctional() = runBlocking {
        repository.saveConfig(StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES))
        startAndSync()

        platform.gameName = "Aviator"
        platform.fullUrl = "https://www.sportybet.com/ke/games/aviator"
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals("Aviator", engine.state.value.gameName)

        platform.gameName = "JetX"
        platform.fullUrl = "https://www.sportybet.com/ke/games/jetx"
        val jetxMap = platform.buildMap(2000L)
        engine.handleScreenEvent(jetxMap)
        assertEquals("jetx", GameAdapterRegistry.resolveForScreenMap(jetxMap).gameId)
        assertEquals("JetX", engine.state.value.gameName)
    }

    // 6. Existing settlement verification remains functional.
    @Test
    fun existingSettlementVerificationRemainsFunctional() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                cashOutTarget = 2.0,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        startAndSync()

        // Bet 20.00 -> balance 1000 -> 980.
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(980.0, platform.balance!!, 0.01)

        // Crash >= 2.00x WITHOUT payout balance increase -> stays pending (multiplier alone never wins when balance tracked).
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 2.40
        platform.ribbonMultipliers = listOf(2.40, 2.50, 3.10)
        engine.handleScreenEvent(platform.buildMap(3000L))
        assertEquals(20.0, engine.state.value.currentStake, 0.001)
        assertTrue(engine.state.value.statusLine.contains("unverified", ignoreCase = true) ||
            engine.state.value.statusLine.contains("pending", ignoreCase = true) ||
            repository.getRecentRounds().none { it.won == true })

        // Balance payout lands (1020.0) -> settles verified WIN.
        platform.phase = GamePhase.BETTING_OPEN
        platform.balance = 1020.0
        engine.handleScreenEvent(platform.buildMap(4000L))
        assertTrue(repository.getRecentRounds().any { it.won == true && it.profitDelta > 0.0 })
    }

    // 7. Existing game-exit alarm behaviour remains functional (verified via real AutomationEngine + AlarmAudioController).
    @Test
    fun existingGameExitAlarmBehaviourRemainsFunctional() = runBlocking {
        repository.saveConfig(StrategyConfig(bettingMode = BettingMode.USE_STRATEGY_RULES))
        startAndSync()

        // A. Active game on SportyBet Aviator -> no alarm.
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(GameRecoveryState.SESSION_ACTIVE, engine.state.value.recoveryState)
        assertFalse(AlarmAudioController.isAlarmRinging.value)

        // B. Single temporary empty scan -> no alarm.
        platform.gameWindowVisible = false
        platform.platformHost = null
        platform.fullUrl = null
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        engine.handleScreenEvent(platform.buildMap(1200L))
        assertFalse(AlarmAudioController.isAlarmRinging.value)

        // C. Missing URL with browser package -> no alarm.
        platform.gameWindowVisible = true
        platform.packageName = "com.android.chrome"
        platform.platformHost = null
        platform.fullUrl = null
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        engine.handleScreenEvent(platform.buildMap(1500L))
        assertEquals(GameRecoveryState.SESSION_ACTIVE, engine.state.value.recoveryState)
        assertFalse(AlarmAudioController.isAlarmRinging.value)

        // D. Provider iframe host (spribe.co) -> no alarm.
        assertTrue(GameSessionRecoveryManager.isProviderHost("spribe.co"))
        platform.platformHost = "spribe.co"
        platform.fullUrl = "https://launch.spribe.io/game/aviator"
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals(GameRecoveryState.SESSION_ACTIVE, engine.state.value.recoveryState)
        assertFalse(AlarmAudioController.isAlarmRinging.value)

        // E. Loading / redraw screen -> no alarm.
        platform.gameWindowVisible = false
        platform.platformHost = "sportybet.com"
        platform.platformScreenType = PlatformScreenType.LOADING_OR_ERROR
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertFalse(AlarmAudioController.isAlarmRinging.value)

        // Recover back cleanly before testing foreground / IME / exit scenarios.
        platform.gameWindowVisible = true
        platform.platformHost = "sportybet.com"
        platform.fullUrl = "https://www.sportybet.com/ke/games/aviator"
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        engine.handleScreenEvent(platform.buildMap(3000L))
        assertFalse(AlarmAudioController.isAlarmRinging.value)

        // F. BetManager foreground, system permission dialog, or open keyboard -> no alarm.
        platform.gameWindowVisible = false
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        platform.packageName = context.packageName
        engine.handleScreenEvent(platform.buildMap(3500L))
        assertFalse(AlarmAudioController.isAlarmRinging.value)

        platform.packageName = "com.google.android.permissioncontroller"
        engine.handleScreenEvent(platform.buildMap(5000L))
        assertFalse(AlarmAudioController.isAlarmRinging.value)

        platform.packageName = "com.android.chrome"
        platform.imeWindowOpen = true
        engine.handleScreenEvent(platform.buildMap(6500L))
        assertFalse(AlarmAudioController.isAlarmRinging.value)
        platform.imeWindowOpen = false

        // Recover cleanly again.
        platform.gameWindowVisible = true
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        engine.handleScreenEvent(platform.buildMap(7000L))

        // G. Actual exit to platform lobby -> alarm activates immediately.
        platform.gameWindowVisible = false
        platform.platformScreenType = PlatformScreenType.GAME_LOBBY
        engine.handleScreenEvent(platform.buildMap(8000L))
        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)
        assertTrue("Lobby exit must ring real AlarmAudioController", AlarmAudioController.isAlarmRinging.value)

        // H. Returning to the selected game -> alarm stops automatically.
        platform.gameWindowVisible = true
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        engine.handleScreenEvent(platform.buildMap(9000L))
        assertEquals(GameRecoveryState.SESSION_ACTIVE, engine.state.value.recoveryState)
        assertFalse("Returning to game must stop exit alarm", AlarmAudioController.isAlarmRinging.value)

        // I. Actual exit to external app (YouTube) -> alarm activates after confirmation scans.
        platform.gameWindowVisible = false
        platform.packageName = "com.google.android.youtube"
        platform.platformHost = "youtube.com"
        platform.fullUrl = null
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        engine.handleScreenEvent(platform.buildMap(10_000L))
        assertFalse("Single external scan must wait for confirmation", AlarmAudioController.isAlarmRinging.value)
        engine.handleScreenEvent(platform.buildMap(11_500L))
        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)
        assertTrue("Confirmed exit to another app must ring exit alarm", AlarmAudioController.isAlarmRinging.value)
    }

    // 8. Existing session isolation and game-specific state remain intact.
    @Test
    fun existingSessionIsolationAndGameSpecificStateRemainIntact() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES
            )
        )
        repository.insertRule(
            StrategyRule(
                name = "After 2 Lows",
                description = "2 consecutive < 2.00x",
                type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                enabled = true,
                thresholdMultiplier = 2.0,
                consecutiveCount = 2
            )
        )
        startAndSync()

        // Observe 1 low crash on Aviator (1.50x).
        engine.handleScreenEvent(platform.buildMap(1000L))
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1500L))
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 2.50, 3.10)
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals(1, engine.state.value.recordedMultipliers.size)

        // Switch to JetX mid-session -> recovery pauses crash tracking for Aviator and does not mix JetX crashes or bet!
        platform.gameName = "JetX"
        platform.fullUrl = "https://www.sportybet.com/ke/games/jetx"
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.20
        platform.ribbonMultipliers = listOf(1.20, 1.50, 2.50)
        engine.handleScreenEvent(platform.buildMap(3000L))
        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)
        assertEquals(listOf(1.50), engine.state.value.recordedMultipliers)
        assertEquals(0, platform.betClickedCount)

        // Start a fresh session on JetX -> JetX starts with isolated empty live history and 1 low crash does NOT combine with Aviator's 1.50x!
        engine.stop("switch game")
        platform.phase = GamePhase.BETTING_OPEN
        platform.lastCrashMultiplier = null
        platform.ribbonMultipliers = listOf(3.40, 2.10, 5.00)
        startAndSync(syncTimestampMs = 4000L)
        assertEquals("JetX", engine.state.value.gameName)
        assertTrue("New JetX session must start with empty live crash history", engine.state.value.recordedMultipliers.isEmpty())

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(4500L))
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.60
        platform.ribbonMultipliers = listOf(1.60, 3.40, 2.10)
        engine.handleScreenEvent(platform.buildMap(5000L))
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(5500L))
        assertEquals(listOf(1.60), engine.state.value.recordedMultipliers)
        assertEquals("Aviator's prior low must not combine with JetX's single low crash", 0, platform.betClickedCount)
    }

    @Test
    fun postCashOutFlightRoundLockPreventsNewBetDuringFlight() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        startAndSync()

        // Round 1: BETTING_OPEN -> bet placed.
        platform.phase = GamePhase.BETTING_OPEN
        platform.currentFieldText = "20.00"
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickedCount)

        // Round 1 enters IN_FLIGHT and bet cashes out successfully (balance increase or cashout marker).
        platform.phase = GamePhase.IN_FLIGHT
        platform.betAcceptedByGame = true
        platform.balance = 1040.0 // win payout
        engine.handleScreenEvent(platform.buildMap(2000L))

        // Multiplier continues increasing in flight (still IN_FLIGHT), but bet already cashed out.
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2500L))
        assertEquals("No new bet allowed while plane remains in flight after cashout", 1, platform.betClickedCount)

        // Round genuinely crashes and new BETTING_OPEN window opens -> new valid bet allowed.
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 2.50
        platform.ribbonMultipliers = listOf(2.50, 2.10, 3.40)
        engine.handleScreenEvent(platform.buildMap(3000L))

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(3500L))
        assertEquals("New round opening after crash allows next bet", 2, platform.betClickedCount)
    }

    @Test
    fun proactiveInFlightAcoSwitchesAutoTabTogglesOnEdits2AndAllowsBet() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00,
                timedAutoCashOutEnabled = false
            )
        )
        platform.exposeAutoControls = true
        platform.activeTab = com.example.service.ActiveTabState.BET
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.10
        platform.currentFieldText = "20.00"
        startAndSync()

        // Flight starts (e.g. 11.19x) with Bet tab visible and no active bet -> proactive ACO must run during IN_FLIGHT.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))

        val deadline = System.currentTimeMillis() + 5000L
        while (System.currentTimeMillis() < deadline &&
            engine.state.value.gameAutoCashOutStatus != com.example.data.engine.AutoCashOutConfigStatus.READY
        ) {
            kotlinx.coroutines.delay(50L)
        }
        assertEquals(
            "Proactive ACO should reach READY during IN_FLIGHT without timed cashout or cashout hand",
            com.example.data.engine.AutoCashOutConfigStatus.READY,
            engine.state.value.gameAutoCashOutStatus
        )
        assertEquals(com.example.service.ActiveTabState.AUTO, platform.activeTab)
        assertEquals(SwitchState.ON, platform.autoCashOutState)
        assertEquals(2.00, platform.autoCashOutTarget ?: 0.0, 0.001)
        assertEquals("Must not bet during IN_FLIGHT", 0, platform.betClickedCount)

        // Next round opens -> bet executes immediately without being blocked.
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals("Verified ACO must allow subsequent bet cleanly", 1, platform.betClickedCount)
    }
}
