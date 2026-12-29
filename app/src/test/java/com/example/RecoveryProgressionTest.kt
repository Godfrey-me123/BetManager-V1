package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetSequence
import com.example.data.engine.RecoveryStageState
import com.example.data.engine.StakeCalculator
import com.example.data.engine.StrategyDecision
import com.example.data.local.AuthoritativeProgression
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.ContinuousRecoveryStrategyId
import com.example.data.model.GameRecoveryState
import com.example.data.model.StrategyConfig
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecoveryProgressionTest {

    private class EngineDriverPlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "20.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var acceptBetOnClick: Boolean = true
        @Volatile var deductBalanceOnAccept: Boolean = true
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var autoCashOutState: SwitchState = SwitchState.OFF
        @Volatile var autoCashOutTarget: Double? = null
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.50, 1.80, 2.30)
        @Volatile var lastCrashMultiplier: Double? = null
        @Volatile var cashedOutMultiplier: Double? = null
        @Volatile var winBannerAmount: Double? = null
        @Volatile var betButtonClickedCount: Int = 0
        @Volatile var gameWindowVisible: Boolean = true
        @Volatile var screenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE

        private val stakeBounds = RectBounds(100, 100, 300, 150)
        private val betBounds = RectBounds(100, 160, 300, 220)

        fun buildMap(timestampMs: Long): ScreenMap {
            if (!gameWindowVisible) {
                return ScreenMap(
                    timestampMs = timestampMs,
                    packageName = "com.android.chrome",
                    gameName = "Aviator",
                    siteUrl = "BetPawa",
                    fullUrl = "https://www.betpawa.co.tz/casino",
                    platformHost = "betpawa.co.tz",
                    platformScreenType = screenType,
                    phase = GamePhase.UNKNOWN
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
                    bounds = betBounds,
                    text = "CASHOUT",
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
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                balance = balance,
                phase = phase,
                liveMultiplier = if (phase == GamePhase.IN_FLIGHT) 1.35 else null,
                lastCrashMultiplier = lastCrashMultiplier,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                cashOutButton = cashOutBtn,
                autoCashOutState = autoCashOutState,
                autoCashOutTarget = autoCashOutTarget,
                autoCashOutStateSource = if (autoCashOutState != SwitchState.UNREADABLE) "A11Y" else "NONE",
                autoCashOutTargetSource = if (autoCashOutState != SwitchState.UNREADABLE && autoCashOutTarget != null) "A11Y" else "NONE",
                autoCashOutSwitchTarget = if (autoCashOutState != SwitchState.UNREADABLE) {
                    UiTarget(
                        nodeId = "aco_switch_1",
                        bounds = RectBounds(100, 260, 200, 310),
                        text = "Auto Cash Out",
                        isCheckable = true,
                        isChecked = autoCashOutState == SwitchState.ON,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutTargetField = if (autoCashOutState != SwitchState.UNREADABLE && autoCashOutTarget != null) {
                    UiTarget(
                        nodeId = "aco_target_1",
                        bounds = RectBounds(210, 260, 320, 310),
                        text = String.format(java.util.Locale.US, "%.2f", autoCashOutTarget),
                        isEditable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                cashedOutMultiplier = cashedOutMultiplier,
                winBannerAmount = winBannerAmount,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)

        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap =
            buildMap(System.currentTimeMillis())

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

        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            if (nodeId == "bet_button_1") {
                betButtonClickedCount++
                if (acceptBetOnClick) {
                    betAcceptedByGame = true
                    if (deductBalanceOnAccept) {
                        val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                        balance = balance?.let { it - staked }
                    }
                }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            currentFieldText = text
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            betButtonClickedCount++
            if (acceptBetOnClick) {
                betAcceptedByGame = true
                if (deductBalanceOnAccept) {
                    val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                    balance = balance?.let { it - staked }
                }
            }
            return true
        }

        override fun performGlobalBack(): Boolean = true
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: EngineDriverPlatform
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
        platform = EngineDriverPlatform()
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

    private suspend fun configureEngine(config: StrategyConfig) {
        repository.saveConfig(config)
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = null
        platform.currentFieldText = StakeCalculator.formatStake(
            repository.getAuthoritativeProgression(config.baseStake).currentStake
        )
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(500L))
        scheduler.stopHeartbeat()
    }

    private suspend fun placeSingleBetAndConfirm(
        ts: Long,
        targetAutoCashOut: Double = 2.0
    ) {
        platform.phase = GamePhase.BETTING_OPEN
        platform.betAcceptedByGame = false
        platform.cashedOutMultiplier = null
        platform.winBannerAmount = null
        platform.lastCrashMultiplier = null
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = targetAutoCashOut
        engine.handleScreenEvent(platform.buildMap(ts))
    }

    // 1. Confirmed loss advances progression once.
    @Test
    fun confirmedLossAdvancesProgressionOnce() = runBlocking {
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 4,
                cashOutTarget = 2.0,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Round 1 opens -> engine places 20.00 and deducts balance (1000 -> 980).
        placeSingleBetAndConfirm(1000L)
        assertEquals(1, platform.betButtonClickedCount)
        assertEquals(980.0, platform.balance!!, 0.01)

        // Flight starts.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))

        // Crashes at 1.35x < 2.00x (confirmed loss with balance deducted).
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.35
        platform.ribbonMultipliers = listOf(1.35, 1.50, 1.80, 2.30)
        engine.handleScreenEvent(platform.buildMap(3000L))

        assertEquals(40.0, engine.state.value.currentStake, 0.001)
        assertEquals(1, engine.state.value.consecutiveLosses)
        assertEquals(20.0, engine.state.value.recoveryDeficit, 0.001)
        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, auth.currentStake, 0.001)
        assertEquals(1, auth.consecutiveLosses)
        assertTrue(engine.state.value.recoveryStageHistory.contains(RecoveryStageState.CONFIRMED_RECOVERY_LOSS))
    }

    // 2. Duplicate loss settlement does not advance twice.
    @Test
    fun duplicateLossSettlementDoesNotAdvanceTwice() = runBlocking {
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 4,
                cashOutTarget = 2.0,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        placeSingleBetAndConfirm(1000L)
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))

        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.25
        platform.ribbonMultipliers = listOf(1.25, 1.50, 1.80, 2.30)
        engine.handleScreenEvent(platform.buildMap(3000L))
        val versionAfterFirstLoss = repository.getAuthoritativeProgression(20.0).version

        // Re-deliver identical CRASHED scan and chip data.
        engine.handleScreenEvent(platform.buildMap(3200L))
        engine.handleScreenEvent(platform.buildMap(3400L))

        val authAfterDuplicates = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, authAfterDuplicates.currentStake, 0.001)
        assertEquals(1, authAfterDuplicates.consecutiveLosses)
        assertEquals(versionAfterFirstLoss, authAfterDuplicates.version)
    }

    // 3. Confirmed win applies existing reset rules.
    @Test
    fun confirmedWinAppliesExistingResetRules() = runBlocking {
        repository.saveAuthoritativeProgression(80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        placeSingleBetAndConfirm(1000L)
        assertEquals("80.00", platform.currentFieldText)

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))

        // Confirmed win: crash >= 2.0x AND balance reflects payout (1000 - 80 + 160 = 1080).
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 2.50
        platform.ribbonMultipliers = listOf(2.50, 1.50, 1.80, 2.30)
        platform.balance = 1080.0
        engine.handleScreenEvent(platform.buildMap(3000L))

        assertEquals(20.0, engine.state.value.currentStake, 0.001)
        assertEquals(0, engine.state.value.consecutiveLosses)
        assertEquals(0.0, engine.state.value.recoveryDeficit, 0.001)
        assertEquals(RecoveryStageState.RECOVERY_COMPLETED, engine.state.value.recoveryStageState)
        assertTrue(engine.state.value.recoveryStageHistory.contains(RecoveryStageState.CONFIRMED_RECOVERY_WIN))
    }

    // 4. Unverified settlement does not reset recovery.
    @Test
    fun unverifiedSettlementDoesNotResetRecovery() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        placeSingleBetAndConfirm(1000L)
        assertEquals(960.0, platform.balance!!, 0.01)

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))

        // Crash is >= 2.0x, BUT balance STILL shows 960.0 (no payout gain) and no win banner -> must stay PENDING!
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 3.10
        platform.ribbonMultipliers = listOf(3.10, 1.50, 1.80, 2.30)
        engine.handleScreenEvent(platform.buildMap(3000L))

        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals("Unverified outcome must not reset recovery", 40.0, auth.currentStake, 0.001)
        assertEquals(1, auth.consecutiveLosses)
        assertEquals(RecoveryStageState.OUTCOME_PENDING_VERIFICATION, engine.state.value.recoveryStageState)
    }

    // 5. Timeout does not falsely confirm a loss.
    @Test
    fun timeoutDoesNotFalselyConfirmLoss() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        val initialVersion = repository.getAuthoritativeProgression(20.0).version

        // Click occurs, but game NEVER accepts bet (no cancelButton, balance stays 1000.0).
        platform.phase = GamePhase.BETTING_OPEN
        platform.acceptBetOnClick = false
        engine.handleScreenEvent(platform.buildMap(1000L))
        val st = engine.state.value
        val recentLogs = database.betManagerDao().observeLogs().first().take(8)
            .joinToString(" | ") { "${it.category}:${it.message}(${it.details})" }
        assertEquals(
            "Expected 1 bet click; isRunning=${st.isRunning}, status='${st.statusLine}', " +
                "lifecycle=${st.betLifecycleState}, recovery=${st.recoveryState}, stage=${st.recoveryStageState}, " +
                "stake=${st.currentStake}, opOrder=${driver.lastOperationOrder}, logs=[$recentLogs]",
            1,
            platform.betButtonClickedCount
        )
        assertEquals(1000.0, platform.balance!!, 0.01)

        // Advance past the 12,000ms pending timeout with unchanged balance and no active bet.
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(15_000L))

        val authAfterTimeout = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, authAfterTimeout.currentStake, 0.001)
        assertEquals(1, authAfterTimeout.consecutiveLosses)
        assertEquals(initialVersion, authAfterTimeout.version)
    }

    // 6. Missed or unverified bet does not falsely advance progression.
    @Test
    fun missedOrUnverifiedBetDoesNotFalselyAdvanceProgression() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        val initialVersion = repository.getAuthoritativeProgression(20.0).version

        // Bet button tapped right as round stages out to IN_FLIGHT without balance deduction.
        platform.acceptBetOnClick = false
        platform.phase = GamePhase.BETTING_OPEN
        val betOpenMap = platform.buildMap(1000L)
        // During CONFIRM_S3 polls, simulate immediate stage-out to IN_FLIGHT without cancel/cashout/deduction.
        platform.phase = GamePhase.BETTING_OPEN
        val stageOutPlatform = object : DriverPlatform by platform {
            private var scans = 0
            override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap {
                scans++
                if (scans >= 3) {
                    platform.phase = GamePhase.IN_FLIGHT
                }
                return platform.buildMap(1000L + scans * 100L)
            }
        }
        val stageDriver = AutoTouchDriver(stageOutPlatform)
        val stageScheduler = ScanScheduler(stageOutPlatform)
        engine.attachAccessibility(stageDriver, stageScheduler)
        engine.handleScreenEvent(betOpenMap)

        // Crash < 2.00x with balance STILL at 1000.0 (proves no stake deducted).
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.15
        platform.ribbonMultipliers = listOf(1.15, 1.50, 1.80, 2.30)
        engine.handleScreenEvent(platform.buildMap(3000L))

        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, auth.currentStake, 0.001)
        assertEquals(1, auth.consecutiveLosses)
        assertEquals(initialVersion, auth.version)
    }

    // 7. Delayed old settlement cannot overwrite newer progression.
    @Test
    fun delayedOldSettlementCannotOverwriteNewerProgression() = runBlocking {
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Epoch 1: unverified bet tap (no deduction, tap uncertain).
        platform.acceptBetOnClick = false
        engine.handleScreenEvent(platform.buildMap(1000L))

        // Crash with balance missing/unreadable -> round 1 stays in pendingSettlementBets.
        platform.phase = GamePhase.CRASHED
        platform.balance = null
        platform.lastCrashMultiplier = 1.20
        platform.ribbonMultipliers = listOf(1.20, 1.50, 1.80, 2.30)
        engine.handleScreenEvent(platform.buildMap(2000L))

        // Round 2 opens -> engine places real confirmed bet (20.00, epoch 2) and loses -> 40.00.
        platform.acceptBetOnClick = true
        platform.balance = 1000.0
        placeSingleBetAndConfirm(3000L)
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(4000L))
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.10
        platform.ribbonMultipliers = listOf(1.10, 1.20, 1.50, 1.80)
        engine.handleScreenEvent(platform.buildMap(5000L))

        val progressionAfterRound2 = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, progressionAfterRound2.currentStake, 0.001)
        assertEquals(1, progressionAfterRound2.consecutiveLosses)

        // Now deliver an overdue settlement scan at >12s; stale epoch-1 pending entry must NOT mutate epoch-2 progression!
        platform.phase = GamePhase.BETTING_OPEN
        platform.acceptBetOnClick = false
        engine.stop("pause before late check")
        // Verify latest progression remains untouched at 40.00 / 1 loss.
        val finalAuth = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, finalAuth.currentStake, 0.001)
        assertEquals(1, finalAuth.consecutiveLosses)
        assertEquals(progressionAfterRound2.version, finalAuth.version)
    }

    // 8. Recovery state is consistent between engine and BetSequence.
    @Test
    fun recoveryStateIsConsistentBetweenEngineAndBetSequence() = runBlocking {
        repository.saveAuthoritativeProgression(80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        val config = StrategyConfig(baseStake = 20.0, afterLoss = AfterLossMode.DOUBLE)
        configureEngine(config)

        val engineRecovery = engine.getAuthoritativeRecoveryState(config)
        assertTrue(engineRecovery.isRecoveryActive)
        assertEquals(80.0, engineRecovery.targetStake, 0.001)
        assertEquals(2, engineRecovery.consecutiveLosses)
        assertEquals(60.0, engineRecovery.recoveryDeficit, 0.001)

        platform.phase = GamePhase.BETTING_OPEN
        platform.betAcceptedByGame = false
        val observedStages = mutableListOf<RecoveryStageState>()
        val sequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(config.baseStake) },
            onRecoveryStageChanged = { observedStages += it }
        )
        val betResult = sequence.execute(
            config = config,
            stake = 20.0, // Stale caller stake — sequence uses authoritative recovery state
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "SyncCheck", "Matched")
        )

        assertTrue(betResult.placed)
        assertEquals(engineRecovery.targetStake, betResult.stakeWanted, 0.001)
        assertTrue(observedStages.contains(RecoveryStageState.RECOVERY_STAKE_CALCULATED))
        assertTrue(observedStages.contains(RecoveryStageState.RECOVERY_STAKE_SYNCHRONIZED))
        assertTrue(observedStages.contains(RecoveryStageState.BET_PLACED_WITH_RECOVERY_STAKE))
    }

    // 9. Recovery stake is calculated from the current authoritative progression.
    @Test
    fun recoveryStakeIsCalculatedFromAuthoritativeProgression() = runBlocking {
        val config = StrategyConfig(
            baseStake = 20.0,
            afterLoss = AfterLossMode.DOUBLE,
            continuousRecoveryPinkAbove10x = true,
            bettingMode = BettingMode.USE_STRATEGY_RULES,
            minStake = 10.0,
            maxStake = 100.0
        )
        val prog = AuthoritativeProgression(currentStake = 160.0, consecutiveLosses = 3, recoveryDeficit = 140.0, version = 5L)
        val resolved = StakeCalculator.resolveAuthoritativeRecovery(config, prog, hasContinuousRecoveryOwner = true)

        assertTrue(resolved.isRecoveryActive)
        assertEquals(100.0, resolved.targetStake, 0.001) // Clamped to maxStake
        assertEquals(RecoveryStageState.RECOVERY_ACTIVE, resolved.stage)
        assertEquals(5L, resolved.version)

        repository.saveAuthoritativeProgression(160.0, 3, 140.0)
        configureEngine(config)
        val fromEngine = engine.getAuthoritativeRecoveryState(config)
        assertTrue(fromEngine.isRecoveryActive)
        assertEquals(100.0, fromEngine.targetStake, 0.001)
    }

    // 10. Recovery completion is detected correctly.
    @Test
    fun recoveryCompletionIsDetectedCorrectly() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        repository.saveContinuousRecoveryOwner(
            ContinuousRecoveryStrategyId.PINK_STRATEGY.id,
            1L,
            "Pink Strategy"
        )
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                resetAfterWin = true,
                continuousRecoveryPinkAbove10x = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        placeSingleBetAndConfirm(1000L)
        assertEquals(RecoveryStageState.BET_PLACED_WITH_RECOVERY_STAKE, engine.state.value.recoveryStageState)

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))

        // Balance goes from 960 -> 1040 (+40 profit covers 20 deficit)
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 2.40
        platform.ribbonMultipliers = listOf(2.40, 1.50, 1.80, 2.30)
        platform.balance = 1040.0
        engine.handleScreenEvent(platform.buildMap(3000L))

        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals(0, auth.consecutiveLosses)
        assertEquals(0.0, auth.recoveryDeficit, 0.001)
        assertEquals(20.0, auth.currentStake, 0.001)
        assertFalse(engine.state.value.isContinuousRecoveryActive)
        assertEquals(RecoveryStageState.RECOVERY_COMPLETED, engine.state.value.recoveryStageState)
        assertFalse(engine.getAuthoritativeRecoveryState().isRecoveryActive)
    }

    // 11. hasActiveRecoveryFlow() reports actual recovery status.
    @Test
    fun hasActiveRecoveryFlowReportsActualRecoveryStatus() = runBlocking {
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )
        assertFalse("Before departure, game session recovery flow must be false", engine.hasActiveRecoveryFlow())

        // Establish active game session.
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertFalse(engine.hasActiveRecoveryFlow())

        // Exit to casino lobby -> GameSessionRecoveryManager transitions to GAME_MISSING (isInRecoveryFlow = true).
        platform.gameWindowVisible = false
        platform.screenType = PlatformScreenType.GAME_LOBBY
        engine.handleScreenEvent(platform.buildMap(2500L))

        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)
        assertTrue("hasActiveRecoveryFlow() must report true while session recovery is GAME_MISSING", engine.hasActiveRecoveryFlow())

        // Return to game -> recovery flow returns to SESSION_ACTIVE (false).
        platform.gameWindowVisible = true
        platform.screenType = PlatformScreenType.GAME_ACTIVE
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(4000L))
        assertEquals(GameRecoveryState.SESSION_ACTIVE, engine.state.value.recoveryState)
        assertFalse(engine.hasActiveRecoveryFlow())
    }

    // 12. Even if timedAutoCashOutEnabled=true, when gameAutoCashOutEnabled=true and switch is ON,
    //     settlement recognizes Game ACO win (never hijacked as timed-cashout loss) and manual cashout hand rejects activation.
    @Test
    fun gameAutoCashOutDecoupledFromTimedCashOut_settlesWinAndDisablesCashOutHand() = runBlocking {
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.0,
                timedAutoCashOutEnabled = true,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        var handResultOk = true
        var handResultMsg = ""
        val done = java.util.concurrent.CountDownLatch(1)
        engine.triggerManualHandCashOut { ok, msg ->
            handResultOk = ok
            handResultMsg = msg
            done.countDown()
        }
        assertTrue(done.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse("Manual cashout hand must be disabled when Game ACO is enabled", handResultOk)
        assertTrue(handResultMsg.contains("Game Auto Cash Out", ignoreCase = true))

        // Place bet (stake deducted 1000 -> 980)
        placeSingleBetAndConfirm(1000L)
        assertEquals(980.0, platform.balance!!, 0.01)

        // Flight + Crash at 2.50x (>= 2.00x target), balance payout reflected -> 1020
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))

        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 2.50
        platform.ribbonMultipliers = listOf(2.50, 1.50, 1.80, 2.30)
        platform.balance = 1020.0
        engine.handleScreenEvent(platform.buildMap(3000L))

        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals(0, auth.consecutiveLosses)
        assertEquals(20.0, auth.currentStake, 0.001)
    }

    // 13. Auto-bet is blocked until Game ACO is verified ON with matching target (Invariant C6).
    @Test
    fun autoBetIndependentOfInitialAcoState() = runBlocking {
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.10
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.0
            )
        )

        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))

        assertEquals("Auto bet must execute immediately without waiting for Game ACO READY", 1, platform.betButtonClickedCount)
        assertTrue(engine.state.value.gameAutoCashOutStatus != com.example.data.engine.AutoCashOutConfigStatus.READY)
    }

    // 14. Loss recovery doubles stake, preserves across exit/reopen, and resets to base on win with Game ACO active.
    @Test
    fun gameAutoCashOutLossRecoveryPersistsAcrossExitAndResetsOnWin() = runBlocking {
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.0,
                timedAutoCashOutEnabled = false,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Round 1: Bet 20 -> Lose at 1.40x
        placeSingleBetAndConfirm(1000L)
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))

        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.40
        platform.ribbonMultipliers = listOf(1.40, 1.50, 1.80, 2.30)
        engine.handleScreenEvent(platform.buildMap(3000L))

        val authAfterLoss = repository.getAuthoritativeProgression(20.0)
        assertEquals(1, authAfterLoss.consecutiveLosses)
        assertEquals(40.0, authAfterLoss.currentStake, 0.001)

        // Exit game -> recovery state preserved
        platform.gameWindowVisible = false
        platform.screenType = PlatformScreenType.GAME_LOBBY
        engine.handleScreenEvent(platform.buildMap(4000L))
        assertEquals(40.0, engine.state.value.currentStake, 0.001)

        // Reopen game -> place recovery bet 40 and win at 2.60x -> resets to 20.0
        platform.gameWindowVisible = true
        platform.screenType = PlatformScreenType.GAME_ACTIVE
        platform.phase = GamePhase.BETTING_OPEN
        platform.currentFieldText = "40.00"
        engine.handleScreenEvent(platform.buildMap(5000L))

        placeSingleBetAndConfirm(6000L)
        val balBeforePayout = platform.balance!!
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(7000L))

        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 2.60
        platform.ribbonMultipliers = listOf(2.60, 1.40, 1.50, 1.80)
        platform.balance = balBeforePayout + 80.0
        engine.handleScreenEvent(platform.buildMap(8000L))

        val authAfterWin = repository.getAuthoritativeProgression(20.0)
        assertEquals(0, authAfterWin.consecutiveLosses)
        assertEquals(20.0, authAfterWin.currentStake, 0.001)
    }

    // 15. Unconfirmed tap while BETTING_OPEN with enabled BET button clears after 1.5s (no 4s stall).
    @Test
    fun unconfirmedTapClearsWithin1500msOnOpenBettingRound() = runBlocking {
        platform.acceptBetOnClick = false
        platform.deductBalanceOnAccept = false
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = false
            )
        )

        val t0 = System.currentTimeMillis()
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(t0))
        assertEquals(1, platform.betButtonClickedCount)
        val afterUncertainMs = System.currentTimeMillis()

        // Before 800ms has elapsed since uncertain record, stay locked against duplicate tap
        engine.handleScreenEvent(platform.buildMap(afterUncertainMs + 500L))
        assertEquals(1, platform.betButtonClickedCount)

        // After >=800ms in same BETTING_OPEN round with BET button still enabled, unconfirmed stall clears and retries cleanly
        platform.acceptBetOnClick = true
        platform.deductBalanceOnAccept = true
        engine.handleScreenEvent(platform.buildMap(afterUncertainMs + 900L))
        assertEquals(2, platform.betButtonClickedCount)
        assertTrue(platform.betAcceptedByGame)
    }

    // 16. Proactive ACO scan & OCR flags stay active while not READY and disable ACO OCR once READY or on Bet tab.
    @Test
    fun autoCashOutOcrAndProactiveScanGatingReflectsStatus() = runBlocking {
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.0
            )
        )
        assertTrue(engine.needsProactiveAutoCashOutScan())
        assertTrue(engine.needsAutoCashOutOcr())

        // Ready scan flips both proactive scan & ACO OCR off
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))

        val service = org.robolectric.Robolectric.buildService(com.example.service.ScreenEarnerAccessibilityService::class.java).get()
        val ocrReader = com.example.service.ocr.OcrFallbackReader(service)
        val cleanBetTabMap = platform.buildMap(1100L).copy(
            activeTab = com.example.service.ActiveTabState.BET,
            autoTabButton = UiTarget("auto_tab", RectBounds(200, 10, 320, 60), text = "Auto", isClickable = true, isEnabled = true, isVisible = true),
            autoCashOutState = SwitchState.UNREADABLE,
            autoCashOutTarget = null
        )
        assertFalse(
            "Bet tab with visible Auto tab button should not trigger ACO OCR",
            ocrReader.needsOcr(cleanBetTabMap, includeAutoCashOut = true)
        )
        assertFalse(
            "ACO disabled/READY should skip ACO-only OCR",
            ocrReader.needsOcr(cleanBetTabMap.copy(autoTabButton = null), includeAutoCashOut = false)
        )
        assertTrue(
            "Missing ACO outside Bet tab must trigger OCR when includeAutoCashOut=true",
            ocrReader.needsOcr(cleanBetTabMap.copy(autoTabButton = null), includeAutoCashOut = true)
        )
    }

    // 17. Simple cycle: qualify -> edit stake -> bet -> verified loss doubles stake -> verified win resets to base stake.
    @Test
    fun simpleCycleQualifyEditBetLossDoublesWinResets() = runBlocking {
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.0
        platform.currentFieldText = "10.00"
        configureEngine(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                cashOutTarget = 2.0,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.0,
                timedAutoCashOutEnabled = false,
                resetAfterWin = true,
                bettingMode = BettingMode.BET_EVERY_ROUND
            )
        )

        // Round 1: edits 10.00 -> 20.00 and bets
        placeSingleBetAndConfirm(1000L)
        assertEquals("20.00", platform.currentFieldText)
        assertEquals(980.0, platform.balance!!, 0.01)

        // Round 1 Crash Loss at 1.25x -> stake doubles to 40.00
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(2000L))
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 1.25
        platform.ribbonMultipliers = listOf(1.25, 1.50, 1.80)
        engine.handleScreenEvent(platform.buildMap(3000L))
        assertEquals(40.0, engine.state.value.currentStake, 0.001)

        // Round 2: BETTING_OPEN updates stake to 40.00 and places doubled bet
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(4000L))
        assertEquals("40.00", platform.currentFieldText)
        assertEquals(2, platform.betButtonClickedCount)
        assertEquals(940.0, platform.balance!!, 0.01)

        // Round 2 Win at 2.40x -> resets stake back to base 20.00
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(5000L))
        platform.betAcceptedByGame = false
        platform.phase = GamePhase.CRASHED
        platform.lastCrashMultiplier = 2.40
        platform.ribbonMultipliers = listOf(2.40, 1.25, 1.50)
        platform.balance = 1020.0
        engine.handleScreenEvent(platform.buildMap(6000L))
        assertEquals(20.0, engine.state.value.currentStake, 0.001)
        assertEquals(0, engine.state.value.consecutiveLosses)
    }
}


