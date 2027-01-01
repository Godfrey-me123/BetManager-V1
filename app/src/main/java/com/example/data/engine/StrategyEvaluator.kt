package com.example.data.engine

import com.example.data.model.BettingMode
import com.example.data.model.ColorClassifier
import com.example.data.model.ColorMatchDirection
import com.example.data.model.ContinuousRecoveryTargets
import com.example.data.model.CrashColorCategory
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.MultiplierRuleSubtype
import com.example.data.model.PatternCondition
import com.example.data.model.PatternLogicOperator
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyGroup
import com.example.data.model.StrategyMode
import com.example.data.model.StrategyRule
import com.example.data.model.StrategyRuleType
import java.util.Locale
import kotlin.math.abs

data class StrategyDecision(
    val shouldBet: Boolean,
    val triggeredRuleName: String?,
    val reason: String,
    val strategyDbId: Long? = null,
    val canonicalStrategyId: String? = null,
    val isContinuousRecovery: Boolean = false
)

enum class PatternSignalStage {
    NONE,
    PRE_SIGNAL,   // 1 multiplier before final trigger (approaching)
    HIGH_SIGNAL   // Pattern met! Exactly time to bet!
}

data class PatternProgress(
    val ruleName: String = "",
    val ruleType: StrategyRuleType = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
    val matchedCount: Int = 0,
    val requiredCount: Int = 0,
    val isMatched: Boolean = false,
    val isConsumed: Boolean = false,
    val signalStage: PatternSignalStage = PatternSignalStage.NONE,
    val progressPercent: Float = 0f,
    val conditionDescription: String = "",
    val statusText: String = "No data",
    val triggerSignature: String = "",
    val matchingMultipliers: List<Double> = emptyList(),
    val strategyDbId: Long? = null,
    val canonicalStrategyId: String? = null
)

data class StrategyEvaluationResult(
    val decision: StrategyDecision,
    val primaryProgress: PatternProgress,
    val allRulesProgress: List<PatternProgress> = emptyList()
)

data class LiveCrashSample(
    val orderIndex: Long,
    val multiplier: Double,
    val timestampMs: Long,
    val gameId: String = "unknown",
    val detectedColorHex: String = "",
    val colorCategory: CrashColorCategory = CrashColorCategory.Other,
    val isPixelColorVerified: Boolean = false,
    val roundId: String = "M-$orderIndex",
    val dedupKey: String = "M-$orderIndex"
)

data class UnifiedStrategyEvaluationResult(
    val decision: StrategyDecision,
    val primaryProgress: PatternProgress,
    val winningCustomStrategy: CustomPatternStrategy? = null,
    val allProgress: List<PatternProgress> = emptyList()
)

object StrategyEvaluator {

    fun evaluate(
        config: StrategyConfig,
        rules: List<StrategyRule>,
        recentRoundsNewestFirst: List<RoundRecord>,
        nowMs: Long = System.currentTimeMillis()
    ): StrategyDecision {
        return evaluateWithProgress(
            config = config,
            rules = rules,
            recentRoundsNewestFirst = recentRoundsNewestFirst,
            consumedSignatures = emptySet(),
            nowMs = nowMs
        ).decision
    }

    fun evaluateFromMultipliers(
        config: StrategyConfig,
        rules: List<StrategyRule>,
        multipliersNewestFirst: List<Double>,
        consumedSignatures: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        latestOrderIndex: Long = (multipliersNewestFirst.size - 1).coerceAtLeast(0).toLong()
    ): StrategyEvaluationResult {
        val syntheticRecords = multipliersNewestFirst.mapIndexed { idx, m ->
            val orderFromStart = (latestOrderIndex - idx).coerceAtLeast(0L)
            RoundRecord(
                roundId = "M-$orderFromStart",
                timestampMs = nowMs - (idx * 5000L),
                crashMultiplier = m
            )
        }
        return evaluateWithProgress(
            config = config,
            rules = rules,
            recentRoundsNewestFirst = syntheticRecords,
            consumedSignatures = consumedSignatures,
            nowMs = nowMs
        )
    }

    fun evaluateWithProgress(
        config: StrategyConfig,
        rules: List<StrategyRule>,
        recentRoundsNewestFirst: List<RoundRecord>,
        consumedSignatures: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): StrategyEvaluationResult {
        if (config.bettingMode == BettingMode.BET_EVERY_ROUND) {
            val decision = StrategyDecision(
                shouldBet = true,
                triggeredRuleName = "Bet Every Round",
                reason = "Bet every round mode active"
            )
            val progress = PatternProgress(
                ruleName = "Bet Every Round",
                ruleType = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                matchedCount = 1,
                requiredCount = 1,
                isMatched = true,
                signalStage = PatternSignalStage.HIGH_SIGNAL,
                progressPercent = 1.0f,
                conditionDescription = "Always bet every round",
                statusText = "Bet Every Round active (pattern rules bypassed)"
            )
            return StrategyEvaluationResult(decision, progress, listOf(progress))
        }

        val enabledRules = rules.filter { it.enabled }.sortedBy { it.priority }
        if (enabledRules.isEmpty()) {
            val decision = StrategyDecision(
                shouldBet = false,
                triggeredRuleName = null,
                reason = "No strategy rules enabled"
            )
            val progress = PatternProgress(
                ruleName = "No active rule",
                ruleType = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                matchedCount = 0,
                requiredCount = 0,
                isMatched = false,
                signalStage = PatternSignalStage.NONE,
                progressPercent = 0f,
                conditionDescription = "Enable a rule in Strategy tab",
                statusText = "No strategy rules enabled"
            )
            return StrategyEvaluationResult(decision, progress, emptyList())
        }

        val progressList = enabledRules.map { rule ->
            computeRuleProgress(rule, recentRoundsNewestFirst, consumedSignatures, nowMs)
        }

        // Check if any rule triggered and is ready to bet (isMatched && !isConsumed && !inCooldown)
        for (progress in progressList) {
            if (progress.isMatched && !progress.isConsumed) {
                val decision = StrategyDecision(
                    shouldBet = true,
                    triggeredRuleName = progress.ruleName,
                    reason = progress.statusText,
                    strategyDbId = progress.strategyDbId,
                    canonicalStrategyId = progress.canonicalStrategyId
                )
                return StrategyEvaluationResult(decision, progress, progressList)
            }
        }

        // Check if any rule is approaching (PRE_SIGNAL)
        val preSignalRule = progressList.firstOrNull { it.signalStage == PatternSignalStage.PRE_SIGNAL }
        if (preSignalRule != null) {
            val decision = StrategyDecision(
                shouldBet = false,
                triggeredRuleName = preSignalRule.ruleName,
                reason = preSignalRule.statusText,
                strategyDbId = preSignalRule.strategyDbId,
                canonicalStrategyId = preSignalRule.canonicalStrategyId
            )
            return StrategyEvaluationResult(decision, preSignalRule, progressList)
        }

        // No rule triggered or approaching: pick the primary rule with the highest progress
        val primary = progressList.maxWithOrNull(
            compareBy<PatternProgress>(
                { if (it.isMatched && it.isConsumed) 0 else 1 },
                { it.progressPercent },
                { it.matchedCount }
            )
        ) ?: progressList.first()

        val decision = StrategyDecision(
            shouldBet = false,
            triggeredRuleName = null,
            reason = primary.statusText
        )
        return StrategyEvaluationResult(decision, primary, progressList)
    }

