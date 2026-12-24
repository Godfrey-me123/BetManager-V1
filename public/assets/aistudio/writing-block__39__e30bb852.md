# BETMANAGER — COMPLETE STAKE PROGRESSION AND PENDING SETTLEMENT BUG FIX

## OBJECTIVE

Fix the stake progression bug where BetManager can reuse an old elevated recovery stake after a winning round instead of returning to the base stake.

Also fix the pending-settlement problem that allows a new bet to be initiated before the previous bet has been resolved.

Work on the existing Kotlin Android project. Inspect the actual source code, reproduce the bugs, identify their root causes, implement the fixes and run all available unit tests.

Do not rebuild the app or replace its existing betting architecture.

## 1. FIRST: INSPECT THE PROJECT AND EXISTING PATCH

Inspect the current project and the partial patch.

Check these files and related dependencies:

- `StakeCalculator.kt`
- `AutomationEngine.kt`
- `RecoveryProgressionTest.kt`
- `PreparedStakeFastPathAndTimingTest.kt`
- `BetSequence.kt`
- `StrategyEvaluator.kt`
- `BetManagerViewModel.kt`
- Relevant repository and DAO classes.
- Any existing pending-settlement, recovery-state and manual-outcome UI components.

Determine which changes from the partial patch are already present, which are incomplete and which are missing.

Do not blindly overwrite working code.

## 2. REPRODUCE AND SHOW THE BUG BEFORE FIXING

Demonstrate the current incorrect behaviour using the actual implementation.

### Example A: Winning after recovery

Starting conditions:

- Base stake: 20
- First bet: 20
- First result: LOST
- Next stake: 40
- Second result: WON

Expected:
- Next stake: 20
- `consecutiveLosses = 0`
- `recoveryDeficit = 0`

Incorrect behaviour to identify:
- The app keeps the old recovery stake of 40 because it believes earlier losses have not been fully recovered.

### Example B: Consecutive losses

Starting base stake: 20.

| Bet | Result | Next stake |
|---|---|---:|
| 20 | LOST | 40 |
| 40 | LOST | 80 |
| 80 | WON | 20 |

The existing stop-after-N-losses setting must remain unchanged.

### Example C: Pending win and late balance update

1. Bet is accepted.
2. Flight ends and the bet should be a win.
3. Balance update arrives late.
4. A new strategy signal appears.
5. The previous win is still awaiting confirmation.

Expected:
- No new bet is placed.
- The pending bet continues collecting available win and balance evidence.
- Once the win is confirmed and applied, recovery resets to base.
- The next valid strategy signal can then use the base stake.

Show the actual code paths responsible for each failure before changing them.

## 3. FIX STAKE PROGRESSION

In `StakeCalculator.onWin()`:

When `resetAfterWin` is true, every confirmed win must immediately:

- Return the base stake.
- Set `consecutiveLosses = 0`.
- Set `recoveryDeficit = 0`.

Remove the partial-recovery hold for this configuration.

This applies even when:

- Earlier losses have not been fully recovered.
- The winning multiplier was below 2x.
- The win came from a cash-out target below 2x.
- Recovery had advanced through multiple loss levels.

Do not introduce a different recovery algorithm.

Preserve the existing `resetAfterWin` setting and its intended behaviour when disabled.

## 4. BLOCK ALL NEW BETS WHILE ANY BET IS PENDING

The app must never initiate another bet while any previous bet is awaiting settlement.

Apply this global guard in:

1. `canAutoBet`.
2. The final execution-time check immediately before bet placement.
3. Stake pre-editing.
4. Manual betting paths.
5. Any alternative fast-path or bypass that can initiate a bet.

Important:
- Do not check only whether a pending bet belongs to the same round.
- Check all unresolved pending bets.
- Button availability must not bypass this protection.
- A new strategy signal must not bypass this protection.
- Recovery state must not bypass this protection.

Once the previous bet is resolved as WON, LOST or NO BET, the next valid betting signal can proceed.

## 5. KEEP READING EVIDENCE FOR OLDER PENDING BETS

Inspect `resolveVerifiedOutcome` and the `allowBalForPending` condition.

While a bet is pending:

- Continue collecting available balance evidence.
- Continue checking win evidence.
- Continue checking relevant crash and round information.
- Allow evidence collection even when the current round number has moved forward.
- Do not discard an older pending bet merely because a newer round has started.
- Review `isStaleSupersededBet` and prevent it from discarding a pending bet whose outcome can still be verified.

Do not allow evidence from one bet to settle another bet.

Preserve unique bet identity and duplicate-settlement protection.

## 6. IMPLEMENT THE 60-SECOND MANUAL RESOLUTION WORKFLOW

This is mandatory and must not be left incomplete.

When a bet remains unresolved 60 seconds after its round ends:

1. Stop automation.
2. Block every new automatic and manual betting action.
3. Display a clear unresolved-bet notification/dialog.
4. Ask the user to select exactly one result:

   - WON
   - LOST
   - NOT PLACED

5. Never guess the outcome.
6. Do not automatically mark the bet as lost or won.

### Apply the selected result correctly

**WON**
- Mark the bet as won.
- Apply the existing win progression rules.
- If `resetAfterWin` is enabled, reset to base immediately.
- Clear consecutive losses and recovery deficit.

