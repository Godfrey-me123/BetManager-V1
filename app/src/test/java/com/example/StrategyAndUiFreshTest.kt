package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AcoChipState
import com.example.data.engine.LiveCrashSample
import com.example.data.engine.StrategyEvaluator
import com.example.data.engine.UiPresentationMapper
import com.example.data.engine.UiSystemState
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.CashOutMode
import com.example.data.model.GameRecoveryState
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyRule
import com.example.data.model.StrategyRuleType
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

/**
 * Fresh tests covering:
 * - StrategyEvaluator.evaluateUnified fires on matched pattern and suppresses duplicate consumed signature.
 * - UiPresentationMapper.resolveSystemState maps engine states deterministically.
 * - BetManagerRepository persists AfterLossMode.DOUBLE and AuthoritativeProgression immediately.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StrategyAndUiFreshTest {

    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun evaluateUnified_matchesConsecutiveLowRule_andSkipsWhenSignatureConsumed() {
        val config = StrategyConfig(
            bettingMode = BettingMode.USE_STRATEGY_RULES,
            afterLoss = AfterLossMode.DOUBLE
        )
        val rule = StrategyRule(
            id = 1L,
            name = "Two Lows Below 2x",
            description = "Bet after 2 consecutive crashes below 2.00x",
            type = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
            enabled = true,
            thresholdMultiplier = 2.0,
            consecutiveCount = 2
        )
        val samplesNewestFirst = listOf(
            LiveCrashSample(orderIndex = 2L, multiplier = 1.45, timestampMs = 2_000L, gameId = "aviator"),
            LiveCrashSample(orderIndex = 1L, multiplier = 1.22, timestampMs = 1_000L, gameId = "aviator")
        )

        val matched = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = listOf(rule),
            customStrategies = emptyList(),
            liveSamplesNewestFirst = samplesNewestFirst,
            consumedSignatures = emptySet(),
            sessionGameId = "aviator",
            nowMs = 3_000L
        )
        assertTrue(matched.decision.shouldBet)
        assertTrue(matched.primaryProgress.isMatched)
        assertFalse(matched.primaryProgress.isConsumed)
        val sig = matched.primaryProgress.triggerSignature
        assertTrue(sig.isNotBlank())

        val consumed = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = listOf(rule),
            customStrategies = emptyList(),
            liveSamplesNewestFirst = samplesNewestFirst,
            consumedSignatures = setOf(sig),
            sessionGameId = "aviator",
            nowMs = 3_500L
        )
        assertFalse(consumed.decision.shouldBet)
        assertTrue(consumed.primaryProgress.isConsumed)
    }

    @Test
    fun resolveSystemState_mapsPrimaryStatesDeterministically() {
        assertEquals(
            UiSystemState.STOPPED,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = false,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.IDLE,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.FINDING_GAME,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.GAME_MISSING,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.WATCHING,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.IN_ROUND,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = true
            )
        )
        assertEquals(
            UiSystemState.BLOCKED_SAFETY,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = true,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = false
            )
        )
    }

    @Test
    fun repository_persistsAfterLossModeDoubleAndAuthoritativeProgressionImmediately() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                autoBalanceBaseStakeEnabled = false
            )
        )
        val loaded = repository.getConfig()
        assertEquals(AfterLossMode.DOUBLE, loaded.afterLoss)
        assertTrue(loaded.lossProgressionEnabled)

        val saved = repository.saveAuthoritativeProgression(
            currentStake = 40.0,
            consecutiveLosses = 1,
            recoveryDeficit = 20.0
        )
        val reloaded = repository.getAuthoritativeProgression(20.0)
        assertEquals(40.0, reloaded.currentStake, 0.001)
        assertEquals(1, reloaded.consecutiveLosses)
        assertEquals(20.0, reloaded.recoveryDeficit, 0.001)
        assertEquals(saved.version, reloaded.version)
    }
}
