# BETMANAGER — BET EXECUTION PRIORITY, FAST STAKE-TO-BET HANDOVER & ACCIDENTAL-EXIT COORDINATE MEMORY

## Objective

Inspect the latest `betmanager (21).zip` project and make two focused improvements:

1. Eliminate unnecessary delays between the next stake being prepared/displayed and the actual BET tap.
2. Remember the coordinates of automated clicks associated with accidental exits from the game, so recovery does not repeat the same potentially dangerous click.

All other working functionality must remain intact.

Do not rebuild, rewrite, or refactor unrelated systems.

---

## 1. Fix BET priority over background stake editing

### Existing problem

`AutomationEngine.kt` currently uses `sequenceMutex` in both:

- `maybePreEditStake()`
- `executeBetForMap()`

Background stake pre-editing can therefore hold the same mutex needed by actual BET execution.

This can delay a qualifying bet even when the floating BET hand already displays the next calculated stake.

### Required behavior

Actual BET execution must have higher priority than background stake preparation.

Implement priority-aware coordination:

1. When a qualifying signal is confirmed, immediately request BET execution priority.
2. Cancel or suspend background stake pre-editing immediately.
3. Background editing must yield before its next scan, field edit, verification, or touch action.
4. Do not make the actual BET sequence wait behind background scans, calculations, or unnecessary stake preparation.
5. Allow only an already-dispatched physical touch gesture to finish safely before another touch is dispatched.
6. Ensure there is only one active writer changing the game's stake field at a time.
7. Do not permit background stake editing to overwrite the stake selected for an active BET.
8. Once BET execution has priority, keep it until the tap has been dispatched or the attempt has safely aborted.
9. Resume background preparation only after the BET attempt has finished and no conflicting bet is pending.

Do not solve this by simply removing all synchronization. Preserve protection against concurrent stake writes and duplicate bets.

### Important distinction

The floating BET hand displaying the next stake does not by itself prove that the game's actual stake field contains that value.

Use the existing verified stake field as the source of truth.

However, when the game's field already contains the correct next stake:
- Do not re-enter it.
- Do not unnecessarily open the keyboard.
- Do not repeat stake synchronization.
- Perform the immediate existing read-back verification.
- Proceed directly to the BET tap.

If the actual field is incorrect, update it using the fastest safe existing method and verify it before tapping.

---

## 2. Remove the artificial four-second BET preparation deadline

Inspect `BetSequence.kt`.

The current implementation uses:

`BUDGET_MS = 4000L`

and multiple `budgetExpired()` checks.

This artificial deadline can reject a valid qualifying bet even when the app is still capable of completing the required stake verification and BET tap.

### Required changes

- Remove the fixed four-second pre-tap expiry rule.
- Remove every abort condition that exists only because this artificial preparation budget expired.
- Do not calculate the remaining pre-tap time from the four-second budget.
- Do not allow an otherwise valid qualifying bet to be discarded merely because preparation exceeded four seconds.
- Keep execution moving immediately through the necessary steps.
- Reuse the existing fast path whenever the stake is already correct and the keyboard is closed.

### Reduce unnecessary waiting

Inspect every delay and repeated scan between signal detection and BET dispatch.

Remove or reduce unnecessary waiting where the current screen state already provides sufficient verification.

Prioritize:
- Immediate stake read-back.
- Immediate BET-button validation.
- Fast keyboard dismissal when genuinely necessary.
- No unnecessary layout-settle polling when the button position and screen are already verified.
- No repeated full-screen scans when an existing fresh scan is still valid.

Do not add arbitrary waiting periods.

### Important safety distinction

Removing the artificial four-second betting deadline does NOT mean allowing operations to hang indefinitely.

Keep only necessary bounded waits for operations such as:
- Accessibility responses.
- Keyboard dismissal.
- Screen scanning.
- Physical touch dispatch.
- Actual UI state verification.

These waits must be optimized and must not impose an unrelated overall four-second deadline.

Never tap a stale or unverified BET button simply to meet a time target.

---

## 3. Remember coordinates associated with accidental game exits

Inspect:

- `AutoTouchDriver.kt`
- `AccessibilityController.kt`
- `GameSessionRecoveryManager.kt`
- `GameSessionModels.kt`
- Existing touch audit and game-session persistence.

The existing central exit-control safety guard must remain.

Add a remembered-coordinate mechanism.

### Required detection

Whenever the app detects that it unexpectedly left the selected game, inspect the recent automated touch history.

If an automated click or coordinate tap occurred shortly before the game disappeared, retain its details as a possible exit-triggering location.

Store:

- X coordinate.
- Y coordinate.
- Original screen width and height.
- Screen orientation.
- Package name and platform.
- Game identity.
- Touch action type.
- Calling source/function.
- Timestamp.
- Whether the game disappeared shortly after that action.
- Whether the coordinate has already been associated with an accidental exit.

Do not assume every recent click caused the exit. Record it as a suspected exit-triggering coordinate unless the evidence confirms the cause.

### Persistence

Remember the coordinate across recovery attempts and app interruptions.

Use the existing session persistence architecture where appropriate.

Normalize coordinates against the original viewport dimensions so that a screen-size or orientation change does not blindly reuse an incorrect absolute coordinate.