    fun computeRuleProgress(
        rule: StrategyRule,
        recentRoundsNewestFirst: List<RoundRecord>,
        consumedSignatures: Set<String>,
        nowMs: Long
    ): PatternProgress {
        val inCooldown = rule.cooldownSeconds > 0 && rule.lastTriggeredAtMs > 0L &&
            ((nowMs - rule.lastTriggeredAtMs) / 1000L) < rule.cooldownSeconds
        val cooldownSec = if (inCooldown) {
            rule.cooldownSeconds - ((nowMs - rule.lastTriggeredAtMs) / 1000L)
        } else {
            0L
        }

        return when (rule.type) {
            StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS -> {
                val needed = rule.consecutiveCount
                if (needed <= 0) {
                    return PatternProgress(
                        ruleName = rule.name,
                        ruleType = rule.type,
                        matchedCount = 0,
                        requiredCount = 0,
                        isMatched = false,
                        signalStage = PatternSignalStage.NONE,
                        progressPercent = 0f,
                        conditionDescription = "Invalid count ($needed)",
                        statusText = "Invalid rule: consecutive count must be >= 1",
                        strategyDbId = rule.id,
                        canonicalStrategyId = rule.continuousRecoveryTargetId()
                    )
                }
                val lowStreak = recentRoundsNewestFirst.takeWhile { it.crashMultiplier < rule.thresholdMultiplier }
                val streakCount = lowStreak.size
                val matchedCount = streakCount.coerceAtMost(needed)
                val progressPercent = (matchedCount.toFloat() / needed.toFloat()).coerceIn(0f, 1f)
                val isMatched = streakCount >= needed
                val matching = lowStreak.take(needed).map { it.crashMultiplier }
                val triggerTail = lowStreak.firstOrNull()
                val triggerKey = triggerTail?.let { originKeyOf(it) } ?: ""
                val sig = "${rule.id}_low_${triggerKey}"
                val isConsumed = isMatched && (sig in consumedSignatures)

                val signalStage = when {
                    isMatched && !inCooldown && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                    !isMatched && needed >= 2 && matchedCount == needed - 1 -> PatternSignalStage.PRE_SIGNAL
                    else -> PatternSignalStage.NONE
                }

                val statusText = when {
                    inCooldown -> "Cooldown: ${cooldownSec}s remaining"
                    isConsumed -> "Pattern previously triggered ($streakCount/${needed} low) — waiting for streak reset (>= ${rule.thresholdMultiplier}x)"
                    isMatched -> "PATTERN MET: $needed consecutive low crashes (<${rule.thresholdMultiplier}x) — Bet Ready!"
                    signalStage == PatternSignalStage.PRE_SIGNAL ->
                        "PRE-SIGNAL: 1 crash away! ($matchedCount/$needed low <${rule.thresholdMultiplier}x) — Next crash may trigger bet"
                    streakCount == 0 && recentRoundsNewestFirst.isNotEmpty() ->
                        "Waiting: Last crash ${formatMult(recentRoundsNewestFirst.first().crashMultiplier)}x >= ${rule.thresholdMultiplier}x broke streak"
                    recentRoundsNewestFirst.isEmpty() -> "Waiting for game screen / first crash"
                    else -> "$matchedCount of $needed low crashes (<${rule.thresholdMultiplier}x) — need ${needed - matchedCount} more"
                }

                PatternProgress(
                    ruleName = rule.name,
                    ruleType = rule.type,
                    matchedCount = matchedCount,
                    requiredCount = needed,
                    isMatched = isMatched && !inCooldown,
                    isConsumed = isConsumed,
                    signalStage = signalStage,
                    progressPercent = progressPercent,
                    conditionDescription = "$needed consecutive crashes < ${rule.thresholdMultiplier}x",
                    statusText = statusText,
                    triggerSignature = sig,
                    matchingMultipliers = matching,
                    strategyDbId = rule.id,
                    canonicalStrategyId = rule.continuousRecoveryTargetId()
                )
            }

            StrategyRuleType.CONSECUTIVE_HIGH_MULTIPLIERS -> {
                val needed = rule.consecutiveCount
                if (needed <= 0) {
                    return PatternProgress(
                        ruleName = rule.name,
                        ruleType = rule.type,
                        matchedCount = 0,
                        requiredCount = 0,
                        isMatched = false,
                        signalStage = PatternSignalStage.NONE,
                        progressPercent = 0f,
                        conditionDescription = "Invalid count ($needed)",
                        statusText = "Invalid rule: consecutive count must be >= 1"
                    )
                }
                val highStreak = recentRoundsNewestFirst.takeWhile { it.crashMultiplier >= rule.thresholdMultiplier }
                val streakCount = highStreak.size
                val matchedCount = streakCount.coerceAtMost(needed)
                val progressPercent = (matchedCount.toFloat() / needed.toFloat()).coerceIn(0f, 1f)
                val isMatched = streakCount >= needed
                val matching = highStreak.take(needed).map { it.crashMultiplier }
                val triggerTail = highStreak.firstOrNull()
                val triggerKey = triggerTail?.let { originKeyOf(it) } ?: ""
                val sig = "${rule.id}_high_${triggerKey}"
                val isConsumed = isMatched && (sig in consumedSignatures)

                val signalStage = when {
                    isMatched && !inCooldown && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                    !isMatched && needed >= 2 && matchedCount == needed - 1 -> PatternSignalStage.PRE_SIGNAL
                    else -> PatternSignalStage.NONE
                }

                val statusText = when {
                    inCooldown -> "Cooldown: ${cooldownSec}s remaining"
                    isConsumed -> "Pattern previously triggered — waiting for streak reset (< ${rule.thresholdMultiplier}x)"
                    isMatched -> "PATTERN MET: $needed consecutive high crashes (>=${rule.thresholdMultiplier}x) — Bet Ready!"
                    signalStage == PatternSignalStage.PRE_SIGNAL ->
                        "PRE-SIGNAL: 1 crash away! ($matchedCount/$needed high >=${rule.thresholdMultiplier}x) — Next crash may trigger bet"
                    streakCount == 0 && recentRoundsNewestFirst.isNotEmpty() ->
                        "Waiting: Last crash ${formatMult(recentRoundsNewestFirst.first().crashMultiplier)}x < ${rule.thresholdMultiplier}x broke streak"
                    recentRoundsNewestFirst.isEmpty() -> "Waiting for game screen / first crash"
                    else -> "$matchedCount of $needed high crashes (>=${rule.thresholdMultiplier}x) — need ${needed - matchedCount} more"
                }

                PatternProgress(
                    ruleName = rule.name,
                    ruleType = rule.type,
                    matchedCount = matchedCount,
                    requiredCount = needed,
                    isMatched = isMatched && !inCooldown,
                    isConsumed = isConsumed,
                    signalStage = signalStage,
                    progressPercent = progressPercent,
                    conditionDescription = "$needed consecutive crashes >= ${rule.thresholdMultiplier}x",
                    statusText = statusText,
                    triggerSignature = sig,
                    matchingMultipliers = matching,
                    strategyDbId = rule.id,
                    canonicalStrategyId = rule.continuousRecoveryTargetId()
                )
            }

            StrategyRuleType.COLOR_TIER_STREAK -> {
                val needed = rule.consecutiveCount
                if (needed <= 0) {
                    return PatternProgress(
                        ruleName = rule.name,
                        ruleType = rule.type,
                        matchedCount = 0,
                        requiredCount = 0,
                        isMatched = false,
                        signalStage = PatternSignalStage.NONE,
                        progressPercent = 0f,
                        conditionDescription = "Invalid count ($needed)",
                        statusText = "Invalid rule: consecutive count must be >= 1"
                    )
                }
                val targetTier = rule.colorTier.uppercase()
                val tierStreak = recentRoundsNewestFirst.takeWhile { colorTierOf(it.crashMultiplier) == targetTier }
                val streakCount = tierStreak.size
                val matchedCount = streakCount.coerceAtMost(needed)
                val progressPercent = (matchedCount.toFloat() / needed.toFloat()).coerceIn(0f, 1f)
                val isMatched = streakCount >= needed
                val matching = tierStreak.take(needed).map { it.crashMultiplier }
                val triggerTail = tierStreak.firstOrNull()
                val triggerKey = triggerTail?.let { originKeyOf(it) } ?: ""
                val sig = "${rule.id}_tier_${targetTier}_${triggerKey}"
                val isConsumed = isMatched && (sig in consumedSignatures)

                val signalStage = when {
                    isMatched && !inCooldown && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                    !isMatched && needed >= 2 && matchedCount == needed - 1 -> PatternSignalStage.PRE_SIGNAL
                    else -> PatternSignalStage.NONE
                }

                val statusText = when {
                    inCooldown -> "Cooldown: ${cooldownSec}s remaining"
                    isConsumed -> "Pattern previously triggered — waiting for $targetTier streak to reset"
                    isMatched -> "PATTERN MET: $needed consecutive $targetTier rounds — Bet Ready!"
                    signalStage == PatternSignalStage.PRE_SIGNAL ->
                        "PRE-SIGNAL: 1 crash away! ($matchedCount/$needed $targetTier rounds) — Next crash may trigger bet"
                    streakCount == 0 && recentRoundsNewestFirst.isNotEmpty() ->
                        "Waiting: Last crash ${formatMult(recentRoundsNewestFirst.first().crashMultiplier)}x (${colorTierOf(recentRoundsNewestFirst.first().crashMultiplier)}) not $targetTier"
                    recentRoundsNewestFirst.isEmpty() -> "Waiting for game screen / first crash"
                    else -> "$matchedCount of $needed $targetTier rounds — need ${needed - matchedCount} more"
                }

                PatternProgress(
                    ruleName = rule.name,
                    ruleType = rule.type,
                    matchedCount = matchedCount,
                    requiredCount = needed,
                    isMatched = isMatched && !inCooldown,
                    isConsumed = isConsumed,
                    signalStage = signalStage,
                    progressPercent = progressPercent,
                    conditionDescription = "$needed consecutive $targetTier rounds",
                    statusText = statusText,
                    triggerSignature = sig,
                    matchingMultipliers = matching,
                    strategyDbId = rule.id,
                    canonicalStrategyId = rule.continuousRecoveryTargetId()
                )
            }

            StrategyRuleType.CUSTOM_PATTERN -> {
                val tokens = rule.customPattern
                    .split(',', ';', ' ')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val needed = tokens.size.coerceAtLeast(1)
                val offset = rule.waitRoundsAfterTrigger.coerceAtLeast(0)

                if (tokens.isEmpty()) {
                    return PatternProgress(
                        ruleName = rule.name,
                        ruleType = rule.type,
                        conditionDescription = "Empty pattern",
                        statusText = "Custom pattern is empty"
                    )
                }

                val availableRounds = recentRoundsNewestFirst.drop(offset)
                if (availableRounds.size < needed) {
                    val availableCount = availableRounds.size
                    val isPre = needed >= 2 && availableCount == needed - 1
                    return PatternProgress(
                        ruleName = rule.name,
                        ruleType = rule.type,
                        matchedCount = availableCount,
                        requiredCount = needed,
                        signalStage = if (isPre) PatternSignalStage.PRE_SIGNAL else PatternSignalStage.NONE,
                        conditionDescription = "Pattern [${tokens.joinToString(",")}]",
                        statusText = "Need $needed rounds for pattern (have $availableCount)",
                        strategyDbId = rule.id,
                        canonicalStrategyId = rule.continuousRecoveryTargetId()
                    )
                }

                val slice = availableRounds.take(needed).reversed()
                var matchCount = 0
                for (i in tokens.indices) {
                    if (matchesPatternToken(tokens[i], slice[i].crashMultiplier)) {
                        matchCount++
                    } else {
                        break
                    }
                }

                val allMatched = tokens.zip(slice).all { (tok, rec) -> matchesPatternToken(tok, rec.crashMultiplier) }
                val matching = slice.map { it.crashMultiplier }
                val triggerTail = slice.lastOrNull()
                val triggerTailKey = triggerTail?.let { originKeyOf(it) } ?: ""
                val sig = "${rule.id}_custom_${tokens.joinToString(",")}_${triggerTailKey}"
                val isConsumed = allMatched && (sig in consumedSignatures)

                val signalStage = when {
                    allMatched && !inCooldown && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                    !allMatched && needed >= 2 && matchCount == needed - 1 -> PatternSignalStage.PRE_SIGNAL
                    else -> PatternSignalStage.NONE
                }

                val statusText = when {
                    inCooldown -> "Cooldown: ${cooldownSec}s remaining"
                    isConsumed -> "Pattern [${tokens.joinToString(",")}] already triggered — waiting for new crash"
                    allMatched -> "PATTERN MET: Pattern [${tokens.joinToString(",")}] matched — Bet Ready!"
                    signalStage == PatternSignalStage.PRE_SIGNAL ->
                        "PRE-SIGNAL: 1 crash away! Pattern [${tokens.joinToString(",")}] ($matchCount/$needed matched)"
                    else -> "Pattern [${tokens.joinToString(",")}] not met ($matchCount/$needed matched)"
                }

                PatternProgress(
                    ruleName = rule.name,
                    ruleType = rule.type,
                    matchedCount = if (allMatched) needed else matchCount,
                    requiredCount = needed,
                    isMatched = allMatched && !inCooldown,
                    isConsumed = isConsumed,
                    signalStage = signalStage,
                    progressPercent = (matchCount.toFloat() / needed.toFloat()).coerceIn(0f, 1f),
                    conditionDescription = "Pattern [${tokens.joinToString(",")}]",
                    statusText = statusText,
                    triggerSignature = sig,
                    matchingMultipliers = matching,
                    strategyDbId = rule.id,
                    canonicalStrategyId = rule.continuousRecoveryTargetId()
                )
            }

            StrategyRuleType.MULTIPLIER_THRESHOLD -> {
                val latest = recentRoundsNewestFirst.firstOrNull()
                val isMatched = latest != null && latest.crashMultiplier < rule.thresholdMultiplier
                val sig = if (latest != null) "thresh_${rule.id}_${latest.roundId}_${formatMult(latest.crashMultiplier)}" else ""
                val isConsumed = isMatched && (sig in consumedSignatures)

                val signalStage = when {
                    isMatched && !inCooldown && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                    else -> PatternSignalStage.NONE
                }

                val statusText = when {
                    inCooldown -> "Cooldown: ${cooldownSec}s remaining"
                    latest == null -> "No recent crash observed"
                    isConsumed -> "Triggered on crash ${formatMult(latest.crashMultiplier)}x — waiting for next crash"
                    isMatched -> "PATTERN MET: Last crash ${formatMult(latest.crashMultiplier)}x < ${rule.thresholdMultiplier}x"
                    else -> "Last crash ${formatMult(latest.crashMultiplier)}x >= ${rule.thresholdMultiplier}x"
                }

                PatternProgress(
                    ruleName = rule.name,
                    ruleType = rule.type,
                    matchedCount = if (isMatched) 1 else 0,
                    requiredCount = 1,
                    isMatched = isMatched && !inCooldown,
                    isConsumed = isConsumed,
                    signalStage = signalStage,
                    progressPercent = if (isMatched) 1f else 0f,
                    conditionDescription = "Last crash < ${rule.thresholdMultiplier}x",
                    statusText = statusText,
                    triggerSignature = sig,
                    matchingMultipliers = if (latest != null) listOf(latest.crashMultiplier) else emptyList(),
                    strategyDbId = rule.id,
                    canonicalStrategyId = rule.continuousRecoveryTargetId()
                )
            }

            StrategyRuleType.TIME_COOLDOWN -> {
                val wait = rule.waitRoundsAfterTrigger
                if (wait <= 0) {
                    return PatternProgress(
                        ruleName = rule.name,
                        ruleType = rule.type,
                        matchedCount = 0,
                        requiredCount = 0,
                        isMatched = false,
                        signalStage = PatternSignalStage.NONE,
                        progressPercent = 0f,
                        conditionDescription = "Invalid wait rounds ($wait)",
                        statusText = "Invalid rule: wait rounds must be >= 1"
                    )
                }
                val hasEnough = recentRoundsNewestFirst.size >= wait + 1
                val triggerRound = if (hasEnough) recentRoundsNewestFirst[wait] else null
                val isMatched = triggerRound != null && triggerRound.crashMultiplier >= rule.thresholdMultiplier
                val sig = if (triggerRound != null) "wait_${rule.id}_${triggerRound.roundId}_${triggerRound.crashMultiplier}" else ""
                val isConsumed = isMatched && (sig in consumedSignatures)

                val signalStage = when {
                    isMatched && !inCooldown && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                    !isMatched && wait >= 2 && recentRoundsNewestFirst.size == wait -> PatternSignalStage.PRE_SIGNAL
                    else -> PatternSignalStage.NONE
                }

                val statusText = when {
                    inCooldown -> "Cooldown: ${cooldownSec}s remaining"
                    !hasEnough -> "Need ${wait + 1} rounds for cooldown pattern"
                    isConsumed -> "Cooldown elapsed — waiting for new >=${rule.thresholdMultiplier}x crash"
                    isMatched -> "PATTERN MET: $wait rounds elapsed after >=${rule.thresholdMultiplier}x"
                    else -> "Waiting for >=${rule.thresholdMultiplier}x + $wait rounds"
                }

                PatternProgress(
                    ruleName = rule.name,
                    ruleType = rule.type,
                    matchedCount = if (isMatched) 1 else 0,
                    requiredCount = 1,
                    isMatched = isMatched && !inCooldown,
                    isConsumed = isConsumed,
                    signalStage = signalStage,
                    progressPercent = if (isMatched) 1f else 0f,
                    conditionDescription = "Wait $wait rounds after >=${rule.thresholdMultiplier}x",
                    statusText = statusText,
                    triggerSignature = sig,
                    matchingMultipliers = if (triggerRound != null) listOf(triggerRound.crashMultiplier) else emptyList(),
                    strategyDbId = rule.id,
                    canonicalStrategyId = rule.continuousRecoveryTargetId()
                )
            }
        }
    }

