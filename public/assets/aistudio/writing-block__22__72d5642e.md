# BETMANAGER — FIX MISSED SIGNALS AND DELAYED MARTINGALE PROGRESSION

## Objective

Audit and fix two specific reliability problems in the existing BetManager Android application:

1. Signals occasionally get missed during fast game-phase transitions or when background pre-editing holds a concurrency lock.
2. Martingale progression is sometimes delayed because round settlement evidence is temporarily unverified.

**This is a targeted reliability correction, not a rebuild or redesign.**

## PART 1 — AUDIT AND FIX MISSED SIGNAL DETECTION

### Problem
Screen scanning can occur during a fast game-phase transition or while background pre-editing holds a concurrency lock. This can cause a valid signal to be missed, delayed, or processed using stale screen data.

### Required investigation
Inspect the existing implementation of:
- Screen scanning and image capture.
- Game-phase and round detection.
- Signal qualification and consumption.
- Background pre-editing.
- Mutexes, locks, semaphores, and synchronized sections.
- Automation queues and pending scan requests.
- Round identifiers, timestamps, and signal expiration.

Identify the exact reason a scan or qualified signal can be lost.

### Required corrections
1. Do not silently discard a time-sensitive scan merely because a background operation holds a lock.
2. Use the existing architecture to schedule a retry or queue the scan when the required resource becomes available.
3. Prevent background pre-editing from unnecessarily blocking screen capture and signal detection.
4. Keep critical screen-capture and signal-detection operations short.
5. Give time-sensitive detection appropriate priority over noncritical background pre-editing.
6. If a scan overlaps a phase transition, obtain a fresh frame and revalidate the current game phase.
7. Associate each accepted signal with the correct game session and round.
8. Reject stale signals from previous rounds.
9. Prevent duplicate signal qualification or duplicate bet execution when multiple scans detect the same opportunity.
10. Ensure a valid signal is not lost merely because the UI, overlay, or settings screen is open.

Do not introduce uncontrolled parallel scans, excessive retries, or multiple competing automation loops.

## PART 2 — FIX DELAYED MARTINGALE PROGRESSION

### Problem
The safety engine correctly refuses to classify an outcome as a win or loss without sufficient settlement evidence. However, temporary OCR failures or delayed balance updates can leave the progression waiting longer than necessary.

### Required investigation
Inspect:
- Bet placement and execution confirmation.
- Round outcome tracking.
- Crash multiplier OCR.
- Before-and-after balance observations.
- Settlement verification.
- Recovery-stage progression.
- Pending and unverified bet states.
- Timeout and retry handling.
- Recovery reset conditions.

Identify every path that can delay progression or incorrectly modify the recovery stage.

### Required corrections

1. Maintain an explicit settlement lifecycle using the existing state-management architecture:
   - PENDING
   - WIN
   - LOSS
   - UNVERIFIED

2. Preserve the current recovery stage while settlement remains unverified.

3. When crash multiplier OCR is unavailable or unreliable, retry evidence collection without creating a false outcome.

4. When balance deduction or credit confirmation is delayed, continue observing the available evidence rather than prematurely classifying the result.

5. Use existing independent evidence sources where available:
   - Confirmed bet placement.
   - Crash multiplier OCR.
   - Balance before the bet.
   - Balance after settlement.
   - Existing game or automation settlement indicators.

6. Ensure evidence belongs to the same bet, round, and game session before using it.

7. Once a loss is genuinely verified, advance the Martingale progression exactly once.

8. Once a win is genuinely verified, apply the existing recovery-reset rules exactly once.

9. Do not reset recovery because:
   - A bet attempt timed out.
   - The screen changed unexpectedly.
   - The app temporarily lost game-screen visibility.
   - OCR failed.
   - A settlement remained unverified.
   - A bet was missed or never confirmed.
   - Balance evidence has not established a real settlement.

10. Prevent the same settlement from advancing the progression more than once.

