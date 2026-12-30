package com.example

import com.example.data.engine.RecoveryStageState
import com.example.data.engine.StakeCalculator
import com.example.data.local.AuthoritativeProgression
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.StakeProgressionMode
import com.example.data.model.StrategyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fresh unit tests verifying pure stake progression invariants:
 * - DOUBLE uses previousStake * 2 strictly (never base * 2^newLossStreak).
 * - Stop-after-N-losses pauses and resets stake/streak/deficit to base.
 * - ADD and KEEP modes behave deterministically.
 * - Win resets stake to base, streak to 0, and recovery deficit to 0.
 * - StrategyConfig.normalized() treats afterLoss as the single source of truth.
 */
class StakeProgressionFreshTest {

    @Test
    fun doubleMode_usesPurePreviousTimesTwo_notBaseTimesPowerOfStreak() {
        // Intentionally mismatch previousStake (35) and previousConsecutiveLosses (3)
        // against baseStake (20). Formula base * 2^4 would give 320; pure prev * 2 gives 70.
        val result = StakeCalculator.onLoss(
            previousStake = 35.0,
            baseStake = 20.0,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = 3,
            stopAfterLosses = 0,
            currentDeficit = 60.0
        )
        assertFalse(result.shouldStop)
        assertEquals(70.0, result.nextStake, 0.001)
        assertEquals(4, result.consecutiveLosses)
        assertEquals(95.0, result.recoveryDeficit, 0.001)
    }

    @Test
    fun doubleMode_sequentialLosses_doubleCleanlyUntilStopAfterLosses() {
        val base = 20.0
        val loss1 = StakeCalculator.onLoss(
            previousStake = base,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = 0,
            stopAfterLosses = 3,
            currentDeficit = 0.0
        )
        assertFalse(loss1.shouldStop)
        assertEquals(40.0, loss1.nextStake, 0.001)
        assertEquals(1, loss1.consecutiveLosses)
        assertEquals(20.0, loss1.recoveryDeficit, 0.001)

        val loss2 = StakeCalculator.onLoss(
            previousStake = loss1.nextStake,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = loss1.consecutiveLosses,
            stopAfterLosses = 3,
            currentDeficit = loss1.recoveryDeficit
        )
        assertFalse(loss2.shouldStop)
        assertEquals(80.0, loss2.nextStake, 0.001)
        assertEquals(2, loss2.consecutiveLosses)
        assertEquals(60.0, loss2.recoveryDeficit, 0.001)

        val loss3 = StakeCalculator.onLoss(
            previousStake = loss2.nextStake,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = loss2.consecutiveLosses,
            stopAfterLosses = 3,
            currentDeficit = loss2.recoveryDeficit
        )
        assertTrue(loss3.shouldStop)
        assertNotNull(loss3.stopReason)
        assertEquals(base, loss3.nextStake, 0.001)
        assertEquals(0, loss3.consecutiveLosses)
        assertEquals(0.0, loss3.recoveryDeficit, 0.001)
    }

    @Test
    fun doubleMode_withHigherBaseAfterClamp_doublesClampedPrevious() {
        val result = StakeCalculator.onLoss(
            previousStake = 10.0,
            baseStake = 20.0,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = 0,
            stopAfterLosses = 5
        )
        assertEquals(40.0, result.nextStake, 0.001)
        assertEquals(1, result.consecutiveLosses)
    }

    @Test
    fun doubleMode_respectsMaxStakeCap() {
        val result = StakeCalculator.onLoss(
            previousStake = 80.0,
            baseStake = 20.0,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = 2,
            stopAfterLosses = 0,
            maxStake = 120.0
        )
        assertEquals(120.0, result.nextStake, 0.001)
    }

    @Test
    fun addAndKeepModes_behaveCorrectly() {
        val add1 = StakeCalculator.onLoss(
            previousStake = 20.0,
            baseStake = 20.0,
            mode = AfterLossMode.ADD,
            addAmount = 15.0,
            previousConsecutiveLosses = 0,
            stopAfterLosses = 5
        )
        assertEquals(35.0, add1.nextStake, 0.001)
        assertEquals(1, add1.consecutiveLosses)

        val add2 = StakeCalculator.onLoss(
            previousStake = add1.nextStake,
            baseStake = 20.0,
            mode = AfterLossMode.ADD,
            addAmount = 15.0,
            previousConsecutiveLosses = add1.consecutiveLosses,
            stopAfterLosses = 5
        )
        assertEquals(50.0, add2.nextStake, 0.001)
        assertEquals(2, add2.consecutiveLosses)

        val keep = StakeCalculator.onLoss(
            previousStake = 40.0,
            baseStake = 20.0,
            mode = AfterLossMode.KEEP,
            previousConsecutiveLosses = 1,
            stopAfterLosses = 5
        )
        assertEquals(20.0, keep.nextStake, 0.001)
        assertEquals(2, keep.consecutiveLosses)
    }

