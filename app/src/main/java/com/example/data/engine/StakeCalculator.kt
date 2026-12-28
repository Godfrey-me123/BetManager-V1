package com.example.data.engine

import com.example.data.local.AuthoritativeProgression
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import kotlin.math.pow
import kotlin.math.roundToLong

enum class RecoveryStageState {
    NO_RECOVERY_REQUIRED,
    RECOVERY_ACTIVE,
    RECOVERY_STAKE_CALCULATED,
    RECOVERY_STAKE_SYNCHRONIZED,
    BET_PLACED_WITH_RECOVERY_STAKE,
    OUTCOME_PENDING_VERIFICATION,
    CONFIRMED_RECOVERY_LOSS,
    CONFIRMED_RECOVERY_WIN,
    RECOVERY_COMPLETED
}

data class AuthoritativeRecoveryState(
    val stage: RecoveryStageState,
    val isRecoveryActive: Boolean,
    val targetStake: Double,
    val consecutiveLosses: Int,
    val recoveryDeficit: Double,
    val version: Long,
    val reason: String = ""
)

data class StakeProgressionResult(
    val nextStake: Double,
    val consecutiveLosses: Int,
    val shouldStop: Boolean,
    val stopReason: String? = null,
    val recoveryDeficit: Double = 0.0
)

/**
 * Pure stake progression calculator (Section 4.1).
 * - After a win: reduces recovery deficit or returns to base stake if fully recovered.
 * - After a loss: DOUBLE (previous * 2), ADD (previous + addAmount), or KEEP (holds previous stake).
 * - Stop after N losses in a row: resets to base stake and pauses.
 */
object StakeCalculator {

    /**
     * Single authoritative recovery-state decision shared by both [AutomationEngine] and [BetSequence].
     * Reads [AuthoritativeProgression] and [StrategyConfig] consistently so engine and bet execution
     * can never disagree on whether recovery is active or what stake must be placed.
     */
    fun resolveAuthoritativeRecovery(
        config: StrategyConfig,
        progression: AuthoritativeProgression,
        hasContinuousRecoveryOwner: Boolean = false
    ): AuthoritativeRecoveryState {
        val clampedBase = clampStake(config.baseStake, config.minStake, config.maxStake)
        val losses = progression.consecutiveLosses.coerceAtLeast(0)
        val deficit = progression.recoveryDeficit.coerceAtLeast(0.0)
        val modeAllowsRecovery = config.afterLoss != AfterLossMode.KEEP
        val continuousRecoveryActive = hasContinuousRecoveryOwner &&
            config.continuousRecoveryPinkAbove10x &&
            config.bettingMode == BettingMode.USE_STRATEGY_RULES &&
            modeAllowsRecovery
        val isRecoveryActive = modeAllowsRecovery && (
            losses > 0 ||
                deficit > 0.01 ||
                continuousRecoveryActive
            )
        val rawStake = when {
            isRecoveryActive && progression.currentStake.isFinite() && progression.currentStake > 0.0 ->
                progression.currentStake
            config.autoBalanceBaseStakeEnabled && progression.currentStake.isFinite() && progression.currentStake > 0.0 ->
                progression.currentStake
            else -> clampedBase
        }
        val targetStake = if (rawStake.isFinite() && rawStake > 0.0) {
            clampStake(rawStake, config.minStake, config.maxStake)
        } else {
            Double.NaN
        }
        return AuthoritativeRecoveryState(
            stage = if (isRecoveryActive) RecoveryStageState.RECOVERY_ACTIVE else RecoveryStageState.NO_RECOVERY_REQUIRED,
            isRecoveryActive = isRecoveryActive,
            targetStake = targetStake,
            consecutiveLosses = losses,
            recoveryDeficit = roundCurrency(deficit),
            version = progression.version,
            reason = if (isRecoveryActive) {
                "losses=$losses deficit=${formatStake(deficit)}"
            } else {
                "base stake"
            }
        )
    }

    fun onWin(
        baseStake: Double,
        previousStake: Double = baseStake,
        previousConsecutiveLosses: Int = 0,
        currentDeficit: Double = 0.0,
        targetMultiplier: Double = 2.0,
        resetAfterWin: Boolean = true,
        actualProfit: Double? = null,
        minStake: Double = 0.0,
        maxStake: Double = 0.0
    ): StakeProgressionResult {
        val safeBase = clampStake(baseStake, minStake, maxStake)
        val safePrev = clampStake(previousStake.coerceAtLeast(safeBase), minStake, maxStake)
        val netProfit = when {
            actualProfit != null && actualProfit.isFinite() && actualProfit > 0.0 -> actualProfit
            else -> safePrev * (targetMultiplier.coerceAtLeast(1.01) - 1.0)
        }
        val newDeficit = roundCurrency((currentDeficit - netProfit).coerceAtLeast(0.0))
        val cleared = newDeficit <= 0.01
        val nextStake = if (cleared) {
            safeBase
        } else {
            // Keep recovery stake until deficit is fully cleared
            clampStake(safePrev, minStake, maxStake)
        }
        return StakeProgressionResult(
            nextStake = nextStake,
            consecutiveLosses = 0,
            shouldStop = false,
            recoveryDeficit = if (cleared) 0.0 else newDeficit
        )
    }