    private fun buildStreakSignature(
        ruleId: Long,
        kind: String,
        multipliers: List<Double>,
        recent: List<RoundRecord>
    ): String {
        val multStr = multipliers.joinToString(",") { formatMult(it) }
        val topId = recent.firstOrNull()?.roundId.orEmpty().ifBlank {
            recent.firstOrNull()?.let { "${it.crashMultiplier}_${it.timestampMs}" }.orEmpty()
        }
        return "${ruleId}_${kind}_${multStr}_${topId}"
    }

    private fun originKeyOf(record: RoundRecord): String =
        if (record.roundId.isNotBlank()) {
            "${record.roundId}_${formatMult(record.crashMultiplier)}"
        } else {
            "${record.timestampMs}_${formatMult(record.crashMultiplier)}"
        }

    private fun formatMult(v: Double): String = String.format(java.util.Locale.US, "%.2f", v)

    fun evaluateRule(
        rule: StrategyRule,
        recentRoundsNewestFirst: List<RoundRecord>,
        nowMs: Long = System.currentTimeMillis()
    ): StrategyDecision {
        val progress = computeRuleProgress(rule, recentRoundsNewestFirst, emptySet(), nowMs)
        return StrategyDecision(
            shouldBet = progress.isMatched && !progress.isConsumed,
            triggeredRuleName = if (progress.isMatched) rule.name else null,
            reason = progress.statusText,
            strategyDbId = rule.id,
            canonicalStrategyId = rule.continuousRecoveryTargetId()
        )
    }