    @Test
    fun onWin_resetsToBaseStakeZeroLossesAndZeroDeficit() {
        val win = StakeCalculator.onWin(
            baseStake = 20.0,
            previousStake = 80.0,
            previousConsecutiveLosses = 2,
            currentDeficit = 60.0,
            resetAfterWin = true
        )
        assertFalse(win.shouldStop)
        assertEquals(20.0, win.nextStake, 0.001)
        assertEquals(0, win.consecutiveLosses)
        assertEquals(0.0, win.recoveryDeficit, 0.001)
    }

    @Test
    fun resolveAuthoritativeRecovery_usesDoubledStakeDuringRecoveryAndBaseAfterWin() {
        val cfg = StrategyConfig(
            baseStake = 20.0,
            afterLoss = AfterLossMode.DOUBLE,
            bettingMode = BettingMode.USE_STRATEGY_RULES,
            autoBalanceBaseStakeEnabled = false
        )
        val activeRecovery = StakeCalculator.resolveAuthoritativeRecovery(
            config = cfg,
            progression = AuthoritativeProgression(
                currentStake = 40.0,
                consecutiveLosses = 1,
                recoveryDeficit = 20.0,
                version = 2L
            )
        )
        assertTrue(activeRecovery.isRecoveryActive)
        assertEquals(RecoveryStageState.RECOVERY_ACTIVE, activeRecovery.stage)
        assertEquals(40.0, activeRecovery.targetStake, 0.001)
        assertEquals(1, activeRecovery.consecutiveLosses)

        val afterWin = StakeCalculator.resolveAuthoritativeRecovery(
            config = cfg,
            progression = AuthoritativeProgression(
                currentStake = 20.0,
                consecutiveLosses = 0,
                recoveryDeficit = 0.0,
                version = 3L
            )
        )
        assertFalse(afterWin.isRecoveryActive)
        assertEquals(RecoveryStageState.NO_RECOVERY_REQUIRED, afterWin.stage)
        assertEquals(20.0, afterWin.targetStake, 0.001)
    }

    @Test
    fun strategyConfigNormalized_keepsAfterLossAsSingleSourceOfTruth() {
        val raw = StrategyConfig(
            baseStake = 20.0,
            afterLoss = AfterLossMode.DOUBLE,
            addAmount = 12.0,
            lossProgressionEnabled = false,
            lossProgressionMode = StakeProgressionMode.DISABLED,
            lossProgressionAddAmount = 99.0,
            isMartingaleEnabled = false
        )
        val normalized = raw.normalized()
        assertEquals(AfterLossMode.DOUBLE, normalized.afterLoss)
        assertTrue(normalized.lossProgressionEnabled)
        assertEquals(StakeProgressionMode.DOUBLE_AMOUNT, normalized.lossProgressionMode)
        assertEquals(12.0, normalized.lossProgressionAddAmount, 0.001)
        assertTrue(normalized.isMartingaleEnabled)

        val keep = raw.copy(afterLoss = AfterLossMode.KEEP).normalized()
        assertFalse(keep.lossProgressionEnabled)
        assertEquals(StakeProgressionMode.DISABLED, keep.lossProgressionMode)
        assertFalse(keep.isMartingaleEnabled)
    }

