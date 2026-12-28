package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.StakeCalculator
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PreparedStakeFastPathAndTimingTest {

    private class TimingFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "5.00"
        @Volatile var phase: GamePhase = GamePhase.IN_FLIGHT
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var acceptBetOnClick: Boolean = true
        @Volatile var imeWindowOpen: Boolean = false
        @Volatile var gameWindowVisible: Boolean = true
        @Volatile var packageName: String = "com.android.chrome"
        @Volatile var gameName: String = "Aviator"
        @Volatile var detectedGameId: String? = "aviator"
        @Volatile var siteUrl: String = "BetPawa"
        @Volatile var fullUrl: String? = "https://www.betpawa.co.tz/aviator"
        @Volatile var platformHost: String? = "betpawa.co.tz"
        @Volatile var platformScreenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.50, 1.80, 2.30)
        @Volatile var lastCrashMultiplier: Double? = null
        @Volatile var autoCashOutState: SwitchState = SwitchState.OFF
        @Volatile var autoCashOutTarget: Double? = 1.50
        @Volatile var scanCostMs: Long = 8L

        val scanCount = AtomicInteger(0)
        val setTextCount = AtomicInteger(0)
        val focusCount = AtomicInteger(0)
        val betClickCount = AtomicInteger(0)
        val autoCashOutClickCount = AtomicInteger(0)
        val recordedOps = mutableListOf<String>()

        var onAfterSetText: ((String) -> Unit)? = null
        var onScanInvocation: ((Int) -> Unit)? = null

        private val stakeBounds = RectBounds(100, 100, 300, 150)
        private val betBounds = RectBounds(100, 160, 300, 220)
        private val autoSwitchBounds = RectBounds(320, 100, 420, 150)
        private val autoTargetBounds = RectBounds(430, 100, 560, 150)

        fun buildMap(timestampMs: Long = System.currentTimeMillis()): ScreenMap {
            if (!gameWindowVisible) {
                return ScreenMap(
                    timestampMs = timestampMs,
                    packageName = packageName,
                    gameName = gameName,
                    detectedGameId = null,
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
                viewId = "stake_input",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true
            )
            val betBtn = if (!betAcceptedByGame) {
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
            val cancelBtn = if (betAcceptedByGame) {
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
                liveMultiplier = if (phase == GamePhase.IN_FLIGHT) 1.45 else null,
                lastCrashMultiplier = lastCrashMultiplier,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                autoCashOutSwitchTarget = UiTarget(
                    nodeId = "auto_switch_1",
                    viewId = "auto_cashout_switch",
                    bounds = autoSwitchBounds,
                    text = autoCashOutState.name,
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                autoCashOutTargetField = UiTarget(
                    nodeId = "auto_target_1",
                    viewId = "auto_cashout_target",
                    bounds = autoTargetBounds,
                    text = autoCashOutTarget?.toString().orEmpty(),
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                autoCashOutState = autoCashOutState,
                autoCashOutTarget = autoCashOutTarget,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)

        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap {
            val idx = scanCount.incrementAndGet()
            onScanInvocation?.invoke(idx)
            if (scanCostMs > 0L) Thread.sleep(scanCostMs)
            return buildMap()
        }

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null

        override fun findFocusedInput(): UiTarget? {
            if (!gameWindowVisible) return null
            return UiTarget(
                nodeId = "stake_field_1",
                viewId = "stake_input",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true,
                isFocused = true
            )
        }

        override fun hasImeWindow(): Boolean = imeWindowOpen

        override fun performFocus(nodeId: String): Boolean {
            focusCount.incrementAndGet()
            recordedOps.add("FOCUS:$nodeId")
            return true
        }

        override fun performNodeClick(nodeId: String): Boolean {
            when (nodeId) {
                "bet_button_1" -> {
                    betClickCount.incrementAndGet()
                    recordedOps.add("CLICK_BET:$currentFieldText")
                    if (acceptBetOnClick) {
                        betAcceptedByGame = true
                        val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                        balance = balance?.let { it - staked }
                    }
                }
                "auto_switch_1" -> {
                    autoCashOutClickCount.incrementAndGet()
                    recordedOps.add("CLICK_AUTO_SWITCH")
                    autoCashOutState = SwitchState.ON
                }
                "auto_target_1" -> {
                    autoCashOutClickCount.incrementAndGet()
                    recordedOps.add("CLICK_AUTO_TARGET")
                }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            setTextCount.incrementAndGet()
            recordedOps.add("SET_TEXT:$nodeId:$text")
            if (nodeId == "stake_field_1") {
                currentFieldText = text
                onAfterSetText?.invoke(text)
            } else if (nodeId == "auto_target_1") {
                autoCashOutTarget = text.toDoubleOrNull()
            }
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true

        override fun performGlobalBack(): Boolean {
            imeWindowOpen = false
            return true
        }

        override fun currentTimeMs(): Long = System.nanoTime() / 1_000_000L
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: TimingFakePlatform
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
        platform = TimingFakePlatform()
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
        rules: List<StrategyRule> = emptyList()
    ) {
        repository.saveConfig(config)
        database.betManagerDao().getRules().forEach { database.betManagerDao().deleteRule(it) }
        rules.forEach { repository.insertRule(it) }
        platform.phase = GamePhase.UNKNOWN
        platform.currentFieldText = StakeCalculator.formatStake(
            repository.getAuthoritativeProgression(config.baseStake).currentStake
        )
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(500L))
        scheduler.stopHeartbeat()
    }

    private suspend fun awaitPreEditVerified(expectedStake: Double, timeoutMs: Long = 2000L) {
        val deadline = System.nanoTime() / 1_000_000L + timeoutMs
        while (System.nanoTime() / 1_000_000L < deadline) {
            val snap = driver.lastVerifiedStake
            if (snap != null && snap.verified && kotlin.math.abs(snap.value - expectedStake) <= 0.05) {
                delay(15L)
                return
            }
            delay(5L)
        }
        error("Timed out waiting for verified pre-edit of $expectedStake; lastVerifiedStake=${driver.lastVerifiedStake}")
    }

    // Scenario 1 & 3a: Stake is pre-edited and verified, then a valid signal arrives -> fast-path reuse, 0 extra edits, milestone timings recorded.
    @Test
    fun measurePreEditedSignalToBetLatency_autoCashOutOff() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE,
                gameAutoCashOutEnabled = false
            )
        )
        platform.currentFieldText = "5.00"
        val preEditDone = CountDownLatch(1)
        platform.onAfterSetText = { if (it == "20.00") preEditDone.countDown() }
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditDone.await(2, TimeUnit.SECONDS))
        awaitPreEditVerified(20.0)

        platform.scanCount.set(0)
        platform.setTextCount.set(0)
        platform.focusCount.set(0)
        platform.autoCashOutClickCount.set(0)
        platform.recordedOps.clear()

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))

        val t = engine.lastBetExecutionTimings
        assertNotNull(t)
        t!!
        println(
            "BASELINE_METRICS_OFF: fastPath=${t.usedPreparedStakeFastPath}, total=${t.signalToTapTotalMs}ms, qualToTap=${t.qualificationToTapTotalMs}ms, lockWait=${t.ownershipWaitMs}ms, " +
                "sync=${t.stakeSyncDurationMs}ms, verify=${t.stakeVerifyDurationMs}ms, tap=${t.tapDispatchDelayMs}ms, " +
                "scans=${platform.scanCount.get()}, setTexts=${platform.setTextCount.get()}, " +
                "autoClicks=${platform.autoCashOutClickCount.get()}, ops=${platform.recordedOps}"
        )
        assertTrue(t.usedPreparedStakeFastPath)
        assertEquals(0, platform.setTextCount.get())
        assertEquals(0, platform.focusCount.get())
        assertEquals(1, platform.betClickCount.get())
        assertEquals(listOf("CLICK_BET:20.00"), platform.recordedOps)
        assertTrue(t.signalDetectedAtMs > 0L)
        assertTrue(t.signalQualifiedAtMs >= t.signalDetectedAtMs)
        assertTrue(t.executionRequestedAtMs >= t.signalQualifiedAtMs)
        assertTrue(t.ownershipRequestedAtMs >= t.executionRequestedAtMs)
        assertTrue(t.ownershipAcquiredAtMs >= t.ownershipRequestedAtMs)
        assertTrue(t.freshScreenScanCompletedAtMs >= t.ownershipAcquiredAtMs)
        assertTrue(t.betButtonValidatedAtMs >= t.freshScreenScanCompletedAtMs)
        assertTrue(t.preparedStakeValidatedAtMs >= t.betButtonValidatedAtMs)
        assertTrue(t.stakeVerifiedAtMs >= t.preparedStakeValidatedAtMs)
        assertTrue(t.betTapDispatchedAtMs >= t.stakeVerifiedAtMs)
        assertTrue(t.betAcceptanceConfirmedAtMs >= t.betTapDispatchedAtMs)
        assertTrue(t.qualificationToTapTotalMs >= 0L)
    }

    // Scenario 3b: Auto Cashout ON relies on Cash Out hand preparation — zero Auto Cashout clicks/edits inside BET window.
    @Test
    fun measurePreEditedSignalToBetLatency_autoCashOutOn() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.0
            )
        )
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        platform.currentFieldText = "5.00"
        val preEditDone = CountDownLatch(1)
        platform.onAfterSetText = { if (it == "20.00") preEditDone.countDown() }
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditDone.await(2, TimeUnit.SECONDS))
        awaitPreEditVerified(20.0)

        platform.scanCount.set(0)
        platform.setTextCount.set(0)
        platform.focusCount.set(0)
        platform.autoCashOutClickCount.set(0)
        platform.recordedOps.clear()

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))

        val t = engine.lastBetExecutionTimings!!
        println(
            "BASELINE_METRICS_AUTO_ON: fastPath=${t.usedPreparedStakeFastPath}, total=${t.signalToTapTotalMs}ms, qualToTap=${t.qualificationToTapTotalMs}ms, lockWait=${t.ownershipWaitMs}ms, " +
                "sync=${t.stakeSyncDurationMs}ms, verify=${t.stakeVerifyDurationMs}ms, tap=${t.tapDispatchDelayMs}ms, " +
                "scans=${platform.scanCount.get()}, setTexts=${platform.setTextCount.get()}, " +
                "autoClicks=${platform.autoCashOutClickCount.get()}, ops=${platform.recordedOps}"
        )
        assertTrue(t.usedPreparedStakeFastPath)
        assertEquals(0, platform.setTextCount.get())
        assertEquals(0, platform.focusCount.get())
        assertEquals(0, platform.autoCashOutClickCount.get())
        assertEquals(1, platform.betClickCount.get())
        assertEquals(listOf("CLICK_BET:20.00"), platform.recordedOps)
    }

    // Scenario 2: Stake is pre-edited, several nonqualifying multipliers pass, then a valid signal arrives -> zero re-preparation.
    @Test
    fun scenario2_nonQualifyingMultipliersPass_thenValidSignalExecutesWithoutRePreparation() = runBlocking {
        val rule = StrategyRule(
            name = "Low < 1.30",
            description = "Low multipliers under 1.30",
            type = StrategyRuleType.MULTIPLIER_THRESHOLD,
            thresholdMultiplier = 1.30,
            consecutiveCount = 1,
            enabled = true
        )
        startClean(
            config = StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                afterLoss = AfterLossMode.DOUBLE
            ),
            rules = listOf(rule)
        )

        platform.currentFieldText = "5.00"
        platform.ribbonMultipliers = listOf(2.10, 1.80, 3.00)
        val preEditDone = CountDownLatch(1)
        platform.onAfterSetText = { if (it == "20.00") preEditDone.countDown() }
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditDone.await(2, TimeUnit.SECONDS))
        awaitPreEditVerified(20.0)

        val initialPrepGen = driver.lastVerifiedStake!!.preparationGeneration
        platform.scanCount.set(0)
        platform.setTextCount.set(0)
        platform.focusCount.set(0)
        platform.recordedOps.clear()

        // Multiple nonqualifying rounds pass (2.10, 3.40, 2.75 > 1.30).
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2500L))
        platform.ribbonMultipliers = listOf(3.40, 2.10, 1.80)
        platform.lastCrashMultiplier = 3.40
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(3000L))
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(3500L))
        platform.ribbonMultipliers = listOf(2.75, 3.40, 2.10)
        platform.lastCrashMultiplier = 2.75
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(4000L))

        assertEquals(0, platform.betClickCount.get())
        assertEquals(0, platform.setTextCount.get())
        assertEquals(initialPrepGen, driver.lastVerifiedStake!!.preparationGeneration)

        // Qualifying crash 1.15 <= 1.30 arrives -> BETTING_OPEN immediately bets without re-editing stake.
        platform.ribbonMultipliers = listOf(1.15, 2.75, 3.40)
        platform.lastCrashMultiplier = 1.15
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(4500L))

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(5000L))

        val t = engine.lastBetExecutionTimings!!
        assertTrue("Expected fast-path reuse after nonqualifying rounds", t.usedPreparedStakeFastPath)
        assertEquals(1, platform.betClickCount.get())
        assertEquals(0, platform.setTextCount.get())
        assertEquals(0, platform.focusCount.get())
        assertEquals(listOf("CLICK_BET:20.00"), platform.recordedOps)
    }

    // Scenario 4: Stake progression changes before signal -> old preparation invalidated and new 40.00 stake synced.
    @Test
    fun scenario4_stakeProgressionChangesBeforeSignal_invalidatesAndSyncsNewStake() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "5.00"
        val preEditDone = CountDownLatch(1)
        platform.onAfterSetText = { if (it == "20.00") preEditDone.countDown() }
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditDone.await(2, TimeUnit.SECONDS))
        awaitPreEditVerified(20.0)

        // Progression advances to 40.00 (version incremented) before the valid signal arrives.
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        platform.setTextCount.set(0)
        platform.recordedOps.clear()

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))

        val t = engine.lastBetExecutionTimings!!
        assertFalse("Old 20.00 preparation must not be reused after progression change", t.usedPreparedStakeFastPath)
        assertEquals(1, platform.betClickCount.get())
        assertEquals("40.00", platform.currentFieldText)
        assertTrue("Expected SET_TEXT for new 40.00 stake, ops=${platform.recordedOps}", platform.recordedOps.contains("SET_TEXT:stake_field_1:40.00"))
        assertTrue("Expected CLICK_BET:40.00, ops=${platform.recordedOps}", platform.recordedOps.contains("CLICK_BET:40.00"))
    }

    // Scenario 5: Game accidentally exited and reopened -> invalidates old preparation, rejects stale reconnect frame, executes on fresh valid signal.
    @Test
    fun scenario5_gameExitedAndReopened_rejectsStaleAndUsesFreshValidSignal() = runBlocking {
        val rule = StrategyRule(
            name = "Low < 1.30",
            description = "Low multipliers under 1.30",
            type = StrategyRuleType.MULTIPLIER_THRESHOLD,
            thresholdMultiplier = 1.30,
            consecutiveCount = 1,
            enabled = true
        )
        startClean(
            config = StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                afterLoss = AfterLossMode.DOUBLE
            ),
            rules = listOf(rule)
        )
        platform.ribbonMultipliers = listOf(2.50, 3.10)
        platform.currentFieldText = "5.00"
        val preEditDone = CountDownLatch(1)
        platform.onAfterSetText = { if (it == "20.00") preEditDone.countDown() }
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditDone.await(2, TimeUnit.SECONDS))
        awaitPreEditVerified(20.0)

        // Accidental exit to launcher -> session enters GAME_MISSING and prepared cache is invalidated.
        platform.gameWindowVisible = false
        platform.packageName = "com.android.launcher3"
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        platform.fullUrl = null
        engine.handleScreenEvent(platform.buildMap(2000L))
        engine.handleScreenEvent(platform.buildMap(3200L))

        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)
        assertNull("Prepared stake cache must be cleared on game exit/recovery", driver.lastVerifiedStake)
        assertEquals(0, platform.betClickCount.get())

        // Reopen game: first restored frame (even with BETTING_OPEN + low ribbon) must NOT bet on stale pre-exit transition.
        platform.gameWindowVisible = true
        platform.packageName = "com.android.chrome"
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        platform.fullUrl = "https://www.betpawa.co.tz/aviator"
        platform.ribbonMultipliers = listOf(1.12, 2.50)
        platform.lastCrashMultiplier = null
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(4000L))

        assertEquals("First restored frame must not fire a stale bet immediately upon reopen", 0, platform.betClickCount.get())

        // Fresh crash + open betting round qualifies cleanly and executes 1 bet.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(4600L))
        platform.ribbonMultipliers = listOf(1.18, 1.12, 2.50)
        platform.lastCrashMultiplier = 1.18
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(5200L))

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(5800L))

        assertEquals("Fresh signal after reopen should execute exactly 1 bet", 1, platform.betClickCount.get())
        assertTrue(platform.recordedOps.contains("CLICK_BET:20.00"))
    }

    // Scenario 6: Previous round has an unresolved pending settlement -> blocks new bets until resolved, then allows fast-path bet.
    @Test
    fun scenario6_previousRoundPendingSettlement_blocksNewBetUntilSettled() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        // Round 1 places bet.
        platform.currentFieldText = "20.00"
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertEquals(1, platform.betClickCount.get())

        // Round 1 enters IN_FLIGHT then transitions to Round 2 BETTING_OPEN without a crash number / balance delta
        // so Round 1 remains unresolved in pendingSettlementBets.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1500L))

        platform.betAcceptedByGame = false
        platform.balance = 1000.0
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(4000L))
        assertEquals(
            "Unresolved pending settlement from Round 1 must not block placing a bet in Round 2",
            2,
            platform.betClickCount.get()
        )
        assertTrue(engine.pendingSettlementCount() >= 1)

        // Round 2 settles on CRASHED (win), while Round 1 remains pending in pendingSettlementBets.
        // Neither pre-edit nor Round 3's fast-path bet may be blocked by the older unresolved Round 1 record.
        platform.balance = 1040.0
        platform.ribbonMultipliers = listOf(2.15, 1.80, 2.30)
        platform.lastCrashMultiplier = 2.15
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(4500L))
        assertEquals(1, engine.pendingSettlementCount())

        platform.betAcceptedByGame = false
        platform.phase = GamePhase.IN_FLIGHT
        platform.currentFieldText = "5.00"
        val round3PreEditDone = CountDownLatch(1)
        platform.onAfterSetText = { if (it == "20.00") round3PreEditDone.countDown() }
        engine.handleScreenEvent(platform.buildMap(5000L))
        assertTrue("Pre-edit should proceed once prior bet is settled", round3PreEditDone.await(2, TimeUnit.SECONDS))
        awaitPreEditVerified(20.0)

        val clicksBeforeRound3 = platform.betClickCount.get()
        platform.setTextCount.set(0)
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(6000L))

        assertEquals(
            "New valid signal must execute once prior pending settlement is resolved",
            clicksBeforeRound3 + 1,
            platform.betClickCount.get()
        )
        assertTrue(engine.lastBetExecutionTimings!!.usedPreparedStakeFastPath)
        assertEquals(0, platform.setTextCount.get())
    }

    // Scenario 7: Betting window closes before execution -> reject late bet with precise diagnostic reason.
    @Test
    fun scenario7_bettingWindowClosesBeforeExecution_rejectsLateBetWithDiagnostic() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "5.00"
        val preEditDone = CountDownLatch(1)
        platform.onAfterSetText = { if (it == "20.00") preEditDone.countDown() }
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditDone.await(2, TimeUnit.SECONDS))
        awaitPreEditVerified(20.0)

        platform.scanCount.set(0)
        platform.setTextCount.set(0)
        platform.recordedOps.clear()

        // Signal qualifies while BETTING_OPEN, then window closes to IN_FLIGHT by the time PRE_BET_S2 scan runs.
        platform.phase = GamePhase.BETTING_OPEN
        platform.onScanInvocation = { _ -> platform.phase = GamePhase.IN_FLIGHT }
        engine.handleScreenEvent(platform.buildMap(2000L))

        val t = engine.lastBetExecutionTimings!!
        assertEquals("Closed betting window must never dispatch a BET click", 0, platform.betClickCount.get())
        assertEquals(0, platform.setTextCount.get())
        assertEquals(0L, t.betTapDispatchedAtMs)
        val logs = database.betManagerDao().observeLogs().first()
        assertTrue(
            "Expected precise window-closed diagnostic log; logs=${logs.take(5).map { it.message }}",
            logs.any { it.message.contains("Betting window closed before execution (IN_FLIGHT)") }
        )
    }

    // Scenario 8: Bet tap is dispatched but not accepted -> preserve stage-out confirmation and recovery safeguards (no duplicate tap, no loss increment).
    @Test
    fun scenario8_tapDispatchedButNotAccepted_preservesConfirmationAndRecoverySafeguards() = runBlocking {
        startClean(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "5.00"
        val preEditDone = CountDownLatch(1)
        platform.onAfterSetText = { if (it == "20.00") preEditDone.countDown() }
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditDone.await(2, TimeUnit.SECONDS))
        awaitPreEditVerified(20.0)

        platform.scanCount.set(0)
        platform.setTextCount.set(0)
        platform.recordedOps.clear()
        platform.acceptBetOnClick = false

        // Scan 1 (PRE_BET_S2) sees BETTING_OPEN -> BET tap dispatches -> Scan 3+ (poll >= 2 of CONFIRM_S3) transitions IN_FLIGHT with NO Cancel/CashOut/deduction.
        platform.onScanInvocation = { callIdx ->
            if (callIdx >= 3) {
                platform.phase = GamePhase.IN_FLIGHT
            }
        }
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))

        val t = engine.lastBetExecutionTimings!!
        assertTrue(t.usedPreparedStakeFastPath)
        assertEquals(0, platform.setTextCount.get())
        assertEquals("Unaccepted tap must NEVER retry/duplicate the BET tap", 1, platform.betClickCount.get())
        assertTrue(t.betTapDispatchedAtMs > 0L)
        assertEquals(0L, t.betAcceptanceConfirmedAtMs)

        // Recovery progression must remain untouched (0 losses, 20.0 stake).
        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals(0, auth.consecutiveLosses)
        assertEquals(20.0, auth.currentStake, 0.01)
        assertEquals(0.0, auth.recoveryDeficit, 0.01)

        val logs = database.betManagerDao().observeLogs().first()
        assertTrue(
            "Expected stage-out diagnostic log; logs=${logs.take(6).map { it.message }}",
            logs.any { it.message.contains("Bet timed out (stage out before acceptance)") }
        )
    }
}
