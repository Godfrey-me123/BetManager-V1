package com.example

import com.example.data.engine.BetAttempt
import com.example.data.engine.BetAttemptLedger
import com.example.data.engine.BetOutcomeEvidence
import com.example.data.engine.BetTerminalOutcome
import com.example.data.engine.EvidenceSource
import com.example.data.engine.HybridBetOutcomeClassifier
import com.example.data.engine.StakeProgressionAuthority
import com.example.data.engine.StakeProgressionRules
import com.example.data.engine.StakeProgressionState
import com.example.data.engine.StakeZone
import com.example.data.model.AfterLossMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the authoritative bet-attempt / result-resolution / progression path.
 * Every attempt must end in WON, LOST or NO_BET, and progression must follow the actually placed stake.
 */
class BetAttemptResolutionFreshTest {

    private val rules = StakeProgressionRules(
        baseStake = 100.0,
        minStake = 1.0,
        maxStake = 100_000.0,
        afterLoss = AfterLossMode.DOUBLE,
        safetyZoneLosses = 5
    )

    private fun attempt(
        id: String = "A-1",
        sequence: Long = 1L,
        placed: Double = 100.0,
        wanted: Double = 100.0,
        outcome: BetTerminalOutcome? = BetTerminalOutcome.LOST,
        roundKey: String = "round-1"
    ) = BetAttempt(
        attemptId = id,
        sequence = sequence,
        roundKey = roundKey,
        roundEpochId = sequence,
        gameId = "com.betpawa.app",
        stakeWanted = wanted,
        stakePlacedActual = placed,
        openedAtMs = 1_000L,
        deadlineAtMs = 21_000L,
        outcome = outcome
    )

    @Test
    fun qualifyingAttempt_recordsActualPlacedStakeUsedByProgression() {
        val ledger = BetAttemptLedger()
        val started = ledger.beginAttempt(
            roundKey = "round-1",
            roundEpochId = 1L,
            gameId = "com.betpawa.app",
            stakeWanted = 100.0,
            stakePlacedActual = 100.0,
            nowMs = 1_000L
        )
        assertNotNull(started)
        assertEquals(100.0, started!!.stakePlacedActual, 0.001)
        assertTrue(started.isInFlight)
        assertNull(started.outcome)
    }

    @Test
    fun confirmedLoss_doublesTheActuallyPlacedStake() {
        val authority = StakeProgressionAuthority()
        val decision = authority.apply(
            attempt = attempt(placed = 100.0),
            state = StakeProgressionState(currentStake = 100.0),
            rules = rules
        )
        assertNotNull(decision)
        assertEquals(200.0, decision!!.after.currentStake, 0.001)
        assertEquals(1, decision.after.consecutiveLosses)
        assertEquals(100.0, decision.after.recoveryDeficit, 0.001)
        assertTrue(decision.doubled)
    }

    @Test
    fun lossDoublesPlacedStake_evenWhenRequestedStakeWasStale() {
        val authority = StakeProgressionAuthority()
        // Wanted (stale) 100 was never applied; the field actually placed 400.
        val decision = authority.apply(
            attempt = attempt(wanted = 100.0, placed = 400.0),
            state = StakeProgressionState(currentStake = 100.0),
            rules = rules
        )
        assertEquals(800.0, decision!!.after.currentStake, 0.001)
    }

    @Test
    fun secondConfirmedLoss_doublesAgain() {
        val authority = StakeProgressionAuthority()
        val first = authority.apply(
            attempt = attempt(id = "A-1", sequence = 1L, placed = 100.0),
            state = StakeProgressionState(currentStake = 100.0),
            rules = rules
        )!!
        val second = authority.apply(
            attempt = attempt(id = "A-2", sequence = 2L, placed = first.after.currentStake),
            state = first.after,
            rules = rules
        )!!
        assertEquals(200.0, first.after.currentStake, 0.001)
        assertEquals(400.0, second.after.currentStake, 0.001)
        assertEquals(2, second.after.consecutiveLosses)
        assertEquals(300.0, second.after.recoveryDeficit, 0.001)
    }