    fun colorTierOf(multiplier: Double): String = when {
        multiplier < 2.0 -> "BLUE"
        multiplier < 10.0 -> "PURPLE"
        else -> "PINK"
    }

    fun matchesPatternToken(token: String, multiplier: Double): Boolean {
        var clean = token.trim().uppercase()
        if (clean.length > 1 && clean.endsWith("X")) {
            val withoutX = clean.dropLast(1).trimEnd()
            if (withoutX.any { it.isDigit() }) {
                clean = withoutX
            }
        }
        return when {
            clean == "B" || clean == "BLUE" || clean == "LOW" -> colorTierOf(multiplier) == "BLUE"
            clean == "P" || clean == "PURPLE" -> colorTierOf(multiplier) == "PURPLE"
            clean == "K" || clean == "PINK" -> colorTierOf(multiplier) == "PINK"
            clean == "HIGH" -> multiplier >= 2.0
            clean.startsWith(">=") -> clean.drop(2).trim().toDoubleOrNull()?.let { multiplier >= it } ?: false
            clean.startsWith("<=") -> clean.drop(2).trim().toDoubleOrNull()?.let { multiplier <= it } ?: false
            clean.startsWith(">") -> clean.drop(1).trim().toDoubleOrNull()?.let { multiplier > it } ?: false
            clean.startsWith("<") -> clean.drop(1).trim().toDoubleOrNull()?.let { multiplier < it } ?: false
            else -> clean.toDoubleOrNull()?.let { abs(multiplier - it) <= 0.05 } ?: false
        }
    }