    fun onLoss(
        previousStake: Double,
        baseStake: Double,
        mode: AfterLossMode = AfterLossMode.DOUBLE,
        addAmount: Double = 10.0,
        previousConsecutiveLosses: Int = 0,
        stopAfterLosses: Int = 3,
        currentDeficit: Double = 0.0,
        minStake: Double = 0.0,
        maxStake: Double = 0.0
    ): StakeProgressionResult {
        val safeBase = clampStake(baseStake, minStake, maxStake)
        val safePrev = clampStake(previousStake.coerceAtLeast(safeBase), minStake, maxStake)
        val newLossStreak = previousConsecutiveLosses + 1
        val newDeficit = roundCurrency(currentDeficit + safePrev)

        if (stopAfterLosses > 0 && newLossStreak >= stopAfterLosses) {
            return StakeProgressionResult(
                nextStake = safeBase,
                consecutiveLosses = 0,
                shouldStop = true,
                stopReason = "Stopped: $newLossStreak losses in a row",
                recoveryDeficit = 0.0
            )
        }

        val formulaMultiplier = Math.pow(2.0, newLossStreak.toDouble())
        val formulaDoubleStake = safeBase * formulaMultiplier

        val computed = when (mode) {
            AfterLossMode.DOUBLE -> maxOf(safePrev * 2.0, formulaDoubleStake)
            AfterLossMode.ADD -> maxOf(safePrev + addAmount.coerceAtLeast(0.0), safeBase + (newLossStreak * addAmount.coerceAtLeast(0.0)))
            AfterLossMode.KEEP -> safeBase
        }

        return StakeProgressionResult(
            nextStake = clampStake(computed, minStake, maxStake),
            consecutiveLosses = newLossStreak,
            shouldStop = false,
            recoveryDeficit = newDeficit
        )
    }

    fun calculatePercentageBaseStake(balance: Double, percentage: Double): Double {
        if (!balance.isFinite() || balance <= 0.0 || !percentage.isFinite() || percentage <= 0.0) {
            return 0.0
        }
        return roundCurrency(balance * (percentage / 100.0))
    }

    fun computeGrowthPercentage(currentBalance: Double, referenceBalance: Double): Double {
        if (!currentBalance.isFinite() || !referenceBalance.isFinite() || referenceBalance <= 0.0) {
            return 0.0
        }
        if (currentBalance <= referenceBalance) return 0.0
        return ((currentBalance - referenceBalance) / referenceBalance) * 100.0
    }

    fun computeDropPercentage(currentBalance: Double, referenceBalance: Double): Double {
        if (!currentBalance.isFinite() || !referenceBalance.isFinite() || referenceBalance <= 0.0) {
            return 0.0
        }
        if (currentBalance >= referenceBalance) return 0.0
        return ((referenceBalance - currentBalance) / referenceBalance) * 100.0
    }

    fun applyDownwardStakeProtection(
        calculatedStake: Double,
        currentBaseStake: Double,
        minPermittedBaseStake: Double = 1.0,
        gameMinStake: Double = 0.0,
        gameMaxStake: Double = 0.0
    ): Double {
        val safeMinPermitted = if (minPermittedBaseStake.isFinite() && minPermittedBaseStake > 0.0) {
            roundCurrency(minPermittedBaseStake)
        } else {
            1.0
        }
        val flooredCalculated = calculatedStake.coerceAtLeast(safeMinPermitted)
        val cappedDownward = if (currentBaseStake.isFinite() && currentBaseStake > 0.0 && flooredCalculated < currentBaseStake) {
            maxOf(flooredCalculated, roundCurrency(currentBaseStake - 1.0)).coerceAtLeast(safeMinPermitted)
        } else {
            flooredCalculated
        }
        return clampStake(cappedDownward, gameMinStake, gameMaxStake)
    }

    fun clampStake(value: Double, minStake: Double = 0.0, maxStake: Double = 0.0): Double {
        var result = roundCurrency(value.coerceAtLeast(0.01))
        if (minStake > 0.0) {
            result = result.coerceAtLeast(roundCurrency(minStake.coerceAtLeast(0.01)))
        }
        if (maxStake > 0.0) {
            result = result.coerceAtMost(roundCurrency(maxStake.coerceAtLeast(0.01)))
        }
        return roundCurrency(result)
    }

    fun formatStake(value: Double): String = String.format(java.util.Locale.US, "%.2f", roundCurrency(value))

    fun roundCurrency(value: Double): Double = (value * 100.0).roundToLong() / 100.0
}