Do not create an unrelated coordinate database if the existing session snapshot or touch-audit storage can safely hold this information.

### Recovery behavior

When reopening or locating the selected game:

- Check remembered suspected-exit coordinates before dispatching recovery navigation clicks.
- Do not repeat the same suspected dangerous coordinate.
- Prefer a different verified safe clickable target.
- Re-evaluate the screen and target before each recovery action.
- Keep existing game identity checks and exit-control detection.
- Do not repeatedly click a coordinate that has already been associated with an accidental exit.
- Retain the remembered coordinate until the recovery state is resolved or the user deliberately resets the relevant session.

If no safe alternative recovery target exists, do not blindly repeat the dangerous click. Report that recovery needs another safe target.

---

## 4. Critical requirement: coordinate memory must never block betting

This requirement overrides convenience.

Remembered exit coordinates must not interfere with legitimate betting actions.

Explicitly exclude these actions from the remembered-coordinate blocking mechanism:

- BET taps.
- CASHOUT taps.
- Stake-field taps.
- Stake adjustment controls.
- Verified game controls required for normal betting.

Do not blacklist an entire screen area just because a recovery click there caused an exit.

Apply remembered-coordinate avoidance only to the relevant recovery/navigation action and its matching context.

The existing central exit-control safety guard must continue protecting genuine exit controls.

Do not weaken existing BET safety checks or create a new blanket coordinate restriction.

A remembered recovery coordinate must never:
- Block a valid BET.
- Delay a valid BET.
- Change configured hand coordinates.
- Change BET HAND or CASHOUT HAND behavior.
- Intercept automated gestures.
- Cause the app to skip a valid betting signal.

---

## 5. Preserve execution timing and diagnostics

Use the existing `BetExecutionTimings` measurements to identify the actual delay.

Record and distinguish:

- Signal detected.
- BET priority requested.
- Background pre-edit cancelled/yielded.
- BET execution ownership acquired.
- Stake synchronization started/completed.
- Stake verification completed.
- BET tap dispatched.

Measure lock waiting separately from actual stake editing and verification.

Add a clear diagnostic message identifying any significant delay, including:
- Background pre-edit still active.
- Stake-field synchronization.
- Accessibility response.
- Screen scan.
- Keyboard dismissal.
- Gesture dispatch.

Do not report the floating hand's displayed stake as proof of a successful game-field update.

---

## 6. Strict preservation requirements

Keep all existing working behavior intact:

- Strategy detection and qualification.
- Current stake calculations.
- Base, double, add, keep, and martingale progression.
- Recovery calculations.
- Verified win/loss settlement.
- Pending-bet handling.
- Duplicate-bet protection.
- Game identification.
- Game reconnection and session restoration.
- Balance verification and configured limits.
- BET HAND and CASHOUT HAND separation.
- Existing notifications, alarms, and monitoring.
- Existing touch pass-through and accessibility behavior.
- Existing exit-control safety guard.
- Existing history and persistence.

Do not modify Auto Cash Out behavior as part of this task.

Do not weaken balance checks, settlement checks, or final stake verification.

Do not create a second betting execution path.

Do not remove synchronization that protects against duplicate or simultaneous bets.

---

## 7. Required tests

### BET execution speed
1. Correct next stake already visible in the game's actual stake field.
2. Correct stake displayed by the floating hand but not yet entered in the game.
3. Background pre-edit active when a qualifying signal arrives.
4. Background pre-edit cancelled during an in-progress scan.
5. Background pre-edit interrupted before a field write.
6. Correct stake followed by immediate BET dispatch.
7. Slow accessibility response without artificial four-second expiry.
8. Keyboard already closed.
9. Keyboard genuinely needs dismissal.
10. Duplicate signal while a BET is already pending.

### Accidental-exit coordinate memory
1. A recovery click is followed by an unexpected game exit.
2. The suspected coordinate is saved.
3. The next recovery attempt avoids that coordinate.
4. A different verified safe recovery target is selected.
5. The remembered coordinate survives an app interruption.
6. Screen orientation or dimensions change.
7. A normal BET uses coordinates overlapping a previously remembered recovery location.
8. A CASHOUT or stake action uses its legitimate configured target.
9. An unrelated game or platform does not inherit another game's remembered coordinate.

### Regression checks

Verify that:
- No duplicate bets are introduced.
- No concurrent stake writers are introduced.
- Existing verified settlement remains unchanged.
- Recovery remains functional.
- Legitimate BET actions are never blocked by coordinate memory.

---

## 8. Final implementation report

Report:

1. Exact modified files.
2. How the BET priority handover now works.
3. Whether the four-second preparation deadline was removed.
4. Which unnecessary waits or scans were optimized.
5. How actual stake verification is preserved.
6. How suspected accidental-exit coordinates are stored and reused.
7. How legitimate BET/CASHOUT actions are excluded from recovery-coordinate avoidance.
8. Before-and-after measured signal-to-tap timings, if tests provide them.
9. Tests actually executed and results.
10. Tests not executed.

Do not claim performance improvements without measurements.

**Implement only these two improvements and their necessary supporting changes. Keep every other working feature intact.**