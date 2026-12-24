# BETMANAGER — REBUILD THE ENTIRE STAKE PROGRESSION ENGINE

## CRITICAL OBJECTIVE

The existing stake progression logic is unreliable. Previous fixes have not solved the problem because the application continues reusing an elevated recovery stake after a winning round.

Stop applying isolated patches to `onWin()` or individual betting conditions.

Rebuild the stake progression logic into a clear, deterministic and persistent system with ONE authoritative source of truth.

The required behaviour is:

- Every confirmed WIN immediately resets the next stake to the current configured base stake.
- Every confirmed consecutive LOSS doubles the actual stake placed in that losing bet.
- The current accepted bet and its confirmed result determine the next progression.
- No previous recovery value, old bet, stale callback, cached value or pending record may override a newer confirmed progression.
- No new bet may use progression until the previous bet has been resolved.

Preserve the existing strategy, percentage-growth calculation, game monitoring and stop-after-N-losses setting.

---

## 1. REBUILD THE PROGRESSION MODEL

Inspect and redesign the relationship between:

- `StakeCalculator.kt`
- `AutomationEngine.kt`
- `BetSequence.kt`
- `BetManagerRepository.kt`
- `BetManagerDao.kt`
- `AuthoritativeProgression`
- Session restoration and persistence.
- Pending settlement records.
- Prepared stake and fast-path execution.

Create one authoritative progression state.

It should contain at least:

- `baseStake`
- `nextStake`
- `consecutiveLosses`
- `recoveryDeficit`
- `lastSettledBetId`
- `lastSettledOutcome`
- `progressionVersion`

The progression must be updated only from a confirmed result associated with a specific accepted bet.

Do not let UI state, a cached stake, an old session snapshot or an older callback independently decide the next stake.

Use the existing database architecture where possible. Avoid unnecessary new tables or duplicate state systems.

## 2. DEFINE ONE DETERMINISTIC PROGRESSION FORMULA

The progression must follow these exact rules.

### WIN

When the current accepted bet is confirmed WON:

```kotlin
nextStake = currentBaseStake
consecutiveLosses = 0
recoveryDeficit = 0.0
```

This reset is unconditional whenever the existing `resetAfterWin` setting is enabled.

Do not check whether previous losses have been fully recovered.

Do not calculate partial recovery.

Do not retain the previous elevated stake.

Do not use the previous bet's stake to determine the next stake after a win.

### LOSS

When the current accepted bet is confirmed LOST:

```kotlin
nextStake = actualStakePlacedForCurrentBet * 2.0
consecutiveLosses = previousConsecutiveLosses + 1
```

Apply the existing configured minimum and maximum stake limits.

Use the actual stake recorded against the current accepted bet.

Do not use:
- An older bet's stake.
- A stale prepared stake.
- A previous session's cached stake.
- An unrelated pending bet's stake.

Preserve the existing stop-after-N-losses behaviour exactly.

If the configured loss limit is reached, retain the existing stop behaviour.

### NO BET

When the user or system confirms that a bet was NOT PLACED:

- Do not record a win.
- Do not record a loss.
- Do not double the stake.
- Do not reset the stake.
- Do not increment consecutive losses.
- Clear the relevant unresolved attempt safely.

### UNRESOLVED

An unresolved bet must not change progression.

No new betting is allowed until the outcome is resolved.

## 3. MAKE THE CURRENT ACCEPTED BET THE SOURCE OF OUTCOME AND STAKE

Every accepted bet must have a unique identity and an immutable record of its actual placed stake.

When a round finishes:

1. Identify the accepted bet belonging to that round.
2. Retrieve its actual placed stake.
3. Verify its outcome.
4. Apply the outcome to that exact bet.
5. Calculate the next progression.
6. Persist the new progression.
7. Publish the updated state to the engine.
8. Only then allow another valid strategy signal to prepare a new stake.

The current round's crash determines the outcome of the current bet.

The actual stake placed in that same bet determines the next stake after a loss.

A win always resets to base when `resetAfterWin` is enabled.

Never apply an older bet's outcome to a newer bet.

## 4. REMOVE CONFLICTING STAKE SOURCES

Audit every location in the project that reads or writes:

- `currentStake`
- `baseStake`
- `nextStake`
- `recoveryDeficit`
- `consecutiveLosses`
- `AuthoritativeProgression`
- `pendingSettlementBets`

Pay particular attention to:

- `resolveAuthoritativeRecovery()`
- `onWin()`
- `onLoss()`
- Session restoration.
- Startup progression initialization.
- `saveAuthoritativeProgression()`
- Delayed settlement callbacks.
- Prepared stake fast path.
- Automatic bet execution.
- Manual bet execution.

After a confirmed win, the new base stake must become authoritative immediately.

No later function may restore an older elevated stake.

If a session snapshot contains an older stake but the database contains a newer progression version, the older snapshot must not overwrite the database.

If a delayed callback from an older bet arrives after a newer progression has already been applied, reject it safely.

Use progression versioning or equivalent ordering protection.

Do not allow multiple independent functions to calculate and overwrite the same progression.

## 5. MAKE PROGRESSION UPDATES ATOMIC AND IDEMPOTENT

Create one central operation for applying a confirmed outcome.

Conceptually:

```kotlin
applyConfirmedOutcome(
    betId = currentBet.id,
    actualStake = currentBet.actualStake,
    outcome = confirmedOutcome
)
```

The operation must:

