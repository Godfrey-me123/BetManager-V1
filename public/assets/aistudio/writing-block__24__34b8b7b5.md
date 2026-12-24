# BETMANAGER (25) — CRITICAL RELIABILITY CORRECTION AND PRODUCTION-PATH TEST REPLACEMENT

## PRIMARY OBJECTIVE

Inspect and correct the existing BetManager project using the current version 25 source code.

Focus ONLY on these three priorities:

1. Ensure the correct recovery stake is synchronized and verified before every Bet click.
2. Establish one reliable source of truth for recovery state.
3. Replace simulated or weak tests with tests that exercise actual production code.

This is a targeted reliability correction, NOT a project rewrite.

**STRICTLY PRESERVE ALL UNRELATED FEATURES, EXISTING UI, STRATEGIES, SETTINGS, STAKE FORMULAS, BET EXECUTION LOGIC, DATABASE STRUCTURE, AND WORKING BEHAVIOURS.**

Do not introduce new features or redesign the application.

---

## PART 1 — STAKE SYNCHRONIZATION BEFORE EVERY BET

Primary files:
- `BetSequence.kt`
- `AutomationEngine.kt`
- `AutoTouchDriver.kt`
- Relevant progression and stake-calculation classes.

### Required behaviour

Every bet must follow this order:

1. Identify the current game and confirm that betting is permitted.
2. Obtain the latest authoritative progression state.
3. Determine the correct stake for the current bet, including any active recovery progression.
4. Edit or synchronize the displayed game stake field to that exact amount.
5. Read the displayed stake back.
6. Parse and compare the displayed amount against the authoritative stake.
7. Confirm that the authoritative progression version has not changed.
8. If it changed, obtain the new stake, synchronize again, and verify again.
9. Only after successful verification may the Bet button be pressed.

### Mandatory corrections

A. Do not trust an old stake snapshot captured before a delay, coroutine suspension, background operation, or pre-edit operation.

B. Background pre-editing must never be treated as final proof that the correct stake is still displayed.

C. Before every Bet click, perform a fresh authoritative-state check and stake-field verification.

D. Inspect the existing `syncAttempts < 3` logic. Ensure that the final permitted attempt cannot exit without validating the latest progression version.

E. If the stake changes repeatedly and cannot be verified, abort that bet safely. Never press Bet using an uncertain or outdated amount.

F. Inspect `synchronizeStakeField()` and the `alreadySynced` fast path.

The application must not skip final verification merely because a previous operation reported that the stake was already synchronized.

The user requires the stake to be edited/synchronized before pressing Bet. Ensure this happens for every bet. Do not rely on an old recovery amount left in the field.

G. Confirm that the amount actually displayed immediately before the click matches the current authoritative amount.

H. Ensure that the Bet click cannot happen between stake verification and a progression update without detecting the change.

I. Prevent background pre-edit operations from overwriting a newer stake or interfering with an active bet sequence.

### Important

Do not unnecessarily rewrite the entire betting sequence. Correct the existing synchronization, version-checking, and handover mechanisms.

Preserve existing stake formatting, decimal handling, game-specific input behaviour, and touch coordinates.

---

## PART 2 — ONE AUTHORITATIVE RECOVERY STATE

Primary files:
- `AutomationEngine.kt`
- `BetSequence.kt`
- `StakeCalculator.kt`
- Existing progression and settlement managers.

### Problem to investigate

Inspect:

`fun hasActiveRecoveryFlow(): Boolean = false`

This hardcoded result must not remain if the application needs to determine whether recovery is active.

Also inspect the different recovery checks used by `AutomationEngine` and `BetSequence`.

Currently, recovery may be interpreted using different conditions, including:
- `activeContinuousRecoveryOwner`
- `consecutiveLosses`
- `recoveryDeficit`

These must not independently produce conflicting answers.

### Required correction

Establish one authoritative recovery-state decision using the existing progression system.

Both `AutomationEngine` and `BetSequence` must use consistent recovery information.

The authoritative recovery state must correctly distinguish:

- No recovery required.
- Recovery active.
- Recovery stake calculated.
- Recovery stake synchronized.
- Bet placed using the verified recovery stake.
- Outcome pending verification.
- Confirmed recovery loss.
- Confirmed recovery win.
- Recovery completed.

### Settlement requirements

A. A confirmed loss must advance the existing progression exactly once.

B. An unverified bet must not be treated as a confirmed loss.

C. A timeout, missed click, stage-out, or uncertain settlement must not automatically reset recovery.

D. A displayed multiplier alone must not establish a confirmed win when the existing settlement system requires balance or other confirmation.

E. A confirmed win must apply the existing recovery and reset rules correctly.

F. An old or delayed settlement must not overwrite a newer progression state.

G. Prevent duplicate outcome processing.

H. Ensure that recovery state remains consistent across coroutine delays, background operations, game transitions, and temporary app interruptions.

I. Verify that `hasActiveRecoveryFlow()` returns the actual recovery state and does not create incorrect heartbeat or timed-operation decisions.

### Strict preservation

Do not change:
- Existing Martingale formula.
- Double, add, keep, or other configured progression modes.
- Existing stake limits.
- Configured target multiplier.
- Pattern and signal requirements.
- Existing win/loss verification rules.
- Existing reset conditions.

Only correct inconsistent recovery-state ownership, synchronization, and settlement handling.

---

## PART 3 — REBUILD TESTS AROUND REAL PRODUCTION CODE

The existing version 25 test suite has four focused test files:

