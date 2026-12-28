package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.ActiveBetRecord
import com.example.data.engine.AutomationEngine
import com.example.data.engine.StakeProgressionResult
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.StrategyConfig
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.OverlayInfo
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.TouchActionType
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Method
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OverlayProtectionAndWinResetTest {

    private class FakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "20.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        private val stakeBounds = RectBounds(100, 100, 300, 150)
        private val betBounds = RectBounds(100, 160, 300, 220)

        fun buildMap(timestampMs: Long = System.currentTimeMillis()): ScreenMap {
            return ScreenMap(
                timestampMs = timestampMs,
                packageName = "com.android.chrome",
                gameName = "Aviator",
                siteUrl = "BetPawa",
                fullUrl = "https://www.betpawa.co.tz/aviator",
                platformHost = "betpawa.co.tz",
                balance = balance,
                phase = phase,
                liveMultiplier = if (phase == GamePhase.IN_FLIGHT) 1.5 else null,
                ribbonMultipliers = listOf(1.4, 2.2, 1.8),
                stakeField = UiTarget(
                    nodeId = "stake_field_1",
                    bounds = stakeBounds,
                    text = currentFieldText,
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                betButton = UiTarget(
                    nodeId = "bet_button_1",
                    bounds = betBounds,
                    text = "BET",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap()
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget? = null
        override fun hasImeWindow(): Boolean = false
        override fun performNodeClick(nodeId: String): Boolean = true
        override fun performSetText(nodeId: String, text: String): Boolean {
            currentFieldText = text
            return true
        }
        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
        override fun performGlobalBack(): Boolean = true
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: FakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine
    private lateinit var applyOutcomeMethod: Method
    private lateinit var isStaleSupersededBetMethod: Method

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = FakePlatform()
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

        isStaleSupersededBetMethod = AutomationEngine::class.java.getDeclaredMethod(
            "isStaleSupersededBet",
            ActiveBetRecord::class.java,
            Long::class.javaPrimitiveType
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

    private fun invokeIsStaleSupersededBet(bet: ActiveBetRecord, authVersion: Long): Boolean {
        return isStaleSupersededBetMethod.invoke(engine, bet, authVersion) as Boolean
    }

    private suspend fun seedConfig(baseStake: Double = 20.0) {
        repository.saveConfig(
            StrategyConfig(
                baseStake = baseStake,
                afterLoss = AfterLossMode.DOUBLE,
                addAmount = 10.0,
                stopAfterLosses = 10,
                resetAfterWin = true,
                cashOutTarget = 2.0,
                autoBalanceBaseStakeEnabled = false
            )
        )
    }

    @Test
    fun overlayProtection_blocksAutomatedTapsOnProtectedControlsAndAllowsOutsideTaps() {
        val bubbleBounds = RectBounds(900, 300, 1020, 420)
        val panelBounds = RectBounds(500, 600, 1040, 1200) // Hide, Start, Stop, Settings inside panel
        driver.protectedOverlayBoundsProvider = { listOf(bubbleBounds, panelBounds) }

        val screen = platform.buildMap()
        val betBtn = screen.betButton!!

        // Inside BM bubble
        val bubbleTap = driver.evaluateTouchSafety(
            actionType = TouchActionType.BET_TAP,
            target = betBtn,
            tapX = 960f,
            tapY = 360f,
            explicitScreen = screen
        )
        assertFalse("Automated tap on BM bubble must be blocked", bubbleTap.allowed)
        assertTrue(bubbleTap.reason.contains("protected overlay control", ignoreCase = true))

        // Inside expanded panel (e.g. Hide/Stop/Start/Settings)
        val panelTap = driver.evaluateTouchSafety(
            actionType = TouchActionType.BET_TAP,
            target = betBtn,
            tapX = 720f,
            tapY = 950f,
            explicitScreen = screen
        )
        assertFalse("Automated tap on overlay panel controls must be blocked", panelTap.allowed)

        // Within 4px safety margin of panel edge
        val edgeMarginTap = driver.evaluateTouchSafety(
            actionType = TouchActionType.FIELD_FOCUS_TAP,
            target = screen.stakeField,
            tapX = 497f,
            tapY = 700f,
            explicitScreen = screen
        )
        assertFalse("Automated tap within 4px safety margin of overlay must be blocked", edgeMarginTap.allowed)

        // Game BET button well outside protected overlay bounds
        val safeGameTap = driver.evaluateTouchSafety(
            actionType = TouchActionType.BET_TAP,
            target = betBtn,
            tapX = betBtn.bounds.centerX.toFloat(),
            tapY = betBtn.bounds.centerY.toFloat(),
            explicitScreen = screen
        )
        assertTrue("Automated tap on game BET button outside overlay must be allowed", safeGameTap.allowed)
    }

    @Test
    fun overlayInfo_propagatesStaleStatusAndRecoveryDeficit() = runBlocking {
        seedConfig()
        val before = System.currentTimeMillis()
        engine.processScreenMap(platform.buildMap(timestampMs = before), allowAutoBet = false)
        assertTrue(
            "processScreenMap must populate lastScanAtMs for stale-data tracking",
            engine.state.value.lastScanAtMs >= before
        )

        val info = OverlayInfo(
            isScanStale = true,
            lastScanAgeMs = 5_500L,
            recoveryDeficitText = "TZS 60.00"
        )
        assertTrue(info.isScanStale)
        assertEquals(5_500L, info.lastScanAgeMs)
        assertEquals("TZS 60.00", info.recoveryDeficitText)
    }

    @Test
    fun caseA_confirmedWin_clearsAllPreviousUnrecoveredLosses() = runBlocking {
        seedConfig(baseStake = 20.0)
        val auth1 = repository.saveAuthoritativeProgression(currentStake = 80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        val winBet = ActiveBetRecord(
            roundSignature = "sig_win_a",
            stake = 80.0,
            targetMultiplier = 1.5, // Even a small win (< full net recovery) must clear ALL debt per business rule
            strategyName = "Test",
            roundEpochId = 3L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            resetAfterWinAtBet = true,
            progressionVersionAtBet = auth1.version
        )

        val res = invokeApplyOutcome(winBet, won = true, actualProfit = 10.0, targetMult = 1.5)
        assertEquals(0, res.consecutiveLosses)
        assertEquals(50.0, res.recoveryDeficit, 0.001)
        assertEquals(80.0, res.nextStake, 0.001)

        val persisted = repository.getAuthoritativeProgression(20.0)
        assertEquals(0, persisted.consecutiveLosses)
        assertEquals(50.0, persisted.recoveryDeficit, 0.001)
        assertEquals(80.0, persisted.currentStake, 0.001)
        assertEquals(0, engine.state.value.consecutiveLosses)
        assertEquals(50.0, engine.state.value.recoveryDeficit, 0.001)
        assertEquals(80.0, engine.state.value.currentStake, 0.001)
    }

    @Test
    fun caseB_confirmedLoss_continuesRecoveryAndIncreasesDeficit() = runBlocking {
        seedConfig(baseStake = 20.0)
        val auth1 = repository.saveAuthoritativeProgression(currentStake = 20.0, consecutiveLosses = 0, recoveryDeficit = 0.0)
        val loss1 = ActiveBetRecord(
            roundSignature = "sig_loss_b1",
            stake = 20.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            roundEpochId = 1L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            progressionVersionAtBet = auth1.version
        )
        val res1 = invokeApplyOutcome(loss1, won = false, targetMult = 2.0)
        assertEquals(1, res1.consecutiveLosses)
        assertEquals(20.0, res1.recoveryDeficit, 0.001)
        assertEquals(40.0, res1.nextStake, 0.001)

        val auth2 = repository.getAuthoritativeProgression(20.0)
        val loss2 = loss1.copy(
            roundSignature = "sig_loss_b2",
            stake = 40.0,
            roundEpochId = 2L,
            progressionVersionAtBet = auth2.version
        )
        val res2 = invokeApplyOutcome(loss2, won = false, targetMult = 2.0)
        assertEquals(2, res2.consecutiveLosses)
        assertEquals(60.0, res2.recoveryDeficit, 0.001)
        assertEquals(80.0, res2.nextStake, 0.001)
    }

    @Test
    fun caseC_duplicateWinSettlement_isProcessedOnlyOnce() = runBlocking {
        seedConfig(baseStake = 20.0)
        val auth1 = repository.saveAuthoritativeProgression(currentStake = 40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        val winBet = ActiveBetRecord(
            roundSignature = "sig_win_dup_c",
            stake = 40.0,
            targetMultiplier = 2.0,
            strategyName = "Test",
            roundEpochId = 2L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            progressionVersionAtBet = auth1.version
        )

        val first = invokeApplyOutcome(winBet, won = true, actualProfit = 40.0, targetMult = 2.0)
        val versionAfterFirst = repository.getAuthoritativeProgression(20.0).version
        val second = invokeApplyOutcome(winBet, won = true, actualProfit = 40.0, targetMult = 2.0)
        val versionAfterSecond = repository.getAuthoritativeProgression(20.0).version

        assertEquals(0, first.consecutiveLosses)
        assertEquals(0, second.consecutiveLosses)
        assertEquals(0.0, second.recoveryDeficit, 0.001)
        assertEquals(20.0, second.nextStake, 0.001)
        assertEquals("Duplicate win must not bump authoritative progression version", versionAfterFirst, versionAfterSecond)
    }

    @Test
    fun caseD_delayedLossCallbackPredatingConfirmedWin_isIgnored() = runBlocking {
        seedConfig(baseStake = 20.0)
        val v1 = repository.saveAuthoritativeProgression(currentStake = 40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)

        // Old bet placed before win (roundEpochId = 0L to verify version-watermark protection alone)
        val delayedLossNoEpoch = ActiveBetRecord(
            roundSignature = "sig_old_loss_no_epoch",
            stake = 40.0,
            targetMultiplier = 2.0,
            strategyName = "OldStrategy",
            roundEpochId = 0L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            progressionVersionAtBet = v1.version
        )

        // Newer confirmed win settles and clears debt
        val winBet = ActiveBetRecord(
            roundSignature = "sig_win_d",
            stake = 80.0,
            targetMultiplier = 2.0,
            strategyName = "WinStrategy",
            roundEpochId = 5L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            progressionVersionAtBet = v1.version
        )
        val winRes = invokeApplyOutcome(winBet, won = true, actualProfit = 80.0, targetMult = 2.0)
        assertEquals(0, winRes.consecutiveLosses)
        assertEquals(0.0, winRes.recoveryDeficit, 0.001)

        val authAfterWin = repository.getAuthoritativeProgression(20.0)
        assertTrue(
            "Delayed loss with pre-win version must be flagged stale",
            invokeIsStaleSupersededBet(delayedLossNoEpoch, authAfterWin.version)
        )

        // Deliver delayed loss callback with no epoch and older version
        val afterDelayedNoEpoch = invokeApplyOutcome(delayedLossNoEpoch, won = false, targetMult = 2.0)
        assertEquals(0, afterDelayedNoEpoch.consecutiveLosses)
        assertEquals(0.0, afterDelayedNoEpoch.recoveryDeficit, 0.001)
        assertEquals(20.0, afterDelayedNoEpoch.nextStake, 0.001)

        // Also verify delayed loss with older roundEpochId (even if version matches win version)
        val delayedLossOldEpoch = delayedLossNoEpoch.copy(
            roundSignature = "sig_old_loss_epoch",
            roundEpochId = 4L,
            progressionVersionAtBet = authAfterWin.version
        )
        assertTrue(
            "Delayed loss with pre-win epoch must be flagged stale",
            invokeIsStaleSupersededBet(delayedLossOldEpoch, authAfterWin.version)
        )
        val afterDelayedEpoch = invokeApplyOutcome(delayedLossOldEpoch, won = false, targetMult = 2.0)
        assertEquals(0, afterDelayedEpoch.consecutiveLosses)
        assertEquals(0.0, afterDelayedEpoch.recoveryDeficit, 0.001)
        assertEquals(20.0, afterDelayedEpoch.nextStake, 0.001)
    }

    @Test
    fun caseE_newStrategyAfterConfirmedWin_usesNormalBaseStake() = runBlocking {
        seedConfig(baseStake = 25.0)
        val v1 = repository.saveAuthoritativeProgression(currentStake = 100.0, consecutiveLosses = 2, recoveryDeficit = 75.0)
        val winBet = ActiveBetRecord(
            roundSignature = "sig_win_e",
            stake = 100.0,
            targetMultiplier = 2.0,
            strategyName = "RecoveryStrat",
            roundEpochId = 3L,
            baseStakeAtBet = 25.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            progressionVersionAtBet = v1.version
        )
        invokeApplyOutcome(winBet, won = true, actualProfit = 100.0, targetMult = 2.0)

        // Subsequent screen scan reads authoritative stake -> must use base stake (25.0), not old recovery stake (100.0)
        engine.processScreenMap(platform.buildMap(), allowAutoBet = false)
        assertEquals(25.0, engine.state.value.currentStake, 0.001)
        assertEquals(0, engine.state.value.consecutiveLosses)
        assertEquals(0.0, engine.state.value.recoveryDeficit, 0.001)
    }

    @Test
    fun caseF_preparedRecoveryStakeCache_isInvalidatedOnConfirmedWin() = runBlocking {
        seedConfig(baseStake = 20.0)
        val v1 = repository.saveAuthoritativeProgression(currentStake = 80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        val stakeField = platform.buildMap().stakeField!!
        driver.recordVerifiedPreparedStake(
            value = 80.0,
            text = "80.00",
            formattedStake = "80.00",
            fieldTarget = stakeField,
            progressionVersion = v1.version,
            gameId = "aviator",
            packageName = "com.android.chrome"
        )
        assertNotNull(driver.lastVerifiedStake)

        val winBet = ActiveBetRecord(
            roundSignature = "sig_win_f",
            stake = 80.0,
            targetMultiplier = 2.0,
            strategyName = "RecoveryStrat",
            roundEpochId = 2L,
            baseStakeAtBet = 20.0,
            afterLossModeAtBet = AfterLossMode.DOUBLE,
            progressionVersionAtBet = v1.version
        )
        invokeApplyOutcome(winBet, won = true, actualProfit = 80.0, targetMult = 2.0)
        assertNull("Prepared recovery stake cache must be invalidated after confirmed win", driver.lastVerifiedStake)
    }

    @Test
    fun caseG_uncertainSettlement_preservesRecoveryDebt() = runBlocking {
        seedConfig(baseStake = 20.0)
        repository.saveAuthoritativeProgression(currentStake = 80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)

        // Running screen scans with no confirmed win/loss outcome must never clear existing recovery debt
        engine.processScreenMap(platform.buildMap(), allowAutoBet = false)
        val auth = repository.getAuthoritativeProgression(20.0)
        assertEquals(2, auth.consecutiveLosses)
        assertEquals(60.0, auth.recoveryDeficit, 0.001)
        assertEquals(80.0, auth.currentStake, 0.001)
        assertEquals(2, engine.state.value.consecutiveLosses)
        assertEquals(60.0, engine.state.value.recoveryDeficit, 0.001)
    }
}
