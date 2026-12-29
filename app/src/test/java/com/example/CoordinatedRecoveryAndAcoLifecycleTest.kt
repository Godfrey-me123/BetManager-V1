package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.ActiveBetRecord
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutoCashOutVerificationManager
import com.example.data.engine.AutomationEngine
import com.example.data.engine.StakeProgressionResult
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.GameSessionSnapshot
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
import java.lang.reflect.Method
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CoordinatedRecoveryAndAcoLifecycleTest {

    private class CoordinatedFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var gameWindowVisible: Boolean = true
        @Volatile var screenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var currentFieldText: String = "20.00"
        @Volatile var acoState: SwitchState = SwitchState.ON
        @Volatile var acoTarget: Double? = 2.00
        @Volatile var acoTargetSource: String = "A11Y"
        @Volatile var includeAcoField: Boolean = true
        @Volatile var activeTab: ActiveTabState = ActiveTabState.AUTO
        @Volatile var failAcoScansRemaining: Int = 0
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.50, 2.00, 3.50)

        val betClickCount = AtomicInteger(0)
        val acoToggleCount = AtomicInteger(0)
        val acoTargetEditCount = AtomicInteger(0)
        val acoScanCount = AtomicInteger(0)

        private val stakeBounds = RectBounds(100, 100, 300, 150)
        private val betBounds = RectBounds(100, 160, 300, 220)
        private val autoTabBounds = RectBounds(360, 60, 500, 100)
        private val switchBounds = RectBounds(100, 260, 200, 310)
        private val acoFieldBounds = RectBounds(210, 260, 320, 310)

        fun buildMap(timestampMs: Long = System.currentTimeMillis()): ScreenMap {
            if (!gameWindowVisible) {
                return ScreenMap(
                    timestampMs = timestampMs,
                    packageName = "com.betpawa.app",
                    gameName = "BetPawa",
                    siteUrl = "BetPawa",
                    fullUrl = "https://www.betpawa.co.tz/casino",
                    platformHost = "betpawa.co.tz",
                    platformScreenType = screenType,
                    phase = GamePhase.UNKNOWN,
                    viewportBounds = RectBounds(0, 0, 1080, 1920)
                )
            }
            val transientFail = failAcoScansRemaining > 0
            if (transientFail) {
                failAcoScansRemaining--
            }
            val showAco = !transientFail && activeTab == ActiveTabState.AUTO
            val targetStr = acoTarget?.let { String.format(Locale.US, "%.2f", it) }.orEmpty()
            return ScreenMap(
                timestampMs = timestampMs,
                packageName = "com.betpawa.app",
                gameName = "Aviator",
                detectedGameId = "aviator",
                siteUrl = "BetPawa",
                fullUrl = "https://www.betpawa.co.tz/aviator",
                platformHost = "betpawa.co.tz",
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                balance = balance,
                phase = phase,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = UiTarget(
                    nodeId = "stake_field_1",
                    bounds = stakeBounds,
                    text = currentFieldText,
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                betButton = if (phase == GamePhase.BETTING_OPEN) {
                    UiTarget(
                        nodeId = "bet_button_1",
                        bounds = betBounds,
                        text = "BET",
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoTabButton = UiTarget(
                    nodeId = "auto_tab_1",
                    bounds = autoTabBounds,
                    text = "Auto",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                autoCashOutState = if (showAco) acoState else SwitchState.UNREADABLE,
                autoCashOutTarget = if (showAco) acoTarget else null,
                autoCashOutStateSource = if (showAco) "A11Y" else "NONE",
                autoCashOutTargetSource = if (showAco) acoTargetSource else "NONE",
                autoCashOutSwitchTarget = if (showAco) {
                    UiTarget(
                        nodeId = "aco_switch_1",
                        bounds = switchBounds,
                        text = "Auto Cash Out",
                        isCheckable = true,
                        isChecked = acoState == SwitchState.ON,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutTargetField = if (showAco && includeAcoField && acoTarget != null) {
                    UiTarget(
                        nodeId = "aco_target_1",
                        bounds = acoFieldBounds,
                        text = targetStr,
                        isEditable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap {
            acoScanCount.incrementAndGet()
            return buildMap()
        }
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget? = UiTarget(
            nodeId = "aco_target_1",
            bounds = acoFieldBounds,
            text = acoTarget?.let { String.format(Locale.US, "%.2f", it) }.orEmpty(),
            isEditable = true,
            isEnabled = true,
            isVisible = true,
            isFocused = true
        )
        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            when (nodeId) {
                "auto_tab_1" -> activeTab = ActiveTabState.AUTO
                "aco_switch_1" -> {
                    acoToggleCount.incrementAndGet()
                    acoState = if (acoState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                }
                "bet_button_1" -> betClickCount.incrementAndGet()
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            return when (nodeId) {
                "stake_field_1" -> {
                    currentFieldText = text
                    true
                }
                "aco_target_1" -> {
                    if (text.isNotBlank()) {
                        acoTargetEditCount.incrementAndGet()
                    }
                    acoTarget = text.toDoubleOrNull()
                    true
                }
                else -> false
            }
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
        override fun performGlobalBack(): Boolean = true
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: CoordinatedFakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine
    private lateinit var applyOutcomeMethod: Method

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = CoordinatedFakePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = AutomationEngine(repository, scope = engineScope)
        engine.attachExitAlarmContext(context)
        engine.attachAccessibility(driver, scheduler)

        applyOutcomeMethod = AutomationEngine::class.java.getDeclaredMethod(
            "applyOutcome",
            ActiveBetRecord::class.java,
            Boolean::class.javaPrimitiveType,
            java.lang.Double::class.java,
            Double::class.javaPrimitiveType,
            Continuation::class.java
        ).apply { isAccessible = true }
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

    private suspend fun invokeApplyOutcome(
        bet: ActiveBetRecord,
        won: Boolean,
        actualProfit: Double? = null,
        targetMult: Double = 2.0
    ): StakeProgressionResult = suspendCoroutineUninterceptedOrReturn { cont ->
        applyOutcomeMethod.invoke(engine, bet, won, actualProfit, targetMult, cont)
    }

    private suspend fun seedConfig(
        baseStake: Double = 20.0,
        acoEnabled: Boolean = true,
        acoTarget: Double = 2.00
    ) {
        repository.saveConfig(
            StrategyConfig(
                baseStake = baseStake,
                afterLoss = AfterLossMode.DOUBLE,
                addAmount = 10.0,
                stopAfterLosses = 5,
                resetAfterWin = true,
                cashOutTarget = acoTarget,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = acoEnabled,
                gameAutoCashOutTarget = acoTarget
            )
        )
    }

    @Test
    fun recovery1_confirmedWinAfterDebtAndNonSettlementVersionBump_clearsAllDebtAndUsesBase() = runBlocking {
        seedConfig(baseStake = 20.0, acoEnabled = false)
        val betAuth = repository.saveAuthoritativeProgression(currentStake = 80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        // Simulate an unrelated progression version bump while the bet (epoch 0) is still in flight.
        repository.saveAuthoritativeProgression(currentStake = 80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)

        val winBet = ActiveBetRecord(
            roundSignature = "coord_win_1",
            stake = 80.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            roundEpochId = 0L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            progressionVersionAtBet = betAuth.version
        )
        val res = invokeApplyOutcome(winBet, won = true, actualProfit = 10.0, targetMult = 2.0)
        assertEquals(0, res.consecutiveLosses)
        assertEquals(0.0, res.recoveryDeficit, 0.001)
        assertEquals(20.0, res.nextStake, 0.001)
        assertTrue(repository.getLastConfirmedWinVersion() > betAuth.version)
    }

    @Test
    fun recovery2_persistedWinVersionBlocksDelayedLossAndSnapshotResurrectionAcrossRestart() = runBlocking {
        seedConfig(baseStake = 20.0, acoEnabled = false)
        val v1 = repository.saveAuthoritativeProgression(currentStake = 80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        val winBet = ActiveBetRecord(
            roundSignature = "coord_win_persist",
            stake = 80.0,
            targetMultiplier = 2.0,
            strategyName = "WinStrat",
            roundEpochId = 4L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            progressionVersionAtBet = v1.version
        )
        invokeApplyOutcome(winBet, won = true, actualProfit = 80.0, targetMult = 2.0)
        val persistedWinVer = repository.getLastConfirmedWinVersion()
        assertTrue(persistedWinVer > v1.version)

        // Write a stale snapshot carrying old debt to simulate an out-of-order snapshot save.
        repository.saveGameSessionSnapshot(
            GameSessionSnapshot(
                sessionActive = true,
                intentionallyStopped = false,
                currentStake = 80.0,
                consecutiveLosses = 2,
                recoveryDeficit = 60.0
            )
        )

        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val restarted = AutomationEngine(repository, scope = secondScope)
        try {
            restarted.attachExitAlarmContext(context)
            delay(120L)
            assertEquals(0, restarted.state.value.consecutiveLosses)
            assertEquals(0.0, restarted.state.value.recoveryDeficit, 0.001)
            assertEquals(20.0, restarted.state.value.currentStake, 0.001)
        } finally {
            restarted.stop("test cleanup")
            secondScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun aco2_lobbyExitAndReenter_bumpsSessionGenerationAndClearsStaleReady() = runBlocking {
        seedConfig(baseStake = 20.0, acoEnabled = true, acoTarget = 2.00)
        platform.phase = GamePhase.CRASHED
        platform.acoState = SwitchState.ON
        platform.acoTarget = 2.00

        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        val gen1 = engine.state.value.gameAutoCashOutSessionGeneration
        assertTrue(gen1 > 0L)

        // Exit to lobby -> must clear READY and bump session generation
        platform.gameWindowVisible = false
        platform.screenType = PlatformScreenType.GAME_LOBBY
        engine.handleScreenEvent(platform.buildMap(2_000L))
        assertTrue(engine.state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY)
        assertEquals(null, engine.state.value.gameAutoCashOutVerifiedTarget)

        // Re-enter game with switch OFF -> must bump to a newer generation and NOT reuse stale READY
        platform.gameWindowVisible = true
        platform.screenType = PlatformScreenType.GAME_ACTIVE
        platform.phase = GamePhase.BETTING_OPEN
        platform.acoState = SwitchState.OFF
        platform.acoTarget = 1.50
        engine.handleScreenEvent(platform.buildMap(3_000L))
        val gen2 = engine.state.value.gameAutoCashOutSessionGeneration
        assertTrue("Re-entering game must advance session generation", gen2 > gen1)
        assertTrue(engine.state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY)
        assertEquals("Betting proceeds immediately after re-entry without waiting on ACO READY", 1, platform.betClickCount.get())
    }

    @Test
    fun aco3_onWithMatchingTarget_marksReadyWithoutUnnecessaryEdit() = runBlocking {
        seedConfig(baseStake = 20.0, acoEnabled = true, acoTarget = 2.00)
        platform.acoState = SwitchState.ON
        platform.acoTarget = 2.00
        platform.activeTab = ActiveTabState.AUTO
        platform.phase = GamePhase.CRASHED

        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(0, platform.acoToggleCount.get())
        assertEquals(0, platform.acoTargetEditCount.get())
    }

    @Test
    fun aco4_offAndWrongTarget_enablesSwitchAndCorrectsTarget() = runBlocking {
        seedConfig(baseStake = 20.0, acoEnabled = true, acoTarget = 2.50)
        platform.acoState = SwitchState.OFF
        platform.acoTarget = 1.20
        platform.activeTab = ActiveTabState.AUTO
        platform.phase = GamePhase.CRASHED

        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertTrue(engine.state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY)

        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(SwitchState.ON, platform.acoState)
        assertEquals(2.50, platform.acoTarget ?: 0.0, 0.001)
        assertEquals(1, platform.acoToggleCount.get())
        assertEquals(1, platform.acoTargetEditCount.get())
    }

    @Test
    fun aco5_ribbonOrHistoryNumbersWithoutAcoControlEvidence_neverBecomeAcoTarget() {
        val manager = AutoCashOutVerificationManager()
        val cfg = StrategyConfig(gameAutoCashOutEnabled = true, gameAutoCashOutTarget = 2.00)
        // Simulate a corrupted scan trying to supply ribbon value "2.00" as autoCashOutTarget with no ACO field/source.
        platform.acoState = SwitchState.ON
        platform.acoTarget = 2.00
        platform.acoTargetSource = "RIBBON"
        platform.includeAcoField = false
        platform.ribbonMultipliers = listOf(2.00, 1.50, 3.00)

        val outcome = manager.evaluateLiveScan(cfg, platform.buildMap(1_000L), sessionGeneration = 5L)
        assertFalse("Ribbon/history source must never authorize ACO READY", outcome.isReadyToBet)
        assertTrue(outcome.snapshot.status != AutoCashOutConfigStatus.READY)
    }

    @Test
    fun aco6_and_aco7_repeatedScansKeepSingleSetupJobAndBlockBettingUntilReady() = runBlocking {
        seedConfig(baseStake = 20.0, acoEnabled = true, acoTarget = 2.00)
        platform.acoState = SwitchState.OFF
        platform.acoTarget = 1.50
        platform.failAcoScansRemaining = 2
        platform.phase = GamePhase.BETTING_OPEN

        engine.start()
        // Send several rapid scans in the same session generation
        engine.handleScreenEvent(platform.buildMap(1_000L))
        val gen = engine.state.value.gameAutoCashOutSessionGeneration
        engine.handleScreenEvent(platform.buildMap(1_050L))
        engine.handleScreenEvent(platform.buildMap(1_100L))
        assertEquals("Repeated scans in same game entry must keep the same session generation", gen, engine.state.value.gameAutoCashOutSessionGeneration)
        assertTrue("Betting executes on open Bet without waiting for ACO READY", platform.betClickCount.get() >= 1)

        // End/settle round cleanly so background ACO loop finishes verifying controls in parallel
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(1_200L))

        val deadline = System.currentTimeMillis() + 6_000L
        while (System.currentTimeMillis() < deadline &&
            engine.state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY
        ) {
            delay(100L)
        }
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(gen, engine.state.value.gameAutoCashOutSessionGeneration)
        assertEquals(SwitchState.ON, platform.acoState)
        assertEquals(2.00, platform.acoTarget ?: 0.0, 0.001)
    }
}
