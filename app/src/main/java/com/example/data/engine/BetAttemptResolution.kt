package com.example.data.engine

import com.example.data.model.AfterLossMode

/**
 * Explicit terminal outcome for a bet attempt. Every attempt reaches exactly one of these;
 * there is no open-ended UNRESOLVED state that can lock the engine.
 */
enum class BetTerminalOutcome {
    WON,
    LOST,
    NO_BET
}

enum class EvidenceSource {
    ACCESSIBILITY,
    OCR,
    STRUCTURED,
    NONE
}

/**
 * A single observation of the game screen while a bet is in flight.
 *
 * Accessibility text is preferred, but an empty accessibility list is never treated as proof
 * that the game is absent — [ocrTexts] is consulted whenever accessibility yields no tokens.
 */
data class BetOutcomeEvidence(
    val atMs: Long,
    val accessibilityTexts: List<String> = emptyList(),
    val ocrTexts: List<String> = emptyList(),
    val cashOutMultiplier: Double? = null,
    val winAmount: Double? = null,
    val crashMultiplier: Double? = null,
    val accessibilityTreePresent: Boolean = true,
    val ocrReadSucceeded: Boolean = true
)

data class BetOutcomeVerdict(
    val outcome: BetTerminalOutcome,
    val source: EvidenceSource,
    val confirmations: Int,
    val reason: String
)

/**
 * Hybrid result classifier. Requires repeated confirming observations instead of trusting a single
 * frame, prefers structured evidence, then accessibility text, then OCR text. A failed OCR read or
 * an empty accessibility tree simply contributes nothing; it never fabricates a win or a loss.
 */
class HybridBetOutcomeClassifier(
    private val requiredConfirmations: Int = DEFAULT_REQUIRED_CONFIRMATIONS
) {
    companion object {
        const val DEFAULT_REQUIRED_CONFIRMATIONS = 2
        private val WIN_MARKERS = listOf("YOU WON", "CASHED OUT", "CASH OUT", "WIN", "PAYOUT")
        private val LOSS_MARKERS = listOf("CRASHED", "FLEW AWAY", "LOST", "GAME OVER")
    }

    fun classify(frames: List<BetOutcomeEvidence>): BetOutcomeVerdict {
        if (frames.isEmpty()) {
            return BetOutcomeVerdict(BetTerminalOutcome.NO_BET, EvidenceSource.NONE, 0, "no observations")
        }

        var structuredWin = 0
        var textWin = 0
        var ocrWin = 0
        var structuredLoss = 0
        var textLoss = 0
        var ocrLoss = 0

        for (frame in frames) {
            val structuredWinHit = (frame.winAmount ?: 0.0) > 0.0 || frame.cashOutMultiplier != null
            if (structuredWinHit) {
                structuredWin++
                continue
            }
            val structuredLossHit = frame.crashMultiplier != null && frame.crashMultiplier > 0.0
            if (structuredLossHit) {
                structuredLoss++
                continue
            }

            val accessible = frame.accessibilityTexts.map { it.uppercase() }
            val ocr = frame.ocrTexts.map { it.uppercase() }
            if (accessible.any { line -> WIN_MARKERS.any { line.contains(it) } }) {
                textWin++
            } else if (accessible.any { line -> LOSS_MARKERS.any { line.contains(it) } }) {
                textLoss++
            } else if (ocr.any { line -> WIN_MARKERS.any { line.contains(it) } }) {
                ocrWin++
            } else if (ocr.any { line -> LOSS_MARKERS.any { line.contains(it) } }) {
                ocrLoss++
            }
        }

        if (structuredWin >= requiredConfirmations) {
            return BetOutcomeVerdict(
                BetTerminalOutcome.WON,
                EvidenceSource.STRUCTURED,
                structuredWin,
                "cash-out/win evidence confirmed $structuredWin time(s)"
            )
        }
        if (textWin >= requiredConfirmations) {
            return BetOutcomeVerdict(
                BetTerminalOutcome.WON,
                EvidenceSource.ACCESSIBILITY,
                textWin,
                "accessibility win evidence confirmed $textWin time(s)"
            )
        }
        if (ocrWin >= requiredConfirmations) {
            return BetOutcomeVerdict(
                BetTerminalOutcome.WON,
                EvidenceSource.OCR,
                ocrWin,
                "OCR win evidence confirmed $ocrWin time(s)"
            )
        }
        if (structuredLoss >= requiredConfirmations) {
            return BetOutcomeVerdict(
                BetTerminalOutcome.LOST,
                EvidenceSource.STRUCTURED,
                structuredLoss,
                "crash evidence confirmed $structuredLoss time(s)"
            )
        }
        if (textLoss >= requiredConfirmations) {
            return BetOutcomeVerdict(
                BetTerminalOutcome.LOST,
                EvidenceSource.ACCESSIBILITY,
                textLoss,
                "accessibility loss evidence confirmed $textLoss time(s)"
            )
        }
        if (ocrLoss >= requiredConfirmations) {
            return BetOutcomeVerdict(
                BetTerminalOutcome.LOST,
                EvidenceSource.OCR,
                ocrLoss,
                "OCR loss evidence confirmed $ocrLoss time(s)"
            )
        }

        val observations = frames.count {
            it.accessibilityTreePresent || it.ocrReadSucceeded ||
                it.accessibilityTexts.isNotEmpty() || it.ocrTexts.isNotEmpty()
        }
        return BetOutcomeVerdict(
            BetTerminalOutcome.NO_BET,
            EvidenceSource.NONE,
            observations,
            "insufficient repeated evidence (win=$structuredWin/$textWin/$ocrWin, loss=$structuredLoss/$textLoss/$ocrLoss)"
        )
    }
}

