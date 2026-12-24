# BETMANAGER — COMPLETE AUTO CASHOUT IMPLEMENTATION AND DEFECT REPAIR

Inspect the existing project and fully repair both **Timed Auto Cashout** and **Built-in Game Auto Cash Out**. The current implementation is incomplete and contains verification, timing, execution, and settlement defects.

**STRICT RULE:** Preserve all existing working features, UI, architecture, betting logic, strategy detection, signal recovery, Pink/Above 10x continuous recovery, Martingale progression, game-session recovery, notifications, history, and the existing single floating BET hand.

Do not rewrite the application or introduce a second hand, touch driver, accessibility controller, or betting pipeline. Modify only the files and code directly required below. Reuse existing models, methods, and architecture wherever possible.

## 1. Defects that must be fixed

### A. Timed Auto Cashout
1. The timer can start when the first observed multiplier is already above `1.001x`, without confirming an actual upward movement between two readings.
2. The cashout action updates the hand action state but calls `clickCashOutTarget()` directly. It does not fully follow the existing hand-action execution flow.
3. Real-game execution and acceptance have not been verified. Simulated tests alone are insufficient.

### B. Built-in Game Auto Cash Out
1. Settings do not expose controls for `gameAutoCashOutEnabled` and `gameAutoCashOutTarget`.
2. The toggle click result is ignored.
3. The app does not rescan and confirm that the game's switch is actually ON.
4. An UNREADABLE switch state can still allow betting.
5. Missing target fields or failed target configuration do not stop betting.
6. The initial screen scan is reused after changing the game's settings.
7. `setVerifiedAutoCashOutTarget()` can report false success because it substitutes the expected target when the actual value cannot be read.
8. The engine records the game's Auto Cash Out state and target from the pre-configuration screen scan.
9. Settlement compares the game's Auto Cash Out target with `bet.targetMultiplier`, which represents the strategy target. These are different values and must never be confused.
10. Some existing configuration fields are not connected to the actual runtime implementation.

## 2. File-by-file implementation

### `data/model/StrategyConfig.kt`
- Keep the existing `gameAutoCashOutEnabled`, `gameAutoCashOutTarget`, `timedAutoCashOutEnabled`, and `timedAutoCashOutSeconds` fields.
- Confirm correct defaults and validation.
- Timed Auto Cashout must default to 6 seconds.
- Keep built-in Game Auto Cash Out disabled by default unless the existing user configuration explicitly enables it.
- Do not duplicate existing configuration fields.
- Keep strategy cashout target separate from game Auto Cash Out target.

### `ui/screens/SimpleSettingsScreen.kt`
- Add clear settings for Built-in Game Auto Cash Out:
  - Enable/disable toggle.
  - Target multiplier input.
- Keep the existing Timed Auto Cashout settings:
  - Enable/disable toggle.
  - Configurable seconds, default 6.
- Validate target and time inputs.
- Make controls readable and consistent with the existing UI.
- Do not redesign unrelated settings or screens.

### `ui/BetManagerViewModel.kt`
- Add or repair update methods for the built-in game Auto Cash Out toggle and target.
- Connect the new settings controls to the existing configuration flow.
- Preserve the existing timed Auto Cashout update methods.
- Ensure every setting update reaches the repository and runtime configuration without requiring an app restart unless the existing architecture requires it.

### `data/local/BetManagerRepository.kt`
- Persist both features using the existing Room/configuration mechanism.
- Ensure values survive app restart and are restored correctly.
- Add a database migration only if genuinely required.
- Do not reset existing user settings or stored betting history.

### `service/AccessibilityController.kt`
- Use existing accessibility scanning to identify:
  - Actual game Auto Cash Out switch.
  - Actual switch state: ON, OFF, or UNREADABLE.
  - Actual target input and displayed target value.
  - Actual Cash Out button and its availability.
- Distinguish missing, unreadable, and confirmed values.
- After every configuration action, support a fresh scan to read the real game state.
- Never report a setting as configured based only on a click attempt.