    @Test
    fun confirmedWin_resetsToBaseAndClearsDeficit() {
        val authority = StakeProgressionAuthority()
        val state = StakeProgressionState(
            currentStake = 800.0,
            consecutiveLosses = 3,
            recoveryDeficit = 700.0,
            version = 7L
        )
        val decision = authority.apply(
            attempt = attempt(id = "A-9", sequence = 9L, placed = 800.0, outcome = BetTerminalOutcome.WON),
            state = state,
            rules = rules
        )!!
        assertEquals(100.0, decision.after.currentStake, 0.001)
        assertEquals(0, decision.after.consecutiveLosses)
        assertEquals(0.0, decision.after.recoveryDeficit, 0.001)
        assertEquals(StakeZone.NORMAL, decision.after.zone)
        assertEquals(8L, decision.after.version)
    }

    @Test
    fun noBet_changesNothingAndNeverBlocksTheNextBet() {
        val authority = StakeProgressionAuthority()
        val ledger = BetAttemptLedger()
        val opened = ledger.beginAttempt("round-1", 1L, "game", 200.0, 200.0, nowMs = 1_000L)!!
        val resolved = ledger.resolve(opened.attemptId, BetTerminalOutcome.NO_BET, 2_000L, "tap not accepted")!!

        val state = StakeProgressionState(currentStake = 200.0, consecutiveLosses = 1, recoveryDeficit = 100.0)
        val decision = authority.apply(resolved, state, rules)!!
        assertEquals(200.0, decision.after.currentStake, 0.001)
        assertEquals(1, decision.after.consecutiveLosses)
        assertEquals(100.0, decision.after.recoveryDeficit, 0.001)
        assertFalse(decision.doubled)
        assertEquals(BetTerminalOutcome.NO_BET, decision.outcome)

        // The next round can open a fresh attempt immediately.
        val next = ledger.beginAttempt("round-2", 2L, "game", 200.0, 200.0, nowMs = 2_500L)
        assertNotNull(next)
    }

    @Test
    fun missingAccessibilityNodes_fallBackToOcr() {
        val classifier = HybridBetOutcomeClassifier()
        val verdict = classifier.classify(
            listOf(
                BetOutcomeEvidence(atMs = 1L, accessibilityTexts = emptyList(), ocrTexts = listOf("YOU WON 200.00")),
                BetOutcomeEvidence(atMs = 2L, accessibilityTexts = emptyList(), ocrTexts = listOf("YOU WON 200.00"))
            )
        )
        assertEquals(BetTerminalOutcome.WON, verdict.outcome)
        assertEquals(EvidenceSource.OCR, verdict.source)
    }

    @Test
    fun emptyAccessibilityTree_isNotProofTheGameIsAbsent() {
        val classifier = HybridBetOutcomeClassifier()
        val verdict = classifier.classify(
            listOf(
                BetOutcomeEvidence(
                    atMs = 1L,
                    accessibilityTexts = emptyList(),
                    accessibilityTreePresent = false,
                    ocrTexts = listOf("FLEW AWAY AT 1.24X")
                ),
                BetOutcomeEvidence(
                    atMs = 2L,
                    accessibilityTexts = emptyList(),
                    accessibilityTreePresent = false,
                    ocrTexts = listOf("FLEW AWAY AT 1.24X")
                )
            )
        )
        assertEquals(BetTerminalOutcome.LOST, verdict.outcome)
    }

    @Test
    fun singleFrame_isNotEnoughEvidence() {
        val classifier = HybridBetOutcomeClassifier()
        val verdict = classifier.classify(
            listOf(BetOutcomeEvidence(atMs = 1L, crashMultiplier = 1.24))
        )
        assertEquals(BetTerminalOutcome.NO_BET, verdict.outcome)
        assertEquals(EvidenceSource.NONE, verdict.source)
    }