    /**
     * Single source of truth for evaluating ALL strategies (BET_EVERY_ROUND, CustomPatternStrategy, and legacy StrategyRule)
     * against the live crash sample sequence. Guarantees:
     * decision.shouldBet == (primaryProgress.isMatched && !primaryProgress.isConsumed)
     */
    fun evaluateUnified(
        config: StrategyConfig,
        rules: List<StrategyRule>,
        customStrategies: List<CustomPatternStrategy>,
        liveSamplesNewestFirst: List<LiveCrashSample>,
        consumedSignatures: Set<String> = emptySet(),
        sessionGameId: String = "unknown",
        sessionGameTitle: String = "",
        nowMs: Long = System.currentTimeMillis(),
        timeMatchedSignatures: Map<Long, String> = emptyMap(),
        continuousRecoveryOwnerName: String? = null
    ): UnifiedStrategyEvaluationResult {
        if (config.bettingMode == BettingMode.BET_EVERY_ROUND) {
            val progress = PatternProgress(
                ruleName = "Bet Every Round",
                ruleType = StrategyRuleType.CONSECUTIVE_LOW_MULTIPLIERS,
                matchedCount = 1,
                requiredCount = 1,
                isMatched = true,
                isConsumed = false,
                signalStage = PatternSignalStage.HIGH_SIGNAL,
                progressPercent = 1.0f,
                conditionDescription = "Always bet every round",
                statusText = "Bet Every Round active (pattern rules bypassed)"
            )
            val decision = StrategyDecision(
                shouldBet = true,
                triggeredRuleName = progress.ruleName,
                reason = progress.statusText
            )
            return UnifiedStrategyEvaluationResult(
                decision = decision,
                primaryProgress = progress,
                winningCustomStrategy = null,
                allProgress = listOf(progress)
            )
        }

        val cleanGameId = sessionGameId.trim()
        val cleanGameTitle = sessionGameTitle.trim().ifBlank {
            cleanGameId.takeIf { it.isNotBlank() && !it.equals("unknown", true) } ?: "unknown"
        }
        val hasSpecificGame = cleanGameId.isNotBlank() &&
            !cleanGameId.equals("unknown", ignoreCase = true) &&
            !cleanGameId.equals("crash_game", ignoreCase = true)

        val hasValidUserCustom = customStrategies.any {
            !it.isDefaultPatternDefinition() &&
                com.example.data.model.StrategyRangeValidator.validate(it, emptyList()).isValid
        }
        val hasAnyUserRule = rules.isNotEmpty()
        val sortedEnabledCustom = if (hasValidUserCustom || hasAnyUserRule) {
            // User has created custom strategies or rules: defaults pause and yield exclusively to user rules.
            customStrategies.filter { it.isEnabled && !it.isDefaultPatternDefinition() }
        } else {
            // No valid user strategies or rules exist: built-in defaults actively trigger bets.
            customStrategies.filter { it.isEnabled }
        }.sortedWith(compareBy<CustomPatternStrategy>({ it.sortOrder }, { it.id }))
        val matchingCustom = sortedEnabledCustom.filter { strat ->
            strat.targetGameId.equals("ALL", ignoreCase = true) ||
                !hasSpecificGame ||
                strat.targetGameId.equals(cleanGameId, ignoreCase = true)
        }
        val wrongGameCustom = if (hasSpecificGame) {
            sortedEnabledCustom.filter { strat ->
                !strat.targetGameId.equals("ALL", ignoreCase = true) &&
                    !strat.targetGameId.equals(cleanGameId, ignoreCase = true)
            }
        } else {
            emptyList()
        }
        val enabledLegacy = rules.filter { it.enabled }.sortedBy { it.priority }

        if (matchingCustom.isEmpty() && enabledLegacy.isEmpty()) {
            if (wrongGameCustom.isNotEmpty()) {
                val firstWrong = wrongGameCustom.first()
                val msg = "wrong game (session=$cleanGameTitle)"
                val prog = PatternProgress(
                    ruleName = firstWrong.name,
                    matchedCount = 0,
                    requiredCount = 1,
                    isMatched = false,
                    isConsumed = false,
                    signalStage = PatternSignalStage.NONE,
                    progressPercent = 0f,
                    conditionDescription = firstWrong.summaryDescription(),
                    statusText = msg,
                    strategyDbId = firstWrong.id,
                    canonicalStrategyId = ContinuousRecoveryTargets.resolveId(firstWrong)
                )
                return UnifiedStrategyEvaluationResult(
                    decision = StrategyDecision(
                        shouldBet = false,
                        triggeredRuleName = null,
                        reason = msg
                    ),
                    primaryProgress = prog,
                    winningCustomStrategy = null,
                    allProgress = listOf(prog)
                )
            }
            val anyDisabledForGame = customStrategies.any {
                !it.isEnabled && (it.targetGameId.equals("ALL", true) || !hasSpecificGame || it.targetGameId.equals(cleanGameId, true))
            } || rules.any { !it.enabled }
            val msg = if (anyDisabledForGame) {
                "All configured strategies are OFF"
            } else {
                "No strategy configured — add one in Strategy tab"
            }
            val prog = PatternProgress(
                ruleName = if (anyDisabledForGame) "Strategies Off" else "No Strategies",
                matchedCount = 0,
                requiredCount = 1,
                isMatched = false,
                isConsumed = false,
                signalStage = PatternSignalStage.NONE,
                statusText = msg
            )
            return UnifiedStrategyEvaluationResult(
                decision = StrategyDecision(shouldBet = false, triggeredRuleName = null, reason = msg),
                primaryProgress = prog,
                winningCustomStrategy = null,
                allProgress = emptyList()
            )
        }

        val effectiveGameId = cleanGameId.ifBlank { "unknown" }
        val chronological = liveSamplesNewestFirst
            .asReversed()
            .let { ordered ->
                val seen = HashSet<String>(ordered.size)
                ordered.filter { sample ->
                    val key = sample.dedupKey.trim()
                    key.isEmpty() || seen.add(key)
                }
            }
        val evaluatedItems = mutableListOf<Pair<PatternProgress, CustomPatternStrategy?>>()

        for (strategy in matchingCustom) {
            val prog = evaluateCustomStrategyOnSamples(
                strategy = strategy,
                chronological = chronological,
                consumedSignatures = consumedSignatures,
                sessionGameId = effectiveGameId,
                nowMs = nowMs,
                timeMatchedSig = timeMatchedSignatures[strategy.id]
            )
            evaluatedItems.add(prog to strategy)
        }

        if (enabledLegacy.isNotEmpty()) {
            val roundsNewestFirst = liveSamplesNewestFirst.map { sample ->
                val uniqueId = sample.dedupKey.takeIf { it.isNotBlank() && it != sample.roundId } ?: sample.roundId
                RoundRecord(
                    roundId = uniqueId,
                    timestampMs = sample.timestampMs,
                    crashMultiplier = sample.multiplier
                )
            }
            for (rule in enabledLegacy) {
                val prog = computeRuleProgress(rule, roundsNewestFirst, consumedSignatures, nowMs)
                evaluatedItems.add(prog to null)
            }
        }

        val allProgress = evaluatedItems.map { it.first }
        val readyWinner = evaluatedItems.firstOrNull { (p, _) -> p.isMatched && !p.isConsumed }
        if (readyWinner != null) {
            val (winProgress, winCustom) = readyWinner
            val dec = StrategyDecision(
                shouldBet = true,
                triggeredRuleName = winProgress.ruleName,
                reason = winProgress.statusText,
                strategyDbId = winProgress.strategyDbId,
                canonicalStrategyId = winProgress.canonicalStrategyId
            )
            return UnifiedStrategyEvaluationResult(
                decision = dec,
                primaryProgress = winProgress,
                winningCustomStrategy = winCustom,
                allProgress = allProgress
            )
        }

        val preSignalWinner = evaluatedItems.firstOrNull { (p, _) -> p.signalStage == PatternSignalStage.PRE_SIGNAL }
        if (preSignalWinner != null) {
            val (preProgress, _) = preSignalWinner
            val dec = StrategyDecision(
                shouldBet = false,
                triggeredRuleName = preProgress.ruleName,
                reason = preProgress.statusText,
                strategyDbId = preProgress.strategyDbId,
                canonicalStrategyId = preProgress.canonicalStrategyId
            )
            return UnifiedStrategyEvaluationResult(
                decision = dec,
                primaryProgress = preProgress,
                winningCustomStrategy = null,
                allProgress = allProgress
            )
        }

        val primary = allProgress.maxWithOrNull(
            compareBy<PatternProgress>(
                { if (it.isMatched && it.isConsumed) 0 else 1 },
                { it.progressPercent },
                { it.matchedCount }
            )
        ) ?: allProgress.first()

        val idleReason = if (continuousRecoveryOwnerName != null) {
            "Recovery ready ($continuousRecoveryOwnerName) — ${primary.statusText}"
        } else {
            primary.statusText
        }
        return UnifiedStrategyEvaluationResult(
            decision = StrategyDecision(
                shouldBet = false,
                triggeredRuleName = null,
                reason = idleReason,
                strategyDbId = primary.strategyDbId,
                canonicalStrategyId = primary.canonicalStrategyId
            ),
            primaryProgress = primary,
            winningCustomStrategy = null,
            allProgress = allProgress
        )
    }