    @Test
    fun doubleMode_defaultStopAfterLossesIsZero_doublesThroughFiveLossSafetyZoneWithoutReset() {
        val base = 20.0
        // Verify default in StrategyConfig is 0
        val cfg = StrategyConfig(baseStake = base, afterLoss = AfterLossMode.DOUBLE)
        assertEquals(0, cfg.stopAfterLosses)

        // Loss 1: 20 -> 40
        val loss1 = StakeCalculator.onLoss(
            previousStake = base,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = 0,
            stopAfterLosses = cfg.stopAfterLosses,
            currentDeficit = 0.0
        )
        assertFalse(loss1.shouldStop)
        assertEquals(40.0, loss1.nextStake, 0.001)
        assertEquals(1, loss1.consecutiveLosses)
        assertEquals(20.0, loss1.recoveryDeficit, 0.001)

        // Loss 2: 40 -> 80
        val loss2 = StakeCalculator.onLoss(
            previousStake = loss1.nextStake,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = loss1.consecutiveLosses,
            stopAfterLosses = cfg.stopAfterLosses,
            currentDeficit = loss1.recoveryDeficit
        )
        assertFalse(loss2.shouldStop)
        assertEquals(80.0, loss2.nextStake, 0.001)
        assertEquals(2, loss2.consecutiveLosses)
        assertEquals(60.0, loss2.recoveryDeficit, 0.001)

        // Loss 3: 80 -> 160 (crucial: must NOT stop/reset at 3 losses!)
        val loss3 = StakeCalculator.onLoss(
            previousStake = loss2.nextStake,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = loss2.consecutiveLosses,
            stopAfterLosses = cfg.stopAfterLosses,
            currentDeficit = loss2.recoveryDeficit
        )
        assertFalse("Must NOT stop after 3 losses when stopAfterLosses=0", loss3.shouldStop)
        assertEquals(160.0, loss3.nextStake, 0.001)
        assertEquals(3, loss3.consecutiveLosses)
        assertEquals(140.0, loss3.recoveryDeficit, 0.001)

        // Loss 4: 160 -> 320
        val loss4 = StakeCalculator.onLoss(
            previousStake = loss3.nextStake,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = loss3.consecutiveLosses,
            stopAfterLosses = cfg.stopAfterLosses,
            currentDeficit = loss3.recoveryDeficit
        )
        assertFalse(loss4.shouldStop)
        assertEquals(320.0, loss4.nextStake, 0.001)
        assertEquals(4, loss4.consecutiveLosses)
        assertEquals(300.0, loss4.recoveryDeficit, 0.001)

        // Loss 5: 320 -> 640 (Safety Zone limit)
        val loss5 = StakeCalculator.onLoss(
            previousStake = loss4.nextStake,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = loss4.consecutiveLosses,
            stopAfterLosses = cfg.stopAfterLosses,
            currentDeficit = loss4.recoveryDeficit
        )
        assertFalse(loss5.shouldStop)
        assertEquals(640.0, loss5.nextStake, 0.001)
        assertEquals(5, loss5.consecutiveLosses)
        assertEquals(620.0, loss5.recoveryDeficit, 0.001)

        // Confirmed win after 5 losses immediately resets back to base stake, 0 losses, and 0 deficit
        val win = StakeCalculator.onWin(
            baseStake = base,
            previousStake = loss5.nextStake,
            previousConsecutiveLosses = loss5.consecutiveLosses,
            currentDeficit = loss5.recoveryDeficit,
            resetAfterWin = true
        )
        assertFalse(win.shouldStop)
        assertEquals(base, win.nextStake, 0.001)
        assertEquals(0, win.consecutiveLosses)
        assertEquals(0.0, win.recoveryDeficit, 0.001)
    }

    @Test
    fun gameSessionSnapshot_defaultStopAfterLosses_isZero() {
        val snapshot = com.example.data.model.GameSessionSnapshot()
        assertEquals(0, snapshot.stopAfterLosses)
    }

    @Test
    fun baseStake100_sequentialLossesAndWinSequence() {
        val base = 100.0

        // Loss 1: 100 -> 200
        val l1 = StakeCalculator.onLoss(
            previousStake = base,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = 0
        )
        assertEquals(200.0, l1.nextStake, 0.001)
        assertEquals(1, l1.consecutiveLosses)

        // Loss 2: 200 -> 400 (never base * 2^2 = 400 from base, but previous 200 * 2 = 400)
        val l2 = StakeCalculator.onLoss(
            previousStake = l1.nextStake,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = l1.consecutiveLosses
        )
        assertEquals(400.0, l2.nextStake, 0.001)
        assertEquals(2, l2.consecutiveLosses)

        // Loss 3: 400 -> 800
        val l3 = StakeCalculator.onLoss(
            previousStake = l2.nextStake,
            baseStake = base,
            mode = AfterLossMode.DOUBLE,
            previousConsecutiveLosses = l2.consecutiveLosses
        )
        assertEquals(800.0, l3.nextStake, 0.001)
        assertEquals(3, l3.consecutiveLosses)

        // Win: 800 -> returns to base (100)
        val win = StakeCalculator.onWin(
            baseStake = base,
            previousStake = l3.nextStake,
            previousConsecutiveLosses = l3.consecutiveLosses,
            resetAfterWin = true
        )
        assertEquals(base, win.nextStake, 0.001)
        assertEquals(0, win.consecutiveLosses)
        assertEquals(0.0, win.recoveryDeficit, 0.001)
    }
}