    @Test
    fun temporaryOcrFailure_doesNotStopResolution() {
        val ledger = BetAttemptLedger()
        val opened = ledger.beginAttempt("round-1", 1L, "game", 100.0, 100.0, nowMs = 1_000L)!!

        // OCR read fails for a few frames: nothing is fabricated.
        repeat(3) { i ->
            val after = ledger.observe(
                opened.attemptId,
                BetOutcomeEvidence(atMs = 1_100L + i, ocrReadSucceeded = false)
            )
            assertNull(after)
        }
        assertTrue(ledger.awaitingResolution("round-1"))

        // OCR recovers; two confirming crash frames settle the loss.
        ledger.observe(
            opened.attemptId,
            BetOutcomeEvidence(atMs = 2_000L, ocrTexts = listOf("CRASHED AT 1.19"))
        )
        val resolved = ledger.observe(
            opened.attemptId,
            BetOutcomeEvidence(atMs = 2_200L, ocrTexts = listOf("CRASHED AT 1.19"))
        )
        assertNotNull(resolved)
        assertEquals(BetTerminalOutcome.LOST, resolved!!.outcome)
    }

    @Test
    fun unresolvedAttempt_isBoundedByWindow_andNeverBlocksForever() {
        val ledger = BetAttemptLedger()
        val first = ledger.beginAttempt("round-1", 1L, "game", 100.0, 100.0, nowMs = 1_000L, resolutionWindowMs = 5_000L)!!
        // Within the window the engine is still waiting for confirmation.
        assertNull(ledger.beginAttempt("round-1", 1L, "game", 100.0, 100.0, nowMs = 2_000L))

        val expired = ledger.sweepExpired(nowMs = 6_000L)
        assertEquals(1, expired.size)
        assertEquals(BetTerminalOutcome.NO_BET, expired.first().outcome)
        assertEquals(first.attemptId, expired.first().attemptId)
        assertNull(ledger.activeAttempt())

        // A new round bets immediately after the bounded resolution.
        assertNotNull(ledger.beginAttempt("round-2", 2L, "game", 100.0, 100.0, nowMs = 6_500L))
    }

    @Test
    fun staleAttemptRecord_cannotOverwriteNewerResult() {
        val authority = StakeProgressionAuthority()
        val newer = authority.apply(
            attempt = attempt(id = "A-2", sequence = 2L, placed = 200.0, outcome = BetTerminalOutcome.WON),
            state = StakeProgressionState(currentStake = 200.0, consecutiveLosses = 1, recoveryDeficit = 100.0),
            rules = rules
        )!!
        assertEquals(100.0, newer.after.currentStake, 0.001)

        val stale = authority.apply(
            attempt = attempt(id = "A-1", sequence = 1L, placed = 200.0, outcome = BetTerminalOutcome.LOST),
            state = newer.after,
            rules = rules
        )
        assertNull(stale)
        assertEquals(0, newer.after.consecutiveLosses)
    }

    @Test
    fun doubleProcessedResult_doesNotDoubleOrResetTwice() {
        val authority = StakeProgressionAuthority()
        val loss = attempt(id = "A-1", sequence = 1L, placed = 100.0)
        val first = authority.apply(loss, StakeProgressionState(currentStake = 100.0), rules)!!
        val second = authority.apply(loss, first.after, rules)
        assertNull(second)
        assertEquals(200.0, first.after.currentStake, 0.001)
        assertTrue(authority.isApplied("A-1"))

        val win = attempt(id = "A-2", sequence = 2L, placed = 200.0, outcome = BetTerminalOutcome.WON)
        val won = authority.apply(win, first.after, rules)!!
        assertEquals(100.0, won.after.currentStake, 0.001)
        assertNull(authority.apply(win, won.after, rules))
        assertEquals(100.0, won.after.currentStake, 0.001)
    }