data class BetAttempt(
    val attemptId: String,
    val sequence: Long,
    val roundKey: String,
    val roundEpochId: Long,
    val gameId: String,
    val stakeWanted: Double,
    val stakePlacedActual: Double,
    val openedAtMs: Long,
    val deadlineAtMs: Long,
    val outcome: BetTerminalOutcome? = null,
    val resolvedAtMs: Long = 0L,
    val resolutionReason: String = ""
) {
    val isResolved: Boolean get() = outcome != null
    val isInFlight: Boolean get() = outcome == null
}

/**
 * Authoritative bookkeeping for bet attempts.
 *
 * Guarantees:
 * - At most one in-flight attempt; a genuinely resolved attempt never blocks a later round.
 * - An attempt that outlives its resolution window is classified NO_BET deterministically, so a
 *   missing confirmation callback can never wedge the engine.
 * - Outcomes are attached to an attempt id, and only the first terminal outcome wins, so a late
 *   duplicate observation cannot rewrite history.
 */
class BetAttemptLedger(
    private val classifier: HybridBetOutcomeClassifier = HybridBetOutcomeClassifier(),
    private val defaultResolutionWindowMs: Long = DEFAULT_RESOLUTION_WINDOW_MS
) {
    companion object {
        const val DEFAULT_RESOLUTION_WINDOW_MS = 20_000L
        private const val MAX_OBSERVATIONS_PER_ATTEMPT = 240
    }

    private val lock = Any()
    private val attempts = LinkedHashMap<String, BetAttempt>()
    private val observations = HashMap<String, MutableList<BetOutcomeEvidence>>()
    private val progressionApplied = LinkedHashSet<String>()
    private var sequenceCounter = 0L
    private var activeAttemptId: String? = null

    fun beginAttempt(
        roundKey: String,
        roundEpochId: Long,
        gameId: String,
        stakeWanted: Double,
        stakePlacedActual: Double,
        nowMs: Long,
        resolutionWindowMs: Long = defaultResolutionWindowMs
    ): BetAttempt? = synchronized(lock) {
        val current = activeAttemptId?.let { attempts[it] }
        if (current != null && current.isInFlight) {
            if (nowMs < current.deadlineAtMs) {
                return@synchronized null
            }
            resolveLocked(
                attempt = current,
                outcome = BetTerminalOutcome.NO_BET,
                nowMs = current.deadlineAtMs,
                reason = "previous attempt stayed unresolved past its window — classified NO_BET"
            )
        }
        sequenceCounter += 1L
        val attempt = BetAttempt(
            attemptId = "A-$sequenceCounter",
            sequence = sequenceCounter,
            roundKey = roundKey,
            roundEpochId = roundEpochId,
            gameId = gameId,
            stakeWanted = stakeWanted,
            stakePlacedActual = stakePlacedActual,
            openedAtMs = nowMs,
            deadlineAtMs = nowMs + resolutionWindowMs.coerceAtLeast(1L)
        )
        attempts[attempt.attemptId] = attempt
        observations[attempt.attemptId] = mutableListOf()
        activeAttemptId = attempt.attemptId
        trimLocked()
        attempt
    }

    fun activeAttempt(): BetAttempt? = synchronized(lock) {
        activeAttemptId?.let { attempts[it] }
    }

    fun awaitingResolution(roundKey: String): Boolean = synchronized(lock) {
        val current = activeAttemptId?.let { attempts[it] }
        current != null && current.isInFlight && current.roundKey == roundKey
    }

    fun observe(attemptId: String, evidence: BetOutcomeEvidence): BetAttempt? = synchronized(lock) {
        val attempt = attempts[attemptId] ?: return@synchronized null
        if (attempt.isResolved) return@synchronized attempt
        val frames = observations.getOrPut(attemptId) { mutableListOf() }
        if (frames.size < MAX_OBSERVATIONS_PER_ATTEMPT) {
            frames.add(evidence)
        }
        if (evidence.atMs >= attempt.deadlineAtMs) {
            return@synchronized expireLocked(attempt)
        }
        val verdict = classifier.classify(frames.toList())
        if (verdict.outcome == BetTerminalOutcome.NO_BET) return@synchronized null
        resolveLocked(attempt, verdict.outcome, evidence.atMs, verdict.reason)
    }

    /** Explicit terminal outcome from a trusted engine path (verified settlement). */
    fun resolve(
        attemptId: String,
        outcome: BetTerminalOutcome,
        nowMs: Long,
        reason: String
    ): BetAttempt? = synchronized(lock) {
        val attempt = attempts[attemptId] ?: return@synchronized null
        if (attempt.isResolved) return@synchronized attempt
        resolveLocked(attempt, outcome, nowMs, reason)
    }

    fun resolveByRoundKey(
        roundKey: String,
        outcome: BetTerminalOutcome,
        nowMs: Long,
        reason: String
    ): BetAttempt? = synchronized(lock) {
        val attempt = attempts.values.lastOrNull { it.roundKey == roundKey && it.isInFlight }
            ?: return@synchronized null
        resolveLocked(attempt, outcome, nowMs, reason)
    }

    /** Bounded replacement for indefinite waiting: every expired attempt becomes NO_BET. */
    fun sweepExpired(nowMs: Long): List<BetAttempt> = synchronized(lock) {
        val expired = attempts.values
            .filter { it.isInFlight && nowMs >= it.deadlineAtMs }
            .map { expireLocked(it) }
        if (activeAttemptId != null) {
            val active = attempts[activeAttemptId]
            if (active != null && active.isResolved) activeAttemptId = null
        }
        expired
    }

    fun markProgressionApplied(attemptId: String): Boolean = synchronized(lock) {
        progressionApplied.add(attemptId)
    }

    fun isProgressionApplied(attemptId: String): Boolean = synchronized(lock) {
        progressionApplied.contains(attemptId)
    }

    fun latestSequence(): Long = synchronized(lock) { sequenceCounter }

    fun attemptCount(): Int = synchronized(lock) { attempts.size }

    fun clear() = synchronized(lock) {
        attempts.clear()
        observations.clear()
        progressionApplied.clear()
        activeAttemptId = null
    }

    private fun expireLocked(attempt: BetAttempt): BetAttempt =
        resolveLocked(
            attempt = attempt,
            outcome = BetTerminalOutcome.NO_BET,
            nowMs = attempt.deadlineAtMs,
            reason = "resolution window elapsed without confirmation — classified NO_BET"
        )

    private fun resolveLocked(
        attempt: BetAttempt,
        outcome: BetTerminalOutcome,
        nowMs: Long,
        reason: String
    ): BetAttempt {
        val resolved = attempt.copy(
            outcome = outcome,
            resolvedAtMs = nowMs,
            resolutionReason = reason
        )
        attempts[attempt.attemptId] = resolved
        if (activeAttemptId == attempt.attemptId) activeAttemptId = null
        return resolved
    }

    private fun trimLocked() {
        if (attempts.size <= 64) return
        val removable = attempts.values.filter { it.isResolved }.take(attempts.size - 64)
        for (old in removable) {
            attempts.remove(old.attemptId)
            observations.remove(old.attemptId)
        }
    }
}