### `service/AutoTouchDriver.kt`
Repair `setVerifiedAutoCashOutTarget()`.

- Enter the requested target using the existing input interaction.
- Verify the resulting value by performing a fresh accessibility read.
- Return success only when the actual displayed/read value matches the requested target within an appropriate tolerance.
- Remove the false-success fallback:

`freshScan.autoCashOutTarget ?: expectedValue`

- If the value cannot be read, return failure/unverified.
- Confirm the game switch interaction result where applicable.
- Do not claim success when the game did not confirm the change.
- Preserve existing touch execution and coordinate fallback rules.

### `data/engine/BetSequence.kt`
Implement Built-in Game Auto Cash Out as a strict pre-bet configuration gate.

When `gameAutoCashOutEnabled == true`, execute this order:

1. Scan the current game screen.
2. Locate and read the actual Auto Cash Out switch.
3. If OFF, click the real switch using the existing driver.
4. Perform a fresh scan.
5. Confirm the switch is ON.
6. Locate the actual target input.
7. Set the configured target if it does not match.
8. Perform another fresh scan.
9. Confirm the switch is ON and the actual displayed target matches the configured target.
10. Only after both are positively verified may normal stake entry and BET execution continue.

**Failure rule:** If the switch is UNREADABLE, missing, cannot be enabled, or cannot be verified; or if the target is missing, cannot be entered, or cannot be verified, abort that bet safely. Do not proceed with a normal bet while pretending Game Auto Cash Out is active.

When `gameAutoCashOutEnabled == false`, preserve the existing normal betting flow exactly.

Do not change stake calculation, Martingale, strategy signals, recovery, or bet placement logic beyond the required pre-bet gate.

Return the verified game switch state and target to the engine so it can associate them with the correct bet.

### `data/engine/AutomationEngine.kt`
Repair timed cashout timing, execution, and game Auto Cash Out state tracking.

**Timed Auto Cashout timer:**
- Use `SystemClock.elapsedRealtime()` or the existing monotonic clock provider.
- Start the timer only after observing an actual upward multiplier change between two consecutive valid readings for the active round.
- Do not start merely because the first observed multiplier is above `1.001x`.
- Associate the timer with the exact active bet ID and round ID.
- Trigger only once for that bet.
- Cancel the timer when the round crashes, the bet settles, the user manually cashes out, the game disappears, the bet is cancelled, the session changes, automation stops, or a new round begins.
- Before executing, verify that the same bet and round are still active and unsettled and that the actual Cash Out button is available.

**Execution:**
- Keep the existing single floating BET hand.
- Do not create a cashout hand.
- Route the timed cashout through the existing hand-action/execution architecture as far as the current architecture supports.
- Reuse the existing `AutoTouchDriver`, accessibility controller, and shared execution lock.
- If the visible hand is only a status indicator and the driver performs the actual tap, preserve that architecture but make the hand action state and actual execution consistent.
- Prevent BET and CASH OUT actions from running simultaneously.
- Never execute a stale or duplicate cashout.

**Game Auto Cash Out tracking:**
- Do not save the pre-configuration `map` values as the final settings for the bet.
- Save the positively verified switch state and target returned by `BetSequence` after configuration.
- Associate those values with the exact bet.
- Keep these values separate:
  - `config.cashOutTarget` — strategy target.
  - `config.gameAutoCashOutTarget` — actual game Auto Cash Out configuration.
  - `bet.targetMultiplier` — existing strategy/bet target.
  - `autoCashOutTargetAtBet` — verified game target for that specific bet.
  - `observedCashOutMultiplier` — actually observed cashout result.
- Never substitute one value for another.

### `data/model/GameSessionModels.kt`
- Inspect the existing bet/session models.
- Add or repair only the fields necessary to preserve verified game Auto Cash Out state and target per bet, if they are not already represented.
- Keep strategy target, configured game target, and observed cashout multiplier distinct.
- Preserve existing serialization, database compatibility, and historical records.

