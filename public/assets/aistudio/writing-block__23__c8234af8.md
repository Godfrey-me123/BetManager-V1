# BETMANAGER (24) — TARGETED RELIABILITY CORRECTION AND COMPLETE TEST SUITE REPLACEMENT

## OBJECTIVE

Inspect and correct three connected reliability problems:

1. The out-of-game alarm sometimes activates in an incorrect environment.
2. Martingale recovery stake is sometimes not applied at the correct time.
3. Bet execution can reuse a previously pre-edited stake without freshly synchronizing it against the latest authoritative recovery stake.

Replace the existing test suite with newly designed, independent tests for each part.

**STRICT RULE: Preserve all unrelated production code, functionality, architecture, UI, settings, and existing betting behaviour.**

## PART 1 — OUT-OF-GAME ALARM

Inspect:
- `GameSessionRecoveryManager.kt`
- `AutomationEngine.kt`
- `StrategyNotificationManager.kt`
- `ScreenEarnerAccessibilityService.kt`
- Existing game and platform identification logic.

Find why the alarm is activated in an incorrect environment.

Correct the classification of:
- Selected game genuinely active.
- Selected game exited to platform lobby.
- Another game active.
- BetManager app in foreground.
- Android system interface, keyboard, or permission dialog.
- Temporary browser redraw.
- Blank or missing browser URL.
- Temporary OCR failure.
- Loading or error screen.
- Actual exit to another application.

Rules:
1. Do not classify a single uncertain scan as a confirmed exit.
2. Do not ring the alarm merely because game controls temporarily disappear.
3. Do not mistake a missing URL or provider iframe URL for leaving the platform.
4. Preserve the existing warning when the user genuinely leaves the selected game for its platform lobby.
5. Preserve genuine external-exit detection, with appropriate confirmation.
6. Automatically stop the exit alarm when the correct game is verified active again.
7. Do not modify ordinary strategy alarms or notification settings.
8. Do not make unrelated changes to game recovery or navigation.

## PART 2 — AUTHORITATIVE MARTINGALE STAKE

Inspect:
- `AutomationEngine.executeBetForMap()`
- `AutomationEngine.applyOutcome()`
- `AutomationEngine.maybePreEditStake()`
- `AutomationEngine.schedulePreEditStake()`
- `StakeCalculator.kt`
- `BetSequence.kt`
- `AutoTouchDriver.kt`
- Authoritative progression persistence and version handling.

Find why the recovery stake can be delayed, stale, or incorrectly reused.

Required behaviour:

After a verified loss:
1. Calculate the next stake using the existing configured progression.
2. Save the new authoritative stake.
3. Make the updated stake available to the next qualifying bet.
4. Ensure the stake field is synchronized to that latest value before the Bet button can be pressed.

After a verified win:
1. Apply the existing win/reset rules.
2. Restore the correct configured base stake when the existing rules require it.
3. Synchronize the stake field before the next bet.

Never advance or reset progression from an unverified outcome.

## PART 3 — MANDATORY FRESH STAKE SYNCHRONIZATION BEFORE EVERY BET

This is a critical requirement.

The Bet button must never be pressed using an old recovery stake simply because background pre-editing previously marked the field as ready.

For EVERY automatic or manual bet:

1. Read the latest authoritative progression value.
2. Read its current progression version.
3. Determine whether the application is using base stake or recovery stake.
4. Synchronize the actual stake field to the latest authoritative amount.
5. Read the field back.
6. Verify that the displayed amount matches the authoritative amount within the existing tolerance.
7. Check that the progression version has not changed during synchronization.
8. If the version or expected stake changed, synchronize again using the latest value.
9. Only after successful verification may the Bet button be clicked.

Important:
- Do not trust an earlier background pre-edit as proof of current stake correctness.
- Do not use a previously captured stake variable as the only source of truth.
- Do not click Bet before stake synchronization and verification.
- If the stake cannot be verified, abort that bet safely.
- Do not silently substitute the base stake for a recovery stake.
- Prevent duplicate stake edits, duplicate bet clicks, and repeated progression updates.
- Keep execution fast by reusing the existing stake-edit and verification mechanisms.

A fresh synchronization is mandatory for each bet. If an existing optimization skips typing because the field already matches, it must still establish that the field matches the latest authoritative progression version immediately before the click. It must never rely on stale pre-edit confirmation.

## PART 4 — BACKGROUND PRE-EDITING AND EXECUTION PRIORITY

Preserve the existing fast execution architecture.

Inspect the handover between:
- Background stake pre-editing.
- `sequenceMutex`.
- `betPriorityRequests`.
- `progressionLock`.
- `executeBetForMap()`.
- `BetSequence.execute()`.