    private fun evaluateCustomStrategyOnSamples(
        strategy: CustomPatternStrategy,
        chronological: List<LiveCrashSample>,
        consumedSignatures: Set<String>,
        sessionGameId: String,
        nowMs: Long,
        timeMatchedSig: String?
    ): PatternProgress {
        val canonId = ContinuousRecoveryTargets.resolveId(strategy)

        if (!timeMatchedSig.isNullOrBlank()) {
            val isConsumed = timeMatchedSig in consumedSignatures
            val status = if (isConsumed) {
                "${strategy.name}: triggered — waiting for next window"
            } else {
                "PATTERN MET: ${strategy.name}"
            }
            return PatternProgress(
                ruleName = strategy.name,
                matchedCount = 1,
                requiredCount = 1,
                isMatched = true,
                isConsumed = isConsumed,
                signalStage = if (!isConsumed) PatternSignalStage.HIGH_SIGNAL else PatternSignalStage.NONE,
                progressPercent = 1.0f,
                conditionDescription = strategy.summaryDescription(),
                statusText = status,
                triggerSignature = timeMatchedSig,
                strategyDbId = strategy.id,
                canonicalStrategyId = canonId
            )
        }

        if (chronological.isEmpty()) {
            return PatternProgress(
                ruleName = strategy.name,
                matchedCount = 0,
                requiredCount = 1,
                isMatched = false,
                isConsumed = false,
                signalStage = PatternSignalStage.NONE,
                progressPercent = 0f,
                conditionDescription = strategy.summaryDescription(),
                statusText = "Waiting for qualifying live pattern",
                strategyDbId = strategy.id,
                canonicalStrategyId = canonId
            )
        }

        val latest = chronological.last()

        if (strategy.multiplierRuleSubtype == MultiplierRuleSubtype.ABOVE_THEN_BELOW) {
            val aboveN = strategy.aboveConsecutiveCount.coerceAtLeast(1)
            val belowM = strategy.belowConsecutiveCount.coerceAtLeast(1)
            val total = aboveN + belowM
            fun matchesAbove(m: Double): Boolean = if (strategy.inclusiveBounds) m >= strategy.aboveThresholdX else m > strategy.aboveThresholdX
            fun matchesBelow(m: Double): Boolean = if (strategy.inclusiveBounds) m <= strategy.belowThresholdY else m < strategy.belowThresholdY

            val exactWindow = if (chronological.size >= total) chronological.takeLast(total) else null
            val exactMatched = exactWindow != null &&
                exactWindow.take(aboveN).all { matchesAbove(it.multiplier) } &&
                exactWindow.takeLast(belowM).all { matchesBelow(it.multiplier) }

            val waitAnchor = exactWindow?.firstOrNull() ?: latest
            val sigAnchor = exactWindow?.lastOrNull() ?: latest
            val sig = "aboveBelow_${strategy.id}_${sessionGameId}_${sigAnchor.dedupKey}"
            val waitOk = strategy.waitingPeriodSeconds <= 0 ||
                (nowMs - waitAnchor.timestampMs) >= strategy.waitingPeriodSeconds * 1000L

            var matchedCount = if (exactMatched) total else 0
            if (!exactMatched) {
                for (bCount in (belowM - 1) downTo 0) {
                    val need = aboveN + bCount
                    if (chronological.size >= need) {
                        val sub = chronological.takeLast(need)
                        if (sub.take(aboveN).all { matchesAbove(it.multiplier) } &&
                            sub.takeLast(bCount).all { matchesBelow(it.multiplier) }
                        ) {
                            matchedCount = need
                            break
                        }
                    }
                }
                if (matchedCount == 0) {
                    val tailAbove = chronological.asReversed().takeWhile { matchesAbove(it.multiplier) }.size
                    matchedCount = tailAbove.coerceAtMost(aboveN)
                }
            }

            val isMatched = exactMatched && waitOk
            val isConsumed = isMatched && (sig in consumedSignatures)
            val stage = when {
                isMatched && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                !exactMatched && total >= 2 && matchedCount == total - 1 -> PatternSignalStage.PRE_SIGNAL
                else -> PatternSignalStage.NONE
            }
            val statusText = when {
                isConsumed -> "${strategy.name}: triggered — waiting for pattern reset"
                isMatched -> "PATTERN MET: ${strategy.name}"
                stage == PatternSignalStage.PRE_SIGNAL -> "PRE-SIGNAL: ${strategy.name} ($matchedCount/$total)"
                else -> "${strategy.name}: $matchedCount/$total (${strategy.summaryDescription()})"
            }
            return PatternProgress(
                ruleName = strategy.name,
                matchedCount = matchedCount,
                requiredCount = total,
                isMatched = isMatched,
                isConsumed = isConsumed,
                signalStage = stage,
                progressPercent = (matchedCount.toFloat() / total.toFloat()).coerceIn(0f, 1f),
                conditionDescription = strategy.summaryDescription(),
                statusText = statusText,
                triggerSignature = sig,
                matchingMultipliers = exactWindow?.map { it.multiplier } ?: emptyList(),
                strategyDbId = strategy.id,
                canonicalStrategyId = canonId
            )
        }

        return when (strategy.strategyMode) {
            StrategyMode.STRATEGY_A_CONSECUTIVE_LOWS -> {
                val conds = strategy.getConditions()
                val single = conds.singleOrNull()
                if (single != null && single.sequenceMultipliers.isEmpty()) {
                    val req = single.consecutiveRounds
                    if (req <= 0) {
                        return PatternProgress(
                            ruleName = strategy.name,
                            conditionDescription = strategy.summaryDescription(),
                            statusText = "Invalid rule: consecutive count must be >= 1",
                            strategyDbId = strategy.id,
                            canonicalStrategyId = canonId
                        )
                    }
                    val cutoff = if (single.timeWindowMinutes != null && single.timeWindowMinutes > 0) {
                        nowMs - single.timeWindowMinutes * 60_000L
                    } else 0L
                    val scoped = if (cutoff > 0L) chronological.filter { it.timestampMs >= cutoff } else chronological
                    var streak = 0
                    var startSample: LiveCrashSample? = null
                    for (s in scoped) {
                        if (single.comparator.matches(s.multiplier, single.threshold, single.upperThreshold)) {
                            if (streak == 0) startSample = s
                            streak++
                        } else {
                            streak = 0
                            startSample = null
                        }
                    }
                    val waitAnchor = if (req == 1) latest else (startSample ?: latest)
                    val waitOk = strategy.waitingPeriodSeconds <= 0 ||
                        (nowMs - waitAnchor.timestampMs) >= strategy.waitingPeriodSeconds * 1000L
                    val reached = streak >= req && waitOk
                    val matchedCount = streak.coerceAtMost(req)
                    val sig = "stratA_${strategy.id}_${sessionGameId}_${latest.dedupKey}"
                    val isConsumed = reached && (sig in consumedSignatures)
                    val stage = when {
                        reached && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                        streak < req && req >= 2 && streak == req - 1 -> PatternSignalStage.PRE_SIGNAL
                        else -> PatternSignalStage.NONE
                    }
                    val statusText = when {
                        isConsumed -> "${strategy.name}: triggered ($matchedCount/$req) — waiting for reset"
                        reached -> "PATTERN MET: ${strategy.name}"
                        stage == PatternSignalStage.PRE_SIGNAL -> "PRE-SIGNAL: ${strategy.name} ($matchedCount/$req)"
                        else -> "${strategy.name}: $matchedCount/$req (${single.summaryText()})"
                    }
                    PatternProgress(
                        ruleName = strategy.name,
                        matchedCount = matchedCount,
                        requiredCount = req,
                        isMatched = reached,
                        isConsumed = isConsumed,
                        signalStage = stage,
                        progressPercent = (matchedCount.toFloat() / req.toFloat()).coerceIn(0f, 1f),
                        conditionDescription = single.summaryText(),
                        statusText = statusText,
                        triggerSignature = sig,
                        matchingMultipliers = if (streak > 0) scoped.takeLast(matchedCount).map { it.multiplier } else emptyList(),
                        strategyDbId = strategy.id,
                        canonicalStrategyId = canonId
                    )
                } else {
                    evaluateMultiConditionCustomStrategy(strategy, conds, chronological, consumedSignatures, nowMs, canonId)
                }
            }

            StrategyMode.STRATEGY_C_COLOR_PATTERNS -> {
                val seqValidation = strategy.validateColorSequence()
                if (!seqValidation.isValid) {
                    return PatternProgress(
                        ruleName = strategy.name,
                        conditionDescription = strategy.summaryDescription(),
                        statusText = "Invalid color pattern: ${seqValidation.errors.firstOrNull() ?: "check configuration"}",
                        strategyDbId = strategy.id,
                        canonicalStrategyId = canonId
                    )
                }
                val rawTargets = seqValidation.parsedColors
                val hexFilters = strategy.getCustomHexSequence()
                val targetColors: List<CrashColorCategory?> = if (rawTargets.isNotEmpty()) {
                    rawTargets
                } else {
                    hexFilters.map { hex ->
                        if (hex.equals("ANY", ignoreCase = true)) null else ColorClassifier.classifyHex(hex)
                    }
                }
                val req = targetColors.size
                val dir = strategy.colorMatchDirection
                fun sampleMatchesColor(sample: LiveCrashSample, idx: Int): Boolean {
                    val sampleCat = if (sample.colorCategory != CrashColorCategory.Other) {
                        sample.colorCategory
                    } else {
                        ColorClassifier.fallbackCategoryForMultiplier(sample.multiplier)
                    }
                    val catOk = targetColors[idx]?.let { sampleCat == it } ?: true
                    val expectedHex = hexFilters.getOrNull(idx)?.trim().orEmpty()
                    val hexOk = expectedHex.isBlank() ||
                        expectedHex.equals("ANY", ignoreCase = true) ||
                        (sample.isPixelColorVerified && sample.detectedColorHex.equals(expectedHex, ignoreCase = true))
                    return catOk && hexOk
                }
                fun sliceMatches(slice: List<LiveCrashSample>): Boolean =
                    slice.size == targetColors.size && slice.indices.all { sampleMatchesColor(slice[it], it) }

                val horizMatched: List<LiveCrashSample>? =
                    if ((dir == ColorMatchDirection.HORIZONTAL || dir == ColorMatchDirection.BOTH) &&
                        chronological.size >= req
                    ) {
                        val s = chronological.takeLast(req)
                        if (sliceMatches(s)) s else null
                    } else null

                val cols = strategy.gridColumnsForVertical.coerceIn(2, 12)
                val vertMatched: List<LiveCrashSample>? =
                    if ((dir == ColorMatchDirection.VERTICAL || dir == ColorMatchDirection.BOTH) &&
                        chronological.size >= ((req - 1) * cols + 1)
                    ) {
                        val s = (0 until req).map { idx ->
                            val offset = (req - 1 - idx) * cols
                            chronological[chronological.size - 1 - offset]
                        }
                        if (sliceMatches(s)) s else null
                    } else null

                val matchedSlice = horizMatched ?: vertMatched
                val anchor = matchedSlice?.firstOrNull() ?: latest
                val waitOk = strategy.waitingPeriodSeconds <= 0 ||
                    (nowMs - anchor.timestampMs) >= strategy.waitingPeriodSeconds * 1000L
                val isMatched = matchedSlice != null && waitOk
                val matchedCount = if (matchedSlice != null) {
                    req
                } else {
                    var bestPrefix = 0
                    for (k in (req - 1) downTo 1) {
                        if (chronological.size >= k) {
                            val prefixSlice = chronological.takeLast(k)
                            if ((0 until k).all { idx -> sampleMatchesColor(prefixSlice[idx], idx) }) {
                                bestPrefix = k
                                break
                            }
                        }
                    }
                    bestPrefix
                }
                val sig = "stratC_${strategy.id}_${sessionGameId}_${anchor.dedupKey}_${latest.dedupKey}"
                val isConsumed = isMatched && (sig in consumedSignatures)
                val stage = when {
                    isMatched && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
                    matchedSlice == null && req >= 2 && matchedCount == req - 1 -> PatternSignalStage.PRE_SIGNAL
                    else -> PatternSignalStage.NONE
                }
                val statusText = when {
                    isConsumed -> "${strategy.name}: triggered — waiting for next crash"
                    isMatched -> "PATTERN MET: ${strategy.name}"
                    stage == PatternSignalStage.PRE_SIGNAL -> "PRE-SIGNAL: ${strategy.name} ($matchedCount/$req)"
                    else -> "${strategy.name}: $matchedCount/$req (${strategy.summaryDescription()})"
                }
                PatternProgress(
                    ruleName = strategy.name,
                    matchedCount = matchedCount,
                    requiredCount = req,
                    isMatched = isMatched,
                    isConsumed = isConsumed,
                    signalStage = stage,
                    progressPercent = (matchedCount.toFloat() / req.toFloat()).coerceIn(0f, 1f),
                    conditionDescription = strategy.summaryDescription(),
                    statusText = statusText,
                    triggerSignature = sig,
                    matchingMultipliers = matchedSlice?.map { it.multiplier } ?: emptyList(),
                    strategyDbId = strategy.id,
                    canonicalStrategyId = canonId
                )
            }

            StrategyMode.STRATEGY_B_BIG_INTERVALS -> {
                val bigTh = strategy.bigMultiplierThreshold.takeIf { it >= 1.0 }
                    ?: strategy.getConditions().firstOrNull()?.threshold
                    ?: 10.0
                val bigs = chronological.filter { it.multiplier >= bigTh }
                if (strategy.postBigWaitMinutes > 0 && bigs.isNotEmpty()) {
                    val lastBig = bigs.last()
                    val elapsedMs = (nowMs - lastBig.timestampMs).coerceAtLeast(0L)
                    val waitTargetMs = strategy.postBigWaitMinutes * 60_000L
                    val minOcc = strategy.requiredOccurrencesPerHour.coerceAtLeast(1)
                    val periodCutoff = nowMs - (strategy.analysisWindowMinutes.coerceAtLeast(5) * 60_000L)
                    val bigsInPeriod = bigs.count { it.timestampMs >= periodCutoff }
                    val matched = elapsedMs >= waitTargetMs && bigsInPeriod >= minOcc
                    val sig = "timeWait_${strategy.id}_${sessionGameId}_${lastBig.dedupKey}_${strategy.postBigWaitMinutes}m"
                    val isConsumed = matched && (sig in consumedSignatures)
                    val pct = (elapsedMs.toFloat() / waitTargetMs.toFloat()).coerceIn(0f, 1f)
                    return PatternProgress(
                        ruleName = strategy.name,
                        matchedCount = if (matched) 1 else 0,
                        requiredCount = 1,
                        isMatched = matched,
                        isConsumed = isConsumed,
                        signalStage = if (matched && !isConsumed) PatternSignalStage.HIGH_SIGNAL else PatternSignalStage.NONE,
                        progressPercent = pct,
                        conditionDescription = strategy.summaryDescription(),
                        statusText = if (matched && !isConsumed) "PATTERN MET: ${strategy.name}" else "${strategy.name}: waiting (${(elapsedMs / 60_000.0).let { String.format(Locale.US, "%.1f", it) }}/${strategy.postBigWaitMinutes}m)",
                        triggerSignature = sig,
                        matchingMultipliers = listOf(lastBig.multiplier),
                        strategyDbId = strategy.id,
                        canonicalStrategyId = canonId
                    )
                }
                val gapMatched = if (bigs.size >= 2 && latest.multiplier >= bigTh) {
                    val prevBig = bigs[bigs.size - 2]
                    val currBig = bigs.last()
                    val gapMin = (currBig.timestampMs - prevBig.timestampMs).coerceAtLeast(0L) / 60_000.0
                    gapMin in strategy.minIntervalMinutes.toDouble()..strategy.maxIntervalMinutes.toDouble()
                } else {
                    false
                }
                val sig = if (gapMatched && bigs.isNotEmpty()) {
                    "stratB_${strategy.id}_${sessionGameId}_${bigs.last().dedupKey}"
                } else {
                    ""
                }
                val isConsumed = gapMatched && (sig in consumedSignatures)
                PatternProgress(
                    ruleName = strategy.name,
                    matchedCount = if (gapMatched) 1 else 0,
                    requiredCount = 1,
                    isMatched = gapMatched,
                    isConsumed = isConsumed,
                    signalStage = if (gapMatched && !isConsumed) PatternSignalStage.HIGH_SIGNAL else PatternSignalStage.NONE,
                    progressPercent = if (gapMatched) 1f else 0f,
                    conditionDescription = strategy.summaryDescription(),
                    statusText = if (gapMatched && !isConsumed) "PATTERN MET: ${strategy.name}" else "${strategy.name}: ${strategy.summaryDescription()}",
                    triggerSignature = sig,
                    matchingMultipliers = if (gapMatched) listOf(latest.multiplier) else emptyList(),
                    strategyDbId = strategy.id,
                    canonicalStrategyId = canonId
                )
            }

            StrategyMode.CUSTOM_CONDITION -> {
                evaluateMultiConditionCustomStrategy(
                    strategy = strategy,
                    conds = strategy.getConditions(),
                    chronological = chronological,
                    consumedSignatures = consumedSignatures,
                    nowMs = nowMs,
                    canonId = canonId
                )
            }
        }
    }

