# BETMANAGER — PRE-EDITED STAKE REUSE WITHOUT DUPLICATE EDITING

## OBJECTIVE

Fix duplicate stake editing between background stake preparation and actual BET execution.

If the correct stake has already been entered into the game and verified, the betting engine must reuse it when a valid signal arrives.

**An already-edited and verified stake means READY TO BET, NOT READY TO EDIT AGAIN.**

## 1. INSPECT THE EXISTING PATHS

Inspect:

- `AutomationEngine.kt`
- `BetSequence.kt`
- `AutoTouchDriver.kt`
- The existing authoritative stake progression and persistence logic.
- The existing pre-edit and stake synchronization callbacks.

Identify every path that edits or synchronizes the game stake field.

Do not create another stake-editing system.

## 2. REUSE VERIFIED STAKE

When the background pre-edit completes successfully, retain a verified preparation state containing:

- Exact stake amount entered.
- Game/session identity.
- Relevant betting input identity.
- Verification result.
- Whether the prepared value is still valid.

When a valid signal arrives:

1. Read the authoritative current stake.
2. Check the existing verified preparation state.
3. Confirm that the prepared amount matches the authoritative amount.
4. Confirm that the game/session and stake input are still the same.
5. Confirm that the field still contains the expected amount using the lightest reliable existing verification method.

If all checks pass, SKIP stake editing and proceed directly to the remaining required betting checks.

## 3. ONLY EDIT WHEN NECESSARY

Perform stake synchronization again only when:

- The authoritative stake has changed.
- The prepared amount does not match the authoritative amount.
- The game or session has changed.
- The stake field was changed externally.
- Verification shows that the prepared value is no longer present.
- The previous edit failed or was never verified.

Do not edit merely because a new betting signal arrived.

## 4. PROTECT THE FAST BETTING PATH

When the prepared stake is still valid:

- Do not reopen the keyboard.
- Do not focus the stake field.
- Do not select or replace the existing value.
- Do not dispatch another stake-edit action.
- Do not wait for another full stake synchronization cycle.

Continue with existing keyboard/layout safety checks, fresh Bet-button recognition, signal validation and bet confirmation.

Do not remove essential safety checks just to make betting faster.

## 5. KEEP PROGRESSION AUTHORITATIVE

The authoritative stake progression remains the single source of truth.

If a genuine win, loss or recovery event changes the required stake, invalidate the old prepared state and prepare the new amount.

Never reuse an old stake after progression changes.

Prevent disagreement between the amount prepared by `maybePreEditStake()` and the amount selected by `BetSequence`.

## 6. HANDLE CONCURRENT EDITS

Prevent background pre-edit and BET execution from editing the stake simultaneously.

Use the existing synchronization ownership and locking mechanisms.

If an edit is already in progress, wait only for that existing operation to finish and verify its result. Do not start a duplicate edit.

Invalidate prepared state on game/session change, external field modification or authoritative stake change.

## 7. TEST THESE CASES

1. Stake edited and verified, then valid signal arrives: no second edit.
2. Stake edited and verified, but signal is invalid: continue waiting without editing.
3. Stake changes after a real loss: prepare the new stake once.
4. Stake field is externally changed: detect mismatch and correct it.
5. Game session changes: invalidate the old preparation.
6. Background edit is still running when a valid signal arrives: safely coordinate without duplicate editing.
7. No verified preparation exists: use the existing synchronization path.

## 8. STRICT PRESERVATION

Do not change:

- Strategy or signal detection.
- Betting progression or recovery calculations.
- BET execution logic except the duplicate synchronization path.
- Existing 4-second betting-window rules.
- Keyboard/layout safeguards.
- Bet confirmation and settlement.
- Game-specific touch protections.
- Floating hand behavior unrelated to stake preparation.

Do not introduce arbitrary delays.

## 9. REPORT

Identify the exact duplicate editing path, modified files, and how verified stake preparation is reused.

Provide test results. Do not claim tests passed unless actually executed.

**FINAL RULE: Once the correct stake is entered and verified, BetManager waits for a valid signal. When that signal arrives, it uses the prepared stake and proceeds to betting without editing it again.**