1. Verify the bet identity.
2. Verify that the bet has not already been settled.
3. Read the latest authoritative progression.
4. Calculate the next progression.
5. Persist the outcome and new progression reliably.
6. Update in-memory engine state from the persisted result.
7. Prevent duplicate application.

A repeated callback for the same bet must never double the stake or apply a second progression update.

A late older result must not overwrite a newer progression.

Use a database transaction or equivalent safe persistence mechanism if supported by the existing repository architecture.

## 6. PENDING SETTLEMENT MUST BLOCK ALL NEW BETTING

While any accepted bet is unresolved:

- No automatic bet.
- No manual bet.
- No stake pre-editing for a new bet.
- No prepared-stake fast-path execution.
- No alternative execution path that bypasses the lock.

Continue monitoring and collecting available evidence for the pending bet, even if the game advances to another round.

Never guess an outcome.

If the existing 60-second manual-resolution workflow is implemented, preserve it:

- Stop automation after the unresolved period.
- Ask the user to mark WON, LOST or NOT PLACED.
- Persist the selected result.
- Apply progression exactly once.
- Require resolution before betting resumes.
- Restore the unresolved state correctly after app restart.

## 7. PERCENTAGE-BASED BASE STAKE MUST REMAIN SEPARATE

The existing percentage-growth calculation must continue working.

The base stake and recovery progression must be separate concepts.

- `baseStake` comes from the existing configured percentage and balance-growth rules.
- `nextStake` is calculated from the current base stake and the latest confirmed outcome.
- A win resets `nextStake` to the current valid base stake.
- A loss doubles the actual stake of the current losing bet.

Do not allow a recovery calculation to overwrite the percentage-based base stake.

Do not replace percentage-based calculations with a fixed amount.

If the percentage-growth logic recalculates the base stake, use the updated base stake for subsequent progression according to the existing rules.

## 8. REMOVE OBSOLETE PARTIAL-RECOVERY HOLDING BEHAVIOUR

When `resetAfterWin` is enabled, remove all logic that:

- Holds the previous elevated stake after a win.
- Reduces recovery deficit gradually after a win.
- Requires previous losses to be financially recovered before resetting.
- Restores an elevated stake because `recoveryDeficit` is non-zero.
- Retains previous consecutive losses after a confirmed win.

Search the entire project, not just `StakeCalculator.kt`.

Do not leave another function implementing the old behaviour.

When `resetAfterWin` is disabled, preserve the existing intended configuration behaviour unless the project explicitly defines otherwise.

## 9. REQUIRED PROGRESSION TESTS

Use a base stake of 20 for the main tests.

| Current bet | Result | Expected next stake |
|---:|---|---:|
| 20 | WON | 20 |
| 20 | LOST | 40 |
| 40 | LOST | 80 |
| 80 | LOST | 160 |
| 160 | WON | 20 |
| 20 | LOST | 40 |
| 40 | WON | 20 |

Test all of the following:

1. A base-stake win returns to base.
2. A single loss doubles the actual current stake.
3. Two consecutive losses double sequentially.
4. Multiple losses followed by a win reset immediately.
5. A win with non-zero recovery deficit resets immediately.
6. A win below 2x resets immediately.
7. A win after an elevated stake resets immediately.
8. The next bet after a win uses the persisted base stake.
9. Restart after a win does not restore an old elevated stake.
10. A delayed callback from an older loss cannot overwrite a newer win.
11. Duplicate settlement cannot apply progression twice.
12. An unresolved bet blocks all new betting.
13. NOT PLACED does not change progression.
14. Stop-after-N-losses still works.
15. Percentage-growth base-stake calculation remains functional.
16. An updated percentage-based base stake is respected by subsequent progression.

Update existing tests that assume the old partial-recovery behaviour.

Do not remove tests simply to make the suite pass.

## 10. REQUIRED SOURCE AUDIT

Before editing, report:

- Every place that currently calculates a next stake.
- Every place that writes `currentStake`.
- Every place that restores progression from persistence.
- Every place that can overwrite a newer progression with an older value.
- Every place that applies a win or loss.
- Every place that can bypass pending settlement protection.

After implementation, show how these conflicting paths have been consolidated or safely controlled.

## 11. STRICT CHANGE CONTROL

- Work from the existing project.
- Do not rebuild the app from scratch.
- Do not replace the original strategy evaluator.
- Do not remove configured strategy signals.
- Do not change the stop-after-N-losses setting.
- Do not remove percentage-growth calculations.
- Do not change unrelated UI.
- Do not introduce unrelated betting features.
- Avoid unnecessary dependencies.
- Make the smallest architectural changes necessary to establish one reliable progression source of truth.

## 12. FINAL VERIFICATION

Run all unit tests:

`./gradlew testDebugUnitTest --no-daemon`

Run the relevant Android compilation/build task.

Report:

1. Root cause of the persistent elevated stake.
2. Old progression flow.
3. New progression flow.
4. New authoritative source of truth.
5. Every modified file with its full project path.
6. Every new file.
7. Tests passed and failed.
8. Actual build result.
9. Any unresolved issue.

If the build cannot run because dependencies or the environment are unavailable, report that honestly.

Do not claim completion when only the calculator has been changed.

**FINAL ACCEPTANCE RULE**

A confirmed win resets the next stake to the current base stake.

A confirmed loss doubles the actual stake placed in that losing bet.

The latest confirmed outcome is the only authority for the next progression.

No stale value, previous bet, old session snapshot, partial recovery calculation or delayed callback may restore an elevated stake after a confirmed win.