**LOST**
- Mark the bet as lost.
- Apply the existing loss progression once.
- Double the stake according to the existing rules.
- Respect the existing stop-after-N-losses setting.

**NOT PLACED**
- Do not record a loss.
- Do not record a win.
- Do not advance or reset recovery progression.
- Clear the unresolved betting attempt safely.

### Persistence requirements

The unresolved state and manual-resolution requirement must survive:

- App restart.
- Process termination.
- Screen changes.
- Normal lifecycle interruptions.

If the user restarts the app with an unresolved bet:

- Restore the unresolved state.
- Keep automation stopped.
- Display the manual resolution request.
- Do not allow new betting until the user resolves it.

After the user chooses an outcome, persist the result and progression update atomically or with equivalent reliable duplicate protection.

The same manual result must never be applied twice.

## 7. PRESERVE EXISTING STOP-AFTER-LOSSES BEHAVIOUR

Do not change:

- Stop-after-N-losses setting.
- Existing configured loss limit.
- Existing stop conditions.
- Existing strategy signal requirements.

Ensure the loss count is updated exactly once for each confirmed loss.

A win resets consecutive losses when `resetAfterWin` is enabled.

Do not silently modify the configured loss limit.

## 8. STATE AND CONCURRENCY PROTECTION

Review asynchronous callbacks, settlement processing, persistence and automation state transitions.

Prevent:

- Two simultaneous pending settlement operations for the same bet.
- Two recovery updates for one outcome.
- A new bet while any previous bet is unresolved.
- A late callback settling the wrong bet.
- An old balance update being attributed to a newer bet.
- A manual result and automatic result both being applied.
- Automation restarting while unresolved manual resolution is required.

Use existing project state architecture where possible.

Do not create unnecessary parallel state systems.

## 9. REQUIRED REGRESSION TESTS

Add or update tests for all the following:

1. Base win -> next stake is base.
2. Loss 20 -> 40.
3. Loss 40 -> 80.
4. Win after multiple losses -> base.
5. Win below 2x -> base when resetAfterWin is enabled.
6. Win below 2x -> base even with an outstanding recovery deficit.
7. Win when resetAfterWin is disabled -> preserve the existing configured behaviour.
8. Late balance update plus new signal -> no new bet while previous win is pending.
9. Previous win applied -> next valid signal uses base.
10. Any pending bet blocks automatic betting.
11. Any pending bet blocks manual betting.
12. Any pending bet blocks stake pre-editing.
13. New round number does not prevent older pending bet evidence collection.
14. Stale-superseded logic does not discard verifiable pending outcomes.
15. Unresolved for 60 seconds -> automation stops.
16. Unresolved for 60 seconds -> no further bet.
17. Manual WON -> correct progression applied once.
18. Manual LOST -> correct progression applied once.
19. Manual NOT PLACED -> no progression change.
20. Restart with unresolved bet -> automation remains stopped.
21. Manual resolution after restart -> correct progression is restored.
22. Duplicate result application -> no duplicate progression update.
23. Stop-after-N-losses continues to work exactly as configured.

Update old tests that expect partial-recovery holding or betting while another bet is pending, including scenario 6 in `PreparedStakeFastPathAndTimingTest.kt`.

Do not delete tests merely because they fail. Update expectations only where the required behaviour has deliberately changed.

## 10. REQUIRED FILES AND DELIVERABLES

Identify and modify only the files necessary.

At minimum, investigate:

- `StakeCalculator.kt`
- `AutomationEngine.kt`
- `RecoveryProgressionTest.kt`
- `PreparedStakeFastPathAndTimingTest.kt`

Additional files may be necessary for:

- Persistent unresolved state.
- Manual WON/LOST/NOT PLACED controls.
- Database migration or DAO updates.
- Restart recovery.
- Automation stop/resume coordination.

Do not claim that these additional features are complete unless their actual implementation exists.

### Show the user the files

At completion, provide:

1. Every modified file with its exact project path.
2. Every newly created file.
3. The reason each file was changed.
4. The important code changes.
5. The actual root cause of each bug.
6. The test results.
7. The actual build result.

If the environment supports it, package the complete modified project into a ZIP. Do not provide a partial patch as though it were the finished application.

## 11. BUILD AND TEST VERIFICATION

Run:

`./gradlew testDebugUnitTest --no-daemon`

Also run the relevant module compilation/build task.

If tests fail:

- Show the actual failure.
- Fix failures caused by your changes.
- Do not hide or suppress unrelated failures.
- Do not claim success without actual execution.

If dependencies cannot download or the build environment is unavailable, state that clearly and identify exactly what remains unverified.

## FINAL ACCEPTANCE CONDITIONS

The work is complete only when:

- Every confirmed win resets to base when `resetAfterWin` is enabled.
- Every confirmed loss follows the existing doubling progression.
- Any unresolved bet blocks all new betting.
- Older pending bets can still collect evidence after the round advances.
- Unresolved bets stop automation after 60 seconds.
- Manual WON, LOST or NOT PLACED resolution works.
- Manual resolution survives app restart.
- Duplicate progression updates are prevented.
- Existing stop-after-N-losses behaviour is preserved.
- Relevant tests and build results are reported honestly.

Do not stop after fixing `StakeCalculator.onWin()`. Complete the pending-settlement and manual-resolution workflow as well.