- `GameExitAndAlarmTest.kt`
- `RecoveryProgressionTest.kt`
- `StakeEditingAndBetClickOrderTest.kt`
- `BackgroundPreEditHandoverTest.kt`

Inspect all four.

Do not assume a test is valid simply because its name describes the expected behaviour.

### Required test quality

Tests must exercise actual production methods wherever possible.

Avoid tests that:
- Reimplement production conditions inside the test.
- Manually simulate the expected result without calling the production method.
- Manually save progression and then test only the repository.
- Check a condition that is already false without attempting the actual production operation.
- Simulate coroutine cancellation without testing the real handover behaviour.

Use existing test infrastructure, fakes, mocks, and dependency injection where appropriate.

Do not create unnecessary duplicate implementations of production logic just to make tests pass.

### TEST GROUP A — Stake synchronization and click order

Create tests that verify:

1. Current base stake is synchronized before Bet.
2. Current recovery stake is synchronized before Bet.
3. An old pre-edited stake cannot be used after recovery progression changes.
4. A stale captured stake is rejected.
5. A progression version change during synchronization causes a fresh synchronization.
6. A progression version change on the final permitted attempt prevents the click.
7. An incorrect displayed amount prevents the click.
8. An unreadable stake field prevents the click.
9. A background pre-edit cannot overwrite a newer recovery stake.
10. Every Bet click is preceded by successful stake verification.
11. Repeated synchronization failure safely aborts the bet.
12. A successful synchronization allows exactly one intended Bet click.

### TEST GROUP B — Recovery progression and settlement

Create tests that exercise actual settlement and progression code:

1. Confirmed loss advances progression once.
2. Duplicate loss settlement does not advance twice.
3. Confirmed win applies the existing reset rules.
4. Unverified settlement does not reset recovery.
5. Timeout does not falsely confirm a loss.
6. Missed or unverified bet does not falsely advance progression.
7. Delayed old settlement cannot overwrite newer progression.
8. Recovery state is consistent between engine and BetSequence.
9. Recovery stake is calculated from the current authoritative progression.
10. Recovery completion is detected correctly.
11. `hasActiveRecoveryFlow()` reports actual recovery status.

### TEST GROUP C — Background pre-edit handover

Test actual production handover behaviour:

1. Pre-edit completes before a new bet begins.
2. A new bet waits for an active pre-edit when necessary.
3. An outdated pre-edit cannot overwrite a newer stake.
4. Cancellation does not leave a stale stake considered verified.
5. Recovery progression changes invalidate an outdated pre-edit.
6. Only one operation controls the stake field at a time.
7. A completed handover allows the next bet to use the current verified stake.

### TEST GROUP D — Regression protection

Verify that:

1. Existing signal and pattern requirements remain enforced.
2. The app does not begin betting every round unless configured to do so.
3. Existing stake progression modes remain unchanged.
4. Existing bet and cash-out hand coordinates remain unchanged.
5. Existing game detection remains functional.
6. Existing settlement verification remains functional.
7. Existing game-exit alarm behaviour remains functional.
8. Existing session isolation and game-specific state remain intact.

Do not weaken existing safety conditions to make tests pass.

---

## PART 4 — BUILD AND EXECUTION VERIFICATION

After implementation:

1. Inspect the Gradle configuration.
2. Verify dependencies and test framework compatibility.
3. Compile the application.
4. Run each test group separately.
5. Run the complete unit test suite.
6. Run the Android instrumentation tests if the available environment supports them.
7. Fix compilation errors, test failures, and regressions introduced by the changes.
8. Report any test that could not be executed and the exact reason.

Do not report a test as passed unless it actually ran and passed.

Do not remove or modify Gradle wrapper files, application build configuration, signing configuration, or test dependencies unnecessarily.

---

## PART 5 — STRICT CHANGE CONTROL

Before editing:

- Inspect the existing implementations.
- Identify the exact production methods involved.
- Trace the current stake and recovery state through the actual execution path.
- Identify duplicate state ownership and race conditions.
- List the files that genuinely require changes.

During implementation:

- Modify only necessary files.
- Reuse existing architecture and mechanisms.
- Avoid broad refactoring.
- Avoid duplicate recovery managers or duplicate stake sources.
- Do not create a second independent betting execution path.
- Preserve all existing user settings and saved data.

Do not modify unrelated UI or features.

### Explicitly preserve

- Auto Cash Out and all its existing settings.
- Bet hand and cash-out hand separation.
- Existing betting strategy and pattern detection.
- Existing signal qualification rules.
- Existing game detection and game sessions.
- Existing stake progression configuration.
- Existing alarms, notifications, and vibration.
- Existing balance monitoring.
- Existing interface and visual layout.
- Existing application navigation.
- Existing database and saved preferences.

---

## FINAL REPORT REQUIRED

When finished, provide:

1. Exact files inspected.
2. Exact files modified.
3. The original cause of each identified problem.
4. The correction applied to each problem.
5. How authoritative recovery state is now determined.
6. How every bet verifies the stake before clicking.
7. How background pre-edit handover is protected.
8. Tests added, replaced, or removed.
9. Individual test results for each group.
10. Full application build result.
11. Any remaining failures or unverified behaviour.

Clearly separate:
- Successfully implemented.
- Successfully tested.
- Not tested.
- Still requiring correction.

**FINAL INSTRUCTION: Correct the three priorities only. Do not rebuild BetManager, redesign it, simplify unrelated systems, or change any working feature. Reliability of the existing betting and recovery cycle is the objective.**