    private data class ConditionEvalResult(
        val matchedCount: Int,
        val requiredCount: Int,
        val isReached: Boolean,
        val isApproaching: Boolean,
        val anchorKey: String?,
        val anchorTimestampMs: Long
    )

    private fun evaluateConditionOnSamples(
        cond: PatternCondition,
        chronological: List<LiveCrashSample>,
        nowMs: Long
    ): ConditionEvalResult {
        val scoped = if (cond.timeWindowMinutes != null && cond.timeWindowMinutes > 0) {
            val cutoff = nowMs - (cond.timeWindowMinutes * 60_000L)
            chronological.filter { it.timestampMs >= cutoff }
        } else {
            chronological
        }

        if (cond.sequenceMultipliers.isNotEmpty()) {
            val seq = cond.sequenceMultipliers
            val req = seq.size
            if (scoped.isEmpty()) {
                return ConditionEvalResult(0, req, false, false, null, 0L)
            }
            var tailMatch = 0
            var startKey: String? = null
            var startTs = 0L
            for (startIdx in scoped.indices) {
                var matched = 0
                for (offset in seq.indices) {
                    val recIdx = startIdx + offset
                    if (recIdx >= scoped.size) break
                    if (abs(scoped[recIdx].multiplier - seq[offset]) <= 0.01) matched++ else break
                }
                if (startIdx + matched == scoped.size && matched > 0) {
                    tailMatch = matched
                    startKey = scoped[startIdx].dedupKey
                    startTs = scoped[startIdx].timestampMs
                    break
                }
            }
            val reached = tailMatch >= req
            val approaching = !reached && req >= 2 && tailMatch == req - 1
            return ConditionEvalResult(tailMatch.coerceAtMost(req), req, reached, approaching, startKey, startTs)
        }

        val req = cond.consecutiveRounds
        if (req <= 0 || scoped.isEmpty()) {
            return ConditionEvalResult(0, req.coerceAtLeast(1), false, false, null, 0L)
        }
        var streak = 0
        var startKey: String? = null
        var startTs = 0L
        for (s in scoped) {
            if (cond.comparator.matches(s.multiplier, cond.threshold, cond.upperThreshold)) {
                if (streak == 0) {
                    startKey = s.dedupKey
                    startTs = s.timestampMs
                }
                streak++
            } else {
                streak = 0
                startKey = null
                startTs = 0L
            }
        }
        val reached = streak >= req
        val approaching = !reached && req >= 2 && streak == req - 1
        val last = scoped.last()
        return ConditionEvalResult(
            matchedCount = streak.coerceAtMost(req),
            requiredCount = req,
            isReached = reached,
            isApproaching = approaching,
            anchorKey = if (reached) last.dedupKey else startKey,
            anchorTimestampMs = if (reached && req == 1) last.timestampMs else startTs
        )
    }