### `data/engine/BetSequence.kt` and `AutomationEngine.kt` — settlement correction
- Determine the actual outcome using available game evidence: confirmed game target, actual cashout observation, crash multiplier, payout, and balance changes where available.
- Do not record a win merely because a configured target exists.
- Do not compare the game Auto Cash Out target against the strategy target.
- If actual evidence is insufficient, retain the existing safe unverified/unknown outcome handling.
- Do not fabricate wins, losses, or cashout multipliers.

## 3. Required behaviour

**Scenario A — Built-in Game Auto Cash Out enabled**
- User enables the feature and enters a target, for example 2.50x.
- App verifies the real game switch is ON.
- App verifies the real game target is 2.50x.
- Only then does the normal BET action execute.
- The game performs its own cashout.
- App detects and records the actual result correctly.

**Scenario B — Built-in Game Auto Cash Out cannot be verified**
- The app must not place that bet.
- It must report a clear reason.
- It must not silently continue as if the feature is active.

**Scenario C — Built-in Game Auto Cash Out disabled**
- Normal existing betting behaviour remains unchanged.

**Scenario D — Timed Auto Cashout enabled**
- The first valid multiplier reading does not automatically start the timer.
- The timer starts after a confirmed upward change.
- At the configured duration, the app checks the active bet, round, and real Cash Out button.
- It executes one cashout attempt through the existing shared execution path.

**Scenario E — Round ends before timer expires**
- The timer is cancelled.
- No cashout is attempted on the next round or a settled bet.

**Scenario F — Both features enabled**
- Do not allow duplicate or competing cashout actions.
- Respect the game's built-in Auto Cash Out configuration.
- If the game has already cashed out or settled the bet, cancel the timed action.
- The timer must never interfere with a completed game-level cashout.

## 4. Tests and verification

Update existing tests, especially:
- `TimedAutoCashOutTest.kt`
- `BetManagerVerificationTest.kt`

Add focused tests for:

1. First multiplier reading above 1.001x does not start the timer.
2. A confirmed upward multiplier change starts the timer.
3. Timer triggers only once.
4. Crash, settlement, manual cashout, new round, and session change cancel the timer.
5. Stale bet IDs and round IDs cannot trigger cashout.
6. Shared execution lock prevents simultaneous BET and CASH OUT.
7. Game switch OFF is enabled and then positively verified ON.
8. UNREADABLE or missing switch aborts betting.
9. Failed toggle action aborts betting.
10. Target is entered and independently verified.
11. Missing or unreadable target aborts betting.
12. Failed target verification never reports success.
13. Normal betting is unchanged when the feature is disabled.
14. Verified game target is stored against the correct bet.
15. Settlement never compares game target with strategy target.
16. Unknown results are not falsely recorded as wins.

Use unit tests and existing test infrastructure. Do not treat simulated tests as proof that the real game UI accepts the interaction.

## 5. Strict preservation requirements

Do not:
- Add another floating hand.
- Add a separate cashout controller or touch driver.
- Replace the existing AccessibilityService.
- Rewrite the betting engine.
- Change strategy detection or signal generation.
- Change Pink/Above 10x continuous recovery.
- Change normal signal recovery.
- Change Martingale or calculated stake progression.
- Change bet placement timing or stake entry.
- Change game-session recovery.
- Change alarms, notifications, history, or unrelated settings.
- Redesign unrelated UI.
- Change existing database records unnecessarily.

## 6. Final implementation report

After implementation:

1. List every file changed.
2. For each file, state the exact defect fixed.
3. Explain the final flow for Timed Auto Cashout.
4. Explain the final flow for Built-in Game Auto Cash Out.
5. Confirm how both features behave when enabled together.
6. Report tests executed and their actual results.
7. Clearly identify anything that still requires testing on the real game.
8. Do not claim successful real-game verification unless it was actually tested.

**Final instruction:** Complete both features using the existing architecture. Fix the confirmed defects, connect every setting to its runtime behaviour, verify actual game state before betting, and preserve every unrelated working feature. Do not stop after adding UI controls or methods; trace the complete flow from Settings → ViewModel → Repository → BetSequence/AutomationEngine → Accessibility/Driver → actual game state → settlement.