Correct any race where:
- A pre-edit uses an outdated stake.
- A qualifying signal interrupts pre-editing.
- A recovery update occurs after the bet stake was captured.
- The bet sequence proceeds using an outdated value.
- A previous recovery amount remains in the input field.

A signal may interrupt background pre-editing, but it must not bypass the mandatory fresh stake synchronization.

Do not add arbitrary delays or unnecessary locks.

## PART 5 — REMOVE AND REBUILD THE TEST SUITE

First inspect and document the existing test files.

Then remove the existing test source suite and replace it with a new, clean test suite.

Remove obsolete and contradictory test source files under:
- `app/src/test/`
- `app/src/androidTest/`

Do not remove:
- `build.gradle.kts`
- `app/build.gradle.kts`
- `settings.gradle.kts`
- Gradle wrapper files.
- Existing test dependencies.
- Production source code.
- Android signing configuration.
- Build configuration required by Google AI Studio.

Do not delete test infrastructure simply to make the project appear clean.

### New test group A — Game exit and alarm

Create independent tests for:
1. Correct game remains active: no alarm.
2. One temporary empty scan: no alarm.
3. Missing URL with correct browser package: no false alarm.
4. Provider iframe host: no false alarm.
5. Temporary loading or redraw: no false alarm.
6. Actual exit to platform lobby: alarm activates.
7. Actual exit to another application: alarm activates after confirmation.
8. BetManager foreground: no false alarm.
9. System dialog or keyboard: no false alarm.
10. Returning to the selected game: alarm stops.

### New test group B — Recovery progression

Create independent tests for:
1. Base stake before any loss.
2. First verified loss advances the stake once.
3. Second verified loss advances the stake once.
4. Unverified loss does not advance progression.
5. Verified win applies the existing reset rules.
6. Duplicate settlement does not advance progression twice.
7. Delayed settlement preserves the current recovery stage.
8. Recovery survives temporary game exit and reopening.
9. Old settlement cannot overwrite newer progression.
10. Saved progression remains consistent with the displayed stake.

### New test group C — Stake editing and bet-click order

Create independent tests for:
1. Base stake is synchronized before Bet click.
2. First recovery stake is synchronized before Bet click.
3. Second recovery stake is synchronized before Bet click.
4. Stale field value is replaced before Bet click.
5. Old pre-edit confirmation is not trusted.
6. Progression version changes during synchronization: latest stake is applied.
7. Stake read-back mismatch: no Bet click.
8. Stake editing fails: no Bet click.
9. Bet click happens only after successful stake verification.
10. Exactly one Bet click per round.

Record the operation order in tests:

AUTHORITATIVE STAKE READ
→ STAKE FIELD SYNCHRONIZATION
→ STAKE READ-BACK VERIFICATION
→ PROGRESSION VERSION VALIDATION
→ BET BUTTON CLICK

### New test group D — Background pre-edit handover

Create tests for:
1. Signal arrives during background pre-edit.
2. Background pre-edit is cancelled or safely yielded.
3. Latest recovery stake is retrieved after handover.
4. Old pre-edit value cannot reach Bet click.
5. No duplicate stake editing loop.
6. No duplicate bet execution.
7. Execution remains within the existing bet-window budget where possible.

## PART 6 — IMPLEMENTATION RESTRICTIONS

- Inspect before editing.
- Fix root causes, not symptoms.
- Keep production changes minimal.
- Preserve all existing strategy and pattern definitions.
- Preserve stake formulas and configured progression modes.
- Preserve settlement verification and safety limits.
- Preserve existing bet and cashout hand coordinates.
- Do not modify Auto Cash Out.
- Do not redesign the UI or overlay.
- Do not introduce a new automation engine.
- Do not add a second source of truth for stake progression.
- Do not change unrelated database models or migrations.

## PART 7 — BUILD AND TEST SEQUENCE

Build the replacement tests in separate groups.

For each group:
1. Write the tests.
2. Run the targeted tests.
3. Confirm that the tests fail for the intended old behaviour where applicable.
4. Implement the smallest production correction.
5. Run the targeted tests again.
6. Run the full unit-test suite.
7. Run the debug build.
8. Report actual results.

Do not proceed silently past a failing test.

## PART 8 — FINAL REPORT

Report:
- Confirmed root cause of incorrect exit alarms.
- Confirmed root cause of stale or delayed recovery stakes.
- Why the old stake could be reused.
- Exact production files changed.
- Old test files removed.
- New test files created.
- Test counts and results.
- Build result.
- Any remaining failures.

Use one of these statuses:

FIXED AND VERIFIED
FIXED, TESTING INCOMPLETE
PARTIALLY FIXED
BLOCKED

Never claim a successful build or test that was not actually executed.

**Start with the source audit and test inventory. Do not rewrite the production architecture.**