    @Test
    fun progressionIsCommittedBeforeItIsMarkedProcessed() {
        val authority = StakeProgressionAuthority()
        val loss = attempt(id = "A-1", sequence = 1L, placed = 100.0)
        var committed: StakeProgressionState? = null
        var persistAttempts = 0

        var threw = false
        try {
            authority.apply(loss, StakeProgressionState(currentStake = 100.0), rules) { state ->
                persistAttempts++
                if (persistAttempts == 1) throw IllegalStateException("repository write failed")
                committed = state
            }
        } catch (failure: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertFalse("A failed write must not mark the outcome processed", authority.isApplied("A-1"))
        assertNull(committed)

        val retried = authority.apply(loss, StakeProgressionState(currentStake = 100.0), rules) { state ->
            committed = state
        }
        assertNotNull(retried)
        assertNotNull(committed)
        assertEquals(200.0, committed!!.currentStake, 0.001)
        assertEquals(committed!!.currentStake, retried!!.after.currentStake, 0.001)
        assertTrue(authority.isApplied("A-1"))
    }

    @Test
    fun fifthConsecutiveLoss_entersSafetyZoneWithoutSilentlyResettingToBase() {
        val authority = StakeProgressionAuthority()
        var state = StakeProgressionState(currentStake = 100.0)
        var placed = 100.0
        repeat(4) { index ->
            val decision = authority.apply(
                attempt = attempt(id = "A-${index + 1}", sequence = index + 1L, placed = placed),
                state = state,
                rules = rules
            )!!
            state = decision.after
            placed = decision.after.currentStake
            assertEquals(StakeZone.NORMAL, state.zone)
        }
        val fifth = authority.apply(
            attempt = attempt(id = "A-5", sequence = 5L, placed = placed),
            state = state,
            rules = rules
        )!!
        assertEquals(5, fifth.after.consecutiveLosses)
        assertEquals(StakeZone.SAFETY_ZONE, fifth.after.zone)
        assertEquals(placed * 2.0, fifth.after.currentStake, 0.001)
    }

    @Test
    fun progressionUpdate_keepsRepositorySnapshotAndInMemoryStateInAgreement() {
        val authority = StakeProgressionAuthority()
        val persisted = mutableListOf<StakeProgressionState>()
        var inMemory = StakeProgressionState(currentStake = 100.0)
        var placed = 100.0
        val outcomes = listOf(
            BetTerminalOutcome.LOST,
            BetTerminalOutcome.LOST,
            BetTerminalOutcome.WON,
            BetTerminalOutcome.NO_BET
        )

        outcomes.forEachIndexed { index, outcome ->
            val decision = authority.apply(
                attempt = attempt(
                    id = "A-${index + 1}",
                    sequence = index + 1L,
                    placed = placed,
                    outcome = outcome
                ),
                state = inMemory,
                rules = rules
            )!!
            inMemory = decision.after
            persisted.add(decision.after)
            placed = decision.after.currentStake
            assertEquals(persisted.last().currentStake, inMemory.currentStake, 0.001)
            assertEquals(persisted.last().consecutiveLosses, inMemory.consecutiveLosses)
            assertEquals(persisted.last().recoveryDeficit, inMemory.recoveryDeficit, 0.001)
        }

        assertEquals(100.0, inMemory.currentStake, 0.001)
        assertEquals(0, inMemory.consecutiveLosses)
        assertEquals(0.0, inMemory.recoveryDeficit, 0.001)
    }

    @Test
    fun verifiedLossWithUnreadablePlacedStake_isNotCountedAsALoss() {
        val authority = StakeProgressionAuthority()
        val decision = authority.apply(
            attempt = attempt(id = "A-1", sequence = 1L, placed = 0.0),
            state = StakeProgressionState(currentStake = 100.0),
            rules = rules
        )!!
        assertEquals(BetTerminalOutcome.NO_BET, decision.outcome)
        assertEquals(100.0, decision.after.currentStake, 0.001)
        assertEquals(0, decision.after.consecutiveLosses)
        assertFalse(decision.doubled)
    }

    @Test
    fun executionPipeline_staysUnderFourSeconds() {
        val ledger = BetAttemptLedger()
        val authority = StakeProgressionAuthority()
        val startedAt = System.nanoTime()
        var state = StakeProgressionState(currentStake = 100.0)
        repeat(50) { index ->
            val opened = ledger.beginAttempt(
                roundKey = "round-$index",
                roundEpochId = index.toLong(),
                gameId = "game",
                stakeWanted = state.currentStake,
                stakePlacedActual = state.currentStake,
                nowMs = index * 10_000L
            )!!
            ledger.observe(opened.attemptId, BetOutcomeEvidence(atMs = index * 10_000L + 500, crashMultiplier = 1.2))
            val resolved = ledger.observe(
                opened.attemptId,
                BetOutcomeEvidence(atMs = index * 10_000L + 900, crashMultiplier = 1.2)
            )!!
            state = authority.apply(resolved, state, rules)!!.after
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000.0
        assertTrue("50 resolution+progression cycles took ${elapsedMs}ms", elapsedMs < 4_000.0)
    }
}