enum class StakeZone {
    NORMAL,
    SAFETY_ZONE
}

data class StakeProgressionState(
    val currentStake: Double,
    val consecutiveLosses: Int = 0,
    val recoveryDeficit: Double = 0.0,
    val version: Long = 0L,
    val zone: StakeZone = StakeZone.NORMAL
)

data class StakeProgressionRules(
    val baseStake: Double,
    val minStake: Double = 0.0,
    val maxStake: Double = 0.0,
    val afterLoss: AfterLossMode = AfterLossMode.DOUBLE,
    val addAmount: Double = 10.0,
    val stopAfterLosses: Int = 0,
    val safetyZoneLosses: Int = 5
)

data class StakeProgressionDecision(
    val attemptId: String,
    val outcome: BetTerminalOutcome,
    val before: StakeProgressionState,
    val after: StakeProgressionState,
    val placedStakeUsed: Double,
    val doubled: Boolean,
    val reason: String,
    val shouldStop: Boolean = false
)

/**
 * Single writer for stake progression.
 *
 * - Loss doubles the stake that was ACTUALLY placed for that attempt (never a stale value).
 * - Win resets to the base stake, clears the loss streak and the recovery deficit.
 * - NO_BET changes nothing and never blocks future bets.
 * - Updates are keyed by attempt id and sequence: replaying an outcome is a no-op, and an older
 *   attempt can never overwrite a newer one.
 * - The result is only marked as processed after [persist] has committed it.
 */
