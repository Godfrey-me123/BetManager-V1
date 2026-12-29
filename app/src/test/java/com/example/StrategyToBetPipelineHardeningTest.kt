package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.ActiveBetRecord
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetSequence
import com.example.data.engine.StrategyDecision
import com.example.data.local.AuthoritativeProgression
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.LogCategory
import com.example.data.model.StrategyConfig
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StrategyToBetPipelineHardeningTest {

    private class PipelineFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "20.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var betButtonClickedCount: Int = 0
        @Volatile var imeWindowOpen: Boolean = false
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.50, 1.80, 2.30)
        @Volatile var exposeStakeField: Boolean = true
        @Volatile var exposeBetButton: Boolean = true
        @Volatile var confirmOnClick: Boolean = true

        val setTextCount = AtomicInteger(0)
        var onBeforeSetText: ((String) -> Unit)? = null

        private val stakeBounds = RectBounds(100, 100, 300, 150)
        private val betBounds = RectBounds(100, 160, 300, 220)

        fun buildMap(timestampMs: Long = System.currentTimeMillis()): ScreenMap {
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
            val betBtn = if (!betAcceptedByGame && exposeBetButton) {
                UiTarget(
                    nodeId = "bet_button_1",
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
                    bounds = betBounds,
                    text = "CANCEL",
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
                balance = balance,
                phase = phase,
                liveMultiplier = if (phase == GamePhase.IN_FLIGHT) 1.40 else null,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)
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
        override fun hasImeWindow(): Boolean = imeWindowOpen

        override fun performNodeClick(nodeId: String): Boolean {
            if (nodeId == "bet_button_1") {
                betButtonClickedCount++
                if (confirmOnClick) {
                    betAcceptedByGame = true
                    val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                    balance = balance?.let { it - staked }
                }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            setTextCount.incrementAndGet()
            onBeforeSetText?.invoke(text)
            currentFieldText = text
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            betButtonClickedCount++
            if (confirmOnClick) {
                betAcceptedByGame = true
            }
            return true
        }

        override fun performGlobalBack(): Boolean {
            imeWindowOpen = false
            return true
        }
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: PipelineFakePlatform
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
        platform = PipelineFakePlatform()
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

    @Test
    fun fallbackStakeSync_reusesAlreadyMatchingLiveField_withoutExtraWrite() = runBlocking {
        driver.invalidateVerifiedStakeCache()
        platform.currentFieldText = "20.00"
        platform.phase = GamePhase.BETTING_OPEN

        val seq = BetSequence(
            driver = driver,
            scheduler = scheduler,
            authoritativeProgressionProvider = {
                AuthoritativeProgression(currentStake = 20.0, consecutiveLosses = 0, recoveryDeficit = 0.0, version = 1L)
            }
        )
        val result = seq.execute(
            config = StrategyConfig(baseStake = 20.0),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "ReuseTest", "Matched")
        )
        assertTrue("Bet should succeed using already-matching live field", result.placed)
        assertEquals("Fallback attempt 1 must not rewrite an already-matching live field", 0, platform.setTextCount.get())
        assertEquals(1, platform.betButtonClickedCount)
    }

    @Test
    fun synchronizeStakeField_skipsWriteWhenMatching_andWritesWhenDifferent() = runBlocking {
        platform.currentFieldText = "20.00"
        val matchingField = platform.buildMap().stakeField!!

        val reused = driver.synchronizeStakeField(
            sourceFunction = "test.reuseMatching",
            fieldTarget = matchingField,
            expectedValue = 20.0,
            formattedStake = "20.00",
            forceWriteAndVerify = false
        )
        assertTrue(reused.success)
        assertTrue("Matching live field must be reused without rewriting", reused.alreadySynced)
        assertEquals(0, platform.setTextCount.get())

        platform.currentFieldText = "5.00"
        val staleField = platform.buildMap().stakeField!!
        val written = driver.synchronizeStakeField(
            sourceFunction = "test.writeDifferent",
            fieldTarget = staleField,
            expectedValue = 20.0,
            formattedStake = "20.00",
            forceWriteAndVerify = true
        )
        assertTrue(written.success)
        assertFalse(written.alreadySynced)
        assertEquals(1, platform.setTextCount.get())
    }

    @Test
    fun betSequence_logsTargetExceededWarningWhenOver4Seconds() = runBlocking {
        assertEquals(4_000L, BetSequence.TARGET_SIGNAL_TO_TAP_MS)
        var clockMs = 1_000L
        val logs = CopyOnWriteArrayList<Pair<String, String>>()
        val seq = BetSequence(
            driver = driver,
            scheduler = scheduler,
            timeProvider = { clockMs },
            onLog = { _, title, details -> logs.add(title to details) },
            authoritativeProgressionProvider = {
                AuthoritativeProgression(currentStake = 20.0, consecutiveLosses = 0, recoveryDeficit = 0.0, version = 1L)
            }
        )
        platform.currentFieldText = "20.00"
        platform.phase = GamePhase.BETTING_OPEN
        val signalAt = clockMs
        clockMs += 4_500L

        val result = seq.execute(
            config = StrategyConfig(baseStake = 20.0),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "TelemetryTest", "Matched"),
            signalDetectedAtMs = signalAt,
            ownershipAcquiredAtMs = clockMs
        )
        assertTrue(result.placed)
        assertTrue(
            "Should log warning noting signalToTap exceeded 4000ms target",
            logs.any { (title, details) ->
                title.contains("OVER 4000ms target") && details.contains("target<=4000ms")
            }
        )
    }

    @Test
    fun activePreEdit_withSameCoreKey_isNotCancelledWhenPhaseShifts() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 40.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false
            )
        )
        platform.currentFieldText = "5.00"
        platform.phase = GamePhase.UNKNOWN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(500L))
        scheduler.stopHeartbeat()

        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        platform.onBeforeSetText = { written ->
            if (written == "40.00") {
                started.countDown()
                release.await(1500, TimeUnit.MILLISECONDS)
            }
        }

        // Start pre-edit during CRASHED phase.
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue("Pre-edit should start for 40.00", started.await(2, TimeUnit.SECONDS))

        // Phase shifts to IN_FLIGHT with same game/stake/version -> must keep active job instead of restarting.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1100L))
        delay(80L)
        release.countDown()
        delay(200L)

        assertEquals("Matching coreKey pre-edit must not be cancelled and restarted", 1, platform.setTextCount.get())
    }

    @Test
    fun staleSettledPendingRecord_isPrunedAndDoesNotBlockNextEligibleRound() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false
            )
        )
        platform.currentFieldText = "20.00"
        platform.phase = GamePhase.UNKNOWN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(500L))
        scheduler.stopHeartbeat()

        // Inject a lingering record in pendingSettlementBets whose signature is already in settledBetSignatures.
        val pendingField = AutomationEngine::class.java.getDeclaredField("pendingSettlementBets").apply { isAccessible = true }
        val settledField = AutomationEngine::class.java.getDeclaredField("settledBetSignatures").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val pendingList = pendingField.get(engine) as java.util.concurrent.CopyOnWriteArrayList<ActiveBetRecord>
        @Suppress("UNCHECKED_CAST")
        val settledSet = settledField.get(engine) as MutableSet<String>

        val oldSig = "old_round_already_settled"
        settledSet.add(oldSig)
        pendingList.add(
            ActiveBetRecord(
                roundSignature = oldSig,
                stake = 20.0,
                targetMultiplier = 2.0,
                strategyName = "OldBet",
                placedAtMs = 100L,
                gameId = "aviator",
                isTapUncertain = false,
                roundEpochId = 0L
            )
        )

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))

        assertEquals("Already-settled record must be pruned", 0, pendingList.size)
        assertEquals("New eligible round must not be blocked by stale settled record", 1, platform.betButtonClickedCount)
    }

    @Test
    fun blockedQualifiedSignal_logsDiagnosticRejectionReasons() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false
            )
        )
        platform.currentFieldText = "20.00"
        platform.phase = GamePhase.UNKNOWN
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(500L))
        scheduler.stopHeartbeat()

        // An unresolved bet from a previous round must NOT block betting in the new round.
        val pendingField = AutomationEngine::class.java.getDeclaredField("pendingSettlementBets").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val pendingList = pendingField.get(engine) as java.util.concurrent.CopyOnWriteArrayList<ActiveBetRecord>
        pendingList.add(
            ActiveBetRecord(
                roundSignature = "prior_unresolved_round",
                stake = 20.0,
                targetMultiplier = 2.0,
                strategyName = "OldBet",
                placedAtMs = 600L,
                gameId = "aviator",
                isTapUncertain = false,
                roundEpochId = 0L
            )
        )

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals("Unresolved prior-round bet must never block betting", 1, platform.betButtonClickedCount)

        // A second scan in the same open round with an active bet logs the diagnostic gate reason.
        platform.betAcceptedByGame = false
        engine.handleScreenEvent(platform.buildMap(2100L))
        val logs = database.betManagerDao().observeLogs().first()
        assertTrue(
            "Should log diagnostic gate rejection reason when same round is blocked",
            logs.any { log ->
                log.category == LogCategory.DETECTION &&
                    log.message.contains("Qualified signal blocked by gate(s)")
            }
        )
    }

    @Test
    fun calibratedBetHand_withoutStakeField_clicksBetOnDetectedPattern() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                lowThreshold = 2.0,
                bigThreshold = 10.0,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false
            )
        )
        repository.saveCustomStrategy(
            com.example.data.model.CustomPatternStrategy(
                name = "One Blue Triggers",
                isEnabled = true,
                targetGameId = "ALL",
                strategyMode = com.example.data.model.StrategyMode.CUSTOM_CONDITION
            ).withConditions(
                listOf(
                    com.example.data.model.PatternCondition(
                        comparator = com.example.data.model.PatternComparator.LESS_THAN,
                        threshold = 2.0,
                        consecutiveRounds = 1
                    )
                )
            )
        )
        // Calibrate BET hand bounds on a Canvas/WebView game that exposes neither stakeField nor betButton nodes.
        repository.saveCalibratedBetBounds(100, 160, 300, 220)
        repository.saveCalibratedHandBounds(100, 160, 300, 220)
        val calEngine = AutomationEngine(repository, scope = engineScope)
        calEngine.attachAccessibility(driver, scheduler)

        platform.exposeStakeField = false
        platform.exposeBetButton = false
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.BETTING_OPEN
        platform.ribbonMultipliers = listOf(2.50, 3.10, 4.00)

        calEngine.start()
        calEngine.handleScreenEvent(platform.buildMap(1_000L))
        scheduler.stopHeartbeat()

        // New low crash (< 2.0x) matches "One Blue Triggers" and must click the calibrated BET hand target.
        platform.ribbonMultipliers = listOf(1.25, 2.50, 3.10)
        calEngine.handleScreenEvent(platform.buildMap(2_000L))

        assertEquals(
            "Calibrated BET hand must click the Bet button on detected pattern even without stakeField",
            1,
            platform.betButtonClickedCount
        )
        assertTrue(
            "Calibrated bet should be confirmed once game shows Cancel button",
            calEngine.state.value.statusLine.contains("Bet placed", ignoreCase = true)
        )
        calEngine.stop("test done")
    }

    @Test
    fun handAutoBetEnabled_onAccessibilityAttach_armsMonitoringAndBetsOnPattern() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false
            )
        )
        repository.setHandAutoBetEnabled(true)
        platform.currentFieldText = "20.00"
        platform.exposeStakeField = true
        platform.exposeBetButton = true
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.BETTING_OPEN

        val autoEngine = AutomationEngine(repository, scope = engineScope)
        autoEngine.attachAccessibility(driver, scheduler)

        val deadlineMs = System.currentTimeMillis() + 2_000L
        while (!autoEngine.state.value.isRunning && System.currentTimeMillis() < deadlineMs) {
            delay(25)
        }
        assertTrue(
            "Connecting accessibility while handAutoBetEnabled=true must arm live monitoring",
            autoEngine.state.value.isRunning
        )
        scheduler.stopHeartbeat()

        autoEngine.handleScreenEvent(platform.buildMap(2_000L))
        assertEquals(
            "Armed Auto Bet engine must click Bet button on live open round",
            1,
            platform.betButtonClickedCount
        )
        autoEngine.stop("test done")
    }

    @Test
    fun calibratedBetHand_withoutStakeField_andUnconfirmedTap_remainsPendingNotConfirmed() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false
            )
        )
        repository.saveCalibratedBetBounds(100, 160, 300, 220)
        repository.saveCalibratedHandBounds(100, 160, 300, 220)

        val seq = BetSequence(
            driver = driver,
            scheduler = scheduler,
            onLog = { _, _, _ -> }
        )
        platform.exposeStakeField = false
        platform.exposeBetButton = false
        platform.confirmOnClick = false
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.BETTING_OPEN

        val result = seq.execute(
            config = repository.getConfig(),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "Canvas Pattern", "Matched"),
            preferredBetBounds = RectBounds(100, 160, 300, 220)
        )

        assertEquals(1, platform.betButtonClickedCount)
        assertTrue("Tap dispatch must be recorded", result.tapDispatched)
        assertFalse("Unverified calibrated tap without Cancel/CashOut/balance deduction must NOT confirm", result.confirmed)
    }
}