11. Ensure a delayed settlement from an earlier round cannot overwrite or reset the progression belonging to a newer round.

12. Use bounded evidence-retry scheduling and existing timeout policies. Avoid infinite polling and unnecessary processing.

## PART 3 — PRESERVE EXISTING BETMANAGER BEHAVIOUR

Do not change:
- Configured strategy and signal qualification rules.
- Pattern detection definitions.
- Multiplier and color interpretation.
- Base stake configuration.
- Doubling, addition, keeping, or Martingale calculations.
- Target multiplier and cashout settings.
- Existing bet execution and touch coordinates.
- AccessibilityService behaviour.
- Existing safety limits and user controls.
- Game/session separation.
- Overlay design and functionality.
- Notifications, sounds, and vibration.
- Persistence and historical statistics.
- Auto Cash Out functionality.

Do not introduce a new betting strategy or make the app bet on every round.

Do not weaken settlement verification to make progression appear faster.

## PART 4 — CONCURRENCY AND SOURCE-OF-TRUTH AUDIT

Check for:
- Multiple scan loops competing for the same screen.
- Background pre-editing holding critical locks unnecessarily.
- Duplicate signal queues.
- Duplicate settlement listeners.
- Multiple functions modifying the same recovery stage.
- Round identifiers being replaced or incorrectly reused.
- Old pending settlements being attached to new rounds.
- Retry operations creating duplicate bets.
- State updates occurring out of order.

Use one authoritative state source for each signal, bet, settlement, and recovery progression.

Reuse existing components wherever possible. Do not introduce parallel state-management systems.

## PART 5 — REQUIRED TEST SCENARIOS

Test these cases using existing project tests or focused new tests:

**Signal detection**
1. A valid signal appears during background pre-editing.
2. A scan request arrives while a lock is occupied.
3. A game phase changes during screen capture.
4. Multiple scans detect the same signal.
5. A previous-round signal remains in a queue.
6. Settings or overlay is open while a valid signal appears.

**Martingale progression**
7. A verified loss with immediate evidence.
8. A verified loss with delayed crash OCR.
9. A verified loss with delayed balance deduction.
10. A pending bet attempt times out.
11. Settlement remains unverified.
12. A verified win arrives after a delayed update.
13. The same settlement is delivered more than once.
14. An old settlement arrives after a newer round begins.
15. The app temporarily exits the game screen during recovery.

Verify that:
- Missed scans are retried safely.
- Valid signals are not silently discarded.
- No duplicate bets occur.
- Recovery progression advances once per verified loss.
- Recovery resets only under existing verified-win rules.
- Unverified outcomes do not create false wins or losses.

## PART 6 — IMPLEMENTATION RULES

1. Inspect the actual current project source before editing.
2. Trace the complete execution path for both problems.
3. Identify the precise root cause before making changes.
4. Modify only files necessary to correct these problems.
5. Preserve existing architecture and working functionality.
6. Do not replace entire classes or files when a focused correction is sufficient.
7. Do not rename unrelated functions, models, or settings.
8. Do not add arbitrary delays as a substitute for correcting concurrency.
9. Do not claim a test passed unless it was actually executed.

## PART 7 — FINAL REPORT

Report:

1. Root cause of missed signals.
2. Root cause of delayed Martingale progression.
3. Exact files inspected.
4. Exact files modified.
5. What changed in scan scheduling and lock handling.
6. What changed in settlement verification and retry handling.
7. How duplicate signals and duplicate progression are prevented.
8. Confirmation that existing strategy, stake calculations, bet execution, and safety rules were preserved.
9. Tests executed and their actual results.
10. Any remaining limitations.

Final status must be one of:

- FIXED AND VERIFIED
- FIXED, TESTING INCOMPLETE
- PARTIALLY FIXED
- BLOCKED

**Do not report FIXED AND VERIFIED unless the relevant tests actually pass.**

Begin with the source audit. Do not start by rewriting the automation engine.