class StakeProgressionAuthority {
    companion object {
        private const val MAX_REMEMBERED_ATTEMPTS = 512
    }

    private val lock = Any()
    private val appliedAttemptIds = LinkedHashSet<String>()
    private var highestAppliedSequence = 0L

    fun apply(
        attempt: BetAttempt,
        state: StakeProgressionState,
        rules: StakeProgressionRules,
        persist: (StakeProgressionState) -> Unit = {}
    ): StakeProgressionDecision? = synchronized(lock) {
        val outcome = attempt.outcome ?: return@synchronized null
        if (appliedAttemptIds.contains(attempt.attemptId)) return@synchronized null
        if (attempt.sequence < highestAppliedSequence) return@synchronized null

        val baseStake = StakeCalculator.clampStake(rules.baseStake, rules.minStake, rules.maxStake)
        val placedStake = attempt.stakePlacedActual

        val decision = when (outcome) {
            BetTerminalOutcome.NO_BET -> StakeProgressionDecision(
                attemptId = attempt.attemptId,
                outcome = outcome,
                before = state,
                after = state,
                placedStakeUsed = placedStake,
                doubled = false,
                reason = "NO_BET — progression unchanged"
            )

            BetTerminalOutcome.WON -> {
                val after = state.copy(
                    currentStake = baseStake,
                    consecutiveLosses = 0,
                    recoveryDeficit = 0.0,
                    version = state.version + 1L,
                    zone = StakeZone.NORMAL
                )
                StakeProgressionDecision(
                    attemptId = attempt.attemptId,
                    outcome = outcome,
                    before = state,
                    after = after,
                    placedStakeUsed = placedStake,
                    doubled = false,
                    reason = "confirmed win — reset to base ${StakeCalculator.formatStake(baseStake)}"
                )
            }

            BetTerminalOutcome.LOST -> {
                if (!placedStake.isFinite() || placedStake <= 0.0) {
                    StakeProgressionDecision(
                        attemptId = attempt.attemptId,
                        outcome = BetTerminalOutcome.NO_BET,
                        before = state,
                        after = state,
                        placedStakeUsed = placedStake,
                        doubled = false,
                        reason = "placed stake unverified — treated as NO_BET, progression unchanged"
                    )
                } else {
                    val basis = StakeCalculator.clampStake(
                        maxOf(placedStake, baseStake),
                        rules.minStake,
                        rules.maxStake
                    )
                    val losses = state.consecutiveLosses + 1
                    val stopNow = rules.stopAfterLosses > 0 && losses >= rules.stopAfterLosses
                    val computed = when {
                        stopNow -> baseStake
                        rules.afterLoss == AfterLossMode.DOUBLE -> basis * 2.0
                        rules.afterLoss == AfterLossMode.ADD -> basis + rules.addAmount.coerceAtLeast(0.0)
                        else -> baseStake
                    }
                    val nextStake = StakeCalculator.clampStake(computed, rules.minStake, rules.maxStake)
                    val zone = if (rules.safetyZoneLosses > 0 && losses >= rules.safetyZoneLosses) {
                        StakeZone.SAFETY_ZONE
                    } else {
                        StakeZone.NORMAL
                    }
                    val after = state.copy(
                        currentStake = nextStake,
                        consecutiveLosses = if (stopNow) 0 else losses,
                        recoveryDeficit = if (stopNow) 0.0 else StakeCalculator.roundCurrency(state.recoveryDeficit + basis),
                        version = state.version + 1L,
                        zone = if (stopNow) StakeZone.NORMAL else zone
                    )
                    StakeProgressionDecision(
                        attemptId = attempt.attemptId,
                        outcome = outcome,
                        before = state,
                        after = after,
                        placedStakeUsed = placedStake,
                        doubled = !stopNow && rules.afterLoss == AfterLossMode.DOUBLE &&
                            nextStake >= basis * 2.0 - 0.005,
                        reason = when {
                            stopNow -> "confirmed loss $losses in a row — stopping at base stake " +
                                StakeCalculator.formatStake(baseStake)
                            else -> "confirmed loss on placed stake ${StakeCalculator.formatStake(placedStake)} — " +
                                "next stake ${StakeCalculator.formatStake(nextStake)}" +
                                if (zone == StakeZone.SAFETY_ZONE) " (Safety Zone)" else ""
                        },
                        shouldStop = stopNow
                    )
                }
            }
        }

        // Persist first: an outcome is only considered processed once its progression is committed.
        persist(decision.after)
        appliedAttemptIds.add(attempt.attemptId)
        while (appliedAttemptIds.size > MAX_REMEMBERED_ATTEMPTS) {
            appliedAttemptIds.remove(appliedAttemptIds.first())
        }
        highestAppliedSequence = maxOf(highestAppliedSequence, attempt.sequence)
        decision
    }

    fun isApplied(attemptId: String): Boolean = synchronized(lock) {
        appliedAttemptIds.contains(attemptId)
    }

    fun reset() = synchronized(lock) {
        appliedAttemptIds.clear()
        highestAppliedSequence = 0L
    }
}