    private fun evaluateMultiConditionCustomStrategy(
        strategy: CustomPatternStrategy,
        conds: List<PatternCondition>,
        chronological: List<LiveCrashSample>,
        consumedSignatures: Set<String>,
        nowMs: Long,
        canonId: String?
    ): PatternProgress {
        if (conds.isEmpty() || chronological.isEmpty()) {
            return PatternProgress(
                ruleName = strategy.name,
                conditionDescription = strategy.summaryDescription(),
                statusText = "${strategy.name}: Waiting for qualifying live pattern",
                strategyDbId = strategy.id,
                canonicalStrategyId = canonId
            )
        }
        val results = conds.map { evaluateConditionOnSamples(it, chronological, nowMs) }
        val isReachedRaw = when (strategy.logicOperator) {
            PatternLogicOperator.AND -> results.all { it.isReached }
            PatternLogicOperator.OR -> results.any { it.isReached }
        }
        val isApproaching = when (strategy.logicOperator) {
            PatternLogicOperator.AND -> !isReachedRaw &&
                results.any { it.isApproaching } &&
                results.all { it.isApproaching || it.isReached }
            PatternLogicOperator.OR -> !isReachedRaw && results.any { it.isApproaching }
        }
        val anchorKey = results.firstOrNull { !it.anchorKey.isNullOrBlank() }?.anchorKey ?: chronological.last().dedupKey
        val waitStart = results.maxOfOrNull { it.anchorTimestampMs }?.takeIf { it > 0L } ?: chronological.last().timestampMs
        val waitOk = strategy.waitingPeriodSeconds <= 0 || (nowMs - waitStart) >= strategy.waitingPeriodSeconds * 1000L
        val isMatched = isReachedRaw && waitOk
        val sig = "${strategy.id}_reach_$anchorKey"
        val isConsumed = isMatched && (sig in consumedSignatures)

        val primaryCond = results.firstOrNull { it.isReached }
            ?: results.firstOrNull { it.isApproaching }
            ?: results.maxByOrNull { it.matchedCount.toFloat() / it.requiredCount.coerceAtLeast(1) }
            ?: results.first()
        val stage = when {
            isMatched && !isConsumed -> PatternSignalStage.HIGH_SIGNAL
            isApproaching -> PatternSignalStage.PRE_SIGNAL
            else -> PatternSignalStage.NONE
        }
        val req = primaryCond.requiredCount.coerceAtLeast(1)
        val matched = primaryCond.matchedCount.coerceAtMost(req)
        val statusText = when {
            isConsumed -> "${strategy.name}: triggered — waiting for reset"
            isMatched -> "PATTERN MET: ${strategy.name}"
            isApproaching -> "PRE-SIGNAL: ${strategy.name} ($matched/$req)"
            else -> "${strategy.name}: $matched/$req (${strategy.summaryDescription()})"
        }
        return PatternProgress(
            ruleName = strategy.name,
            matchedCount = matched,
            requiredCount = req,
            isMatched = isMatched,
            isConsumed = isConsumed,
            signalStage = stage,
            progressPercent = (matched.toFloat() / req.toFloat()).coerceIn(0f, 1f),
            conditionDescription = strategy.summaryDescription(),
            statusText = statusText,
            triggerSignature = sig,
            strategyDbId = strategy.id,
            canonicalStrategyId = canonId
        )
    }
}
