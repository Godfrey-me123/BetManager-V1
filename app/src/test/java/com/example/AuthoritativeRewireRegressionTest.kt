package com.example

import com.example.data.engine.GameSessionRecoveryManager
import com.example.data.engine.RecoveryActionPlan
import com.example.data.engine.StakeCalculator
import com.example.data.engine.StrategyEvaluator
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.GameRecoveryState
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyRule
import com.example.data.model.StrategyRuleType
import com.example.service.GamePhase
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanMode
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.UiTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthoritativeRewireRegressionTest {

    @Test
    fun stakeCalculatorOnWin_paysDownDeficitBeforeResettingToBase() {
        // Partial win via explicit actualProfit
        val partial = StakeCalculator.onWin(
            baseStake = 20.0,
            previousStake = 80.0,
            previousConsecutiveLosses = 2,
            currentDeficit = 60.0,
            targetMultiplier = 2.0,
            resetAfterWin = true,
            actualProfit = 25.0,
            minStake = 1.0,
            maxStake = 10_000.0
        )
        assertEquals(0, partial.consecutiveLosses)
        assertEquals(35.0, partial.recoveryDeficit, 0.001)
        assertEquals(80.0, partial.nextStake, 0.001)

        // Full payoff via fallback targetMultiplier * (target - 1)
        val full = StakeCalculator.onWin(
            baseStake = 20.0,
            previousStake = 80.0,
            previousConsecutiveLosses = 0,
            currentDeficit = 35.0,
            targetMultiplier = 2.0,
            resetAfterWin = true,
            actualProfit = null,
            minStake = 1.0,
            maxStake = 10_000.0
        )
        assertEquals(0, full.consecutiveLosses)
        assertEquals(0.0, full.recoveryDeficit, 0.001)
        assertEquals(20.0, full.nextStake, 0.001)
    }

    @Test
    fun recoveryManager_neverExhausts_andPrefersCasinoOverHome() {
        val manager = GameSessionRecoveryManager()
        val snap = GameSessionSnapshot(
            sessionActive = true,
            platformPackage = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteName = "betPawa",
            isBrowserPlatform = false,
            gameId = "aviator",
            gameTitle = "Aviator",
            recoveryState = GameRecoveryState.GAME_MISSING,
            recoveryAttemptCount = 35,
            lastRecoveryAttemptMs = 1_000L,
            gameMissingSinceMs = 0L
        )
        val emptyLobby = ScreenMap(
            timestampMs = 5_000L,
            packageName = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteUrl = "betPawa",
            platformScreenType = PlatformScreenType.GAME_LOBBY,
            clickableTargets = emptyList()
        )
        assertFalse(manager.isRecoveryExhausted(snap, emptyLobby))

        val homeTarget = UiTarget(
            nodeId = "nav_home",
            text = "Home",
            bounds = RectBounds(0, 900, 200, 1000),
            isClickable = true,
            isVisible = true
        )
        val casinoTarget = UiTarget(
            nodeId = "nav_casino",
            text = "Casino",
            bounds = RectBounds(200, 900, 400, 1000),
            isClickable = true,
            isVisible = true
        )
        val homeMap = ScreenMap(
            timestampMs = 5_000L,
            packageName = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteUrl = "betPawa",
            platformScreenType = PlatformScreenType.PLATFORM_HOME,
            clickableTargets = listOf(homeTarget, casinoTarget)
        )
        val plan = manager.planReconnectionAction(snap, homeMap, "com.example.betmanager", 5_000L)
        assertTrue("Expected TapTarget toward Casino, got $plan", plan is RecoveryActionPlan.TapTarget)
        assertTrue((plan as RecoveryActionPlan.TapTarget).target.text.equals("Casino", ignoreCase = true))

        // After 35 attempts with no card/lobby/URL, still loops with Back (odd attempt) instead of None
        val fallbackOdd = manager.planReconnectionAction(snap, emptyLobby, "com.example.betmanager", 5_000L)
        assertTrue("Expected NavigateBack on high odd attempt, got $fallbackOdd", fallbackOdd is RecoveryActionPlan.NavigateBack)

        val fallbackEven = manager.planReconnectionAction(
            snap.copy(recoveryAttemptCount = 36),
            emptyLobby,
            "com.example.betmanager",
            5_000L
        )
        assertTrue("Expected LaunchAppOrUrl on high even attempt, got $fallbackEven", fallbackEven is RecoveryActionPlan.LaunchAppOrUrl)
    }

    @Test
    fun scanScheduler_tracksSetupLiveAndBurstModes() {
        val dummyPlatform = object : com.example.service.DriverPlatform {
            override val ownPackageName: String = "com.example.betmanager"
            override fun scanScreen(): ScreenMap = ScreenMap(timestampMs = 1_000L, packageName = "com.betpawa.app")
            override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
            override fun findFocusedInput(): UiTarget? = null
            override fun hasImeWindow(): Boolean = false
            override fun performNodeClick(nodeId: String): Boolean = true
            override fun performSetText(nodeId: String, text: String): Boolean = true
            override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
            override fun performGlobalBack(): Boolean = true
        }
        val scheduler = ScanScheduler(platform = dummyPlatform)
        assertEquals(ScanMode.LIVE, scheduler.scanMode)
        assertFalse(scheduler.isSignalBurstActive)

        scheduler.setBurstMode(true)
        assertTrue(scheduler.isSignalBurstActive)

        scheduler.setMode(ScanMode.SETUP)
        assertEquals(ScanMode.SETUP, scheduler.scanMode)
        assertFalse(scheduler.isSignalBurstActive)

        scheduler.setBurstMode(true)
        assertFalse("Burst mode must stay off in SETUP mode", scheduler.isSignalBurstActive)

        scheduler.setMode(ScanMode.LIVE)
        assertEquals(ScanMode.LIVE, scheduler.scanMode)
    }

    @Test
    fun strategyEvaluator_neverSaysBetReadyWhenConsumed() {
        val config = StrategyConfig(
            baseStake = 10.0,
            afterLoss = AfterLossMode.DOUBLE,
            bettingMode = BettingMode.USE_STRATEGY_RULES
        )
        val rule = StrategyRule(
            id = 7L,
            name = "2x Low",
            description = "Two consecutive low crashes",
            type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
            consecutiveCount = 2,
            thresholdMultiplier = 2.0,
            enabled = true
        )
        val rounds = listOf(
            RoundRecord(id = 2L, roundId = "r2", crashMultiplier = 1.20, timestampMs = 2_000L, siteName = "test"),
            RoundRecord(id = 1L, roundId = "r1", crashMultiplier = 1.30, timestampMs = 1_000L, siteName = "test")
        )
        val unconsumed = StrategyEvaluator.evaluateWithProgress(
            config = config,
            rules = listOf(rule),
            recentRoundsNewestFirst = rounds,
            consumedSignatures = emptySet(),
            nowMs = 3_000L
        )
        assertTrue(unconsumed.decision.shouldBet)
        assertTrue(unconsumed.primaryProgress.statusText.contains("Bet Ready", ignoreCase = true))

        val consumedSig = unconsumed.primaryProgress.triggerSignature
        assertTrue(consumedSig.isNotBlank())
        val consumed = StrategyEvaluator.evaluateWithProgress(
            config = config,
            rules = listOf(rule),
            recentRoundsNewestFirst = rounds,
            consumedSignatures = setOf(consumedSig),
            nowMs = 3_000L
        )
        assertFalse(consumed.decision.shouldBet)
        assertFalse(consumed.primaryProgress.statusText.contains("Bet Ready", ignoreCase = true))
    }
}
