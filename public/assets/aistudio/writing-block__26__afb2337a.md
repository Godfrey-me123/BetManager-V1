# BETMANAGER — FIX FALSE BET LOCKING, STAGE TIMEOUT AND RECOVERY WITHOUT AN ACCEPTED BET

Inspect the CURRENT uploaded project, not an older version.

## OBJECTIVE

Correct the situation where:

- The BET hand appears to tap the game's Bet button.
- The hand remains locked.
- BetManager waits for acceptance confirmation.
- The betting stage times out.
- Recovery begins even though no accepted bet was established.

Trace the actual production code before modifying anything.

Inspect:
- BetSequence.kt
- AutomationEngine.kt
- AutoTouchDriver.kt
- GameSessionModels.kt
- GameSessionRecoveryManager.kt
- PersistedBetSnapshot and all pending-bet persistence code
- FloatingHandsOverlayManager.kt

## 1. SEPARATE THE THREE STATES

Implement or correct the existing lifecycle so these states cannot be confused:

A. TAP_NOT_DISPATCHED
No actual touch was sent. Examples include rejected clicks and SKIPPED_DEBOUNCE.

B. TAP_DISPATCHED_UNCONFIRMED
A real touch was sent, but game acceptance has not yet been established.

C. BET_CONFIRMED
Reliable game evidence establishes that the wager was accepted.

Use the existing state models where possible. Do not introduce a parallel betting engine.

## 2. SEPARATE PRE-TAP AND POST-TAP TIMEOUTS

The pre-tap budget controls how long stake preparation and button verification may take.

The confirmation budget must start when an actual Bet touch is dispatched.

The pre-tap timeout must never immediately terminate the post-tap confirmation process.

Use bounded confirmation polling and fresh screen evidence.

## 3. CORRECT CLICK RESULT INTERPRETATION

Inspect ClickResult and isProceedable.

Only actual dispatched actions count as taps.

SKIPPED_DEBOUNCE, REJECTED, FAILED and similar results must not:
- Set tapDispatched.
- Create a confirmed bet.
- Start settlement.
- Trigger recovery as a placed bet.
- Change stake progression.

## 4. HANDLE STAGE TIMEOUT CORRECTLY

A betting-stage timeout alone does not prove that a bet was accepted.

When the stage closes:

- If BET_CONFIRMED, preserve the active bet and monitor its outcome.
- If TAP_DISPATCHED_UNCONFIRMED, retain the pending attempt and continue evidence-based resolution.
- If reliable evidence establishes NOT_PLACED, release the attempt safely.
- If evidence is unavailable, preserve uncertainty rather than inventing a win or loss.

Never call applyOutcome() for an attempt that was not confirmed as an accepted bet.

## 5. CORRECT BET HAND LOCK OWNERSHIP

The hand lock must belong to a stable betAttemptId, not an unstable screen-derived round key.

A timeout must not leave an orphaned hand lock.

A new attempt must not be permitted while an earlier attempt remains genuinely uncertain.

When NOT_PLACED is established:
- Clear only the matching attempt's lock.
- Clear its pending UI state.
- Do not clear unrelated active bets.
- Do not change progression.
- Do not record a loss.
- Resume monitoring.

When BET_CONFIRMED:
- Keep the lock associated with that actual bet until its settlement is resolved.

## 6. CORRECT RECOVERY

Recovery must distinguish:
- Bet accepted and game temporarily interrupted.
- Bet not accepted and betting stage expired.
- Bet acceptance uncertain.
- Confirmed game exit.

Do not enter bet-outcome recovery for a round where no bet was accepted.

Do not reset the stake or apply a previous loss because a stage timed out.

Preserve existing game-session restoration and progression.

## 7. PREVENT DUPLICATE AND CANCEL TAPS

After a real Bet tap:
- Never automatically repeat the Bet coordinate in the same attempt.
- Never tap a Cancel control as a retry.
- Never reuse stale Bet coordinates.
- Use fresh screen evidence to determine acceptance.

The same stable attempt identity must protect automatic and manual BET hand actions.

## 8. TESTS

Exercise the actual production path:

1. Rejected click does not lock the hand.
2. SKIPPED_DEBOUNCE does not count as a tap.
3. Actual dispatched tap starts its own confirmation window.
4. Pre-tap timeout cannot kill post-tap confirmation.
5. Stage timeout without accepted bet does not record a loss.
6. Confirmed NOT_PLACED releases the correct hand lock.
7. Uncertain tap cannot trigger another Bet tap.
8. Accepted bet remains locked through temporary game interruption.
9. Old attempt cannot release a newer attempt's lock.
10. No progression change occurs for NOT_PLACED.
11. Process restart preserves uncertain attempts.
12. Existing fast betting and recovery tests remain valid.

## PRESERVATION

Do not change:
- Strategy rules.
- Stake progression mathematics.
- Immediate stake pre-edit.
- Keyboard dismissal.
- Auto Cash Out.
- Existing fast Bet execution path.
- Game-specific detection and history.

Do not solve this by releasing every lock on timeout. Only release the exact attempt when non-placement is established.

## FINAL REPORT

Show the exact production call chain, root cause, modified files, state transitions, tests actually run, and build result.

Do not claim that a tap was accepted merely because a gesture was dispatched.