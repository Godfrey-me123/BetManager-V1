# BETMANAGER — MANDATORY FULL IMPLEMENTATION OF BUILT-IN GAME AUTO CASH OUT AND TIMED AUTO CASHOUT

## MAIN OBJECTIVE

Audit the entire existing BetManager project, identify every incomplete or defective part of the two Auto Cashout features, and implement all missing functionality.

**DO NOT just explain the problems, add UI controls, create methods, or write tests. COMPLETE THE ACTUAL IMPLEMENTATION FROM THE USER SETTINGS TO THE REAL GAME INTERACTION AND RESULT RECORDING.**

You must understand the distinction between what belongs to BetManager (the Android application) and what belongs to the actual Aviator game.

# 1. UNDERSTAND THE TWO DIFFERENT FEATURES

### A. BUILT-IN GAME AUTO CASH OUT

This is a feature that already exists inside the actual game.

The game provides its own:
- Auto Cash Out ON/OFF switch.
- Auto Cash Out multiplier input.
- Automatic cashout mechanism when the game multiplier reaches the configured target.

**The game, not BetManager, performs the actual cashout.**

BetManager's responsibility is to configure and verify these real game settings before placing a bet, then monitor the game and record the result.

Example:

BetManager configuration:
- Built-in Game Auto Cash Out: ENABLED.
- Target: 2.50x.

Required real-game behaviour:

1. BetManager reads the actual game's Auto Cash Out switch.
2. If OFF, BetManager turns it ON.
3. BetManager reads the actual switch again and confirms ON.
4. BetManager locates the actual game's target input.
5. It enters 2.50x if the displayed target differs.
6. It reads the actual target again and confirms 2.50x.
7. Only after both settings are verified does BetManager place the normal bet.
8. The actual game automatically cashes out at its configured target.
9. BetManager detects the result and records the actual outcome.

BetManager must NOT repeatedly tap the Cash Out button to imitate this feature. It must allow the game to perform its own automatic cashout.

If configuration cannot be positively verified, abort that bet safely. Never place a bet while claiming that built-in Auto Cash Out is active when it is not confirmed.

When the feature is disabled in BetManager, preserve the existing normal betting behaviour.

### B. TIMED AUTO CASHOUT

This is a separate BetManager-controlled feature.

BetManager monitors the live multiplier, starts its configured timer after confirming an actual upward multiplier movement, and attempts to cash out through the existing single BET hand execution architecture.

It does NOT configure or replace the game's built-in Auto Cash Out mechanism.

Keep the default delay at 6 seconds and retain the existing user-configurable setting.

Do not add another floating hand.

# 2. AUDIT BEFORE MODIFYING

Inspect the actual source code and trace both features from beginning to end.

Check:
- Settings UI.
- ViewModel.
- Configuration model.
- Repository and database persistence.
- Accessibility scanning.
- Screen element detection.
- Touch execution.
- BetSequence.
- AutomationEngine.
- Active bet and round tracking.
- Cashout detection.
- Settlement and history.
- Existing automated tests.

Classify every relevant implementation as:
- FULLY IMPLEMENTED AND WORKING.
- PARTIALLY IMPLEMENTED.
- MISSING.
- IMPLEMENTED BUT DEFECTIVE.

Do not rewrite working code. Fix only missing or defective parts.

# 3. REQUIRED IMPLEMENTATION BY FILE

### `data/model/StrategyConfig.kt`
Ensure both features have separate, valid configuration:
- `gameAutoCashOutEnabled`
- `gameAutoCashOutTarget`
- `timedAutoCashOutEnabled`
- `timedAutoCashOutSeconds`

Preserve existing fields and defaults where correct. Timed Auto Cashout defaults to 6 seconds. Built-in Game Auto Cash Out must not silently become enabled for existing users.

### `ui/screens/SimpleSettingsScreen.kt`
Provide actual user controls for both features:
- Built-in Game Auto Cash Out enable/disable.
- Built-in Game Auto Cash Out target multiplier.
- Timed Auto Cashout enable/disable.
- Timed Auto Cashout delay in seconds.

Make sure each control is connected to the actual configuration state. Do not add decorative controls that do not work.

### `ui/BetManagerViewModel.kt`
Connect every setting to the existing configuration update flow. Add missing update methods for the built-in feature and preserve existing timed cashout methods.

### `data/local/BetManagerRepository.kt`
Reuse existing persistence. Verify both features survive application restarts. Do not create duplicate configuration storage or unnecessary migrations.

### `service/AccessibilityController.kt`
Ensure the app can identify and read the actual game elements:
- Built-in Auto Cash Out switch.
- Actual switch state: ON, OFF, or UNREADABLE.
- Actual multiplier input.
- Actual displayed multiplier.
- Actual Cash Out button for the separate timed feature.
- Relevant game and round state.

A detected element is not automatically a verified setting. Distinguish missing, unreadable, and confirmed values.

### `service/AutoTouchDriver.kt`
Complete reliable interactions with the real game's controls.

For built-in configuration:
- Locate and interact with the actual switch.
- Locate and edit the actual multiplier input.
- Confirm interaction results through fresh accessibility reads.
- Return failure if the actual value cannot be read or confirmed.

Remove every false-success path. Never substitute an expected value for an unreadable actual game value.

### `data/engine/BetSequence.kt`
Implement the built-in configuration as a mandatory pre-bet gate whenever the feature is enabled.

Required order:

1. Read current game state.
2. Locate and read the actual Auto Cash Out switch.
3. Enable it if necessary.
4. Rescan the game.
5. Confirm the switch is ON.
6. Locate the target input.
7. Enter the configured target if necessary.
8. Rescan the game again.
9. Confirm the actual displayed target matches the requested target.
10. Return the positively verified state and target.
11. Only then proceed with normal stake entry and BET execution.

If any required element is missing, unreadable, or unverified, abort the bet and report the reason.

Do not continue with a warning while pretending configuration succeeded.

Do not change the existing stake calculation, bet sequence, or recovery rules.

### `data/engine/AutomationEngine.kt`
This file must correctly coordinate both features.

**Built-in Game Auto Cash Out:**
- Receive verified configuration from BetSequence.
- Associate the verified switch state and target with the exact bet and round.
- Never use stale pre-configuration screen values.
- Never assume a successful click means the game accepted the setting.

**Timed Auto Cashout:**
- Start the timer only after two valid consecutive multiplier readings demonstrate an actual upward movement.
- The first reading, even if already above 1.001x, must not independently start the timer.
- Use the existing monotonic clock.
- Associate the timer with the correct bet ID and round ID.
- Prevent duplicate cashout attempts.
- Cancel when the bet settles, the round crashes, the user manually cashes out, a new round starts, the game disappears, the session changes, or automation stops.
- Verify the same bet is still active and unsettled immediately before attempting cashout.
- Use the existing single BET hand and shared execution lock.

**When both features are enabled:**
- The game performs built-in automatic cashout.
- BetManager must recognize when the game has already cashed out or settled the bet.
- Cancel the timed cashout attempt if the game has already completed cashout.
- Never send a second cashout action.
- Never allow conflicting actions on the same bet.

### `data/model/GameSessionModels.kt`
Keep the following values separate wherever they are represented:

- Strategy cashout target.
- Configured game Auto Cash Out target.
- Verified game target at bet placement.
- Actually observed cashout multiplier.
- Actual settlement outcome.

Associate verified settings with the correct bet. Preserve existing history and database compatibility.

### Settlement and history
This is essential.

Never compare the built-in game's target against the strategy target as if they were the same value.

Example:
- Strategy target: 2.00x.
- Game Auto Cash Out target: 2.50x.
- Actual cashout: 2.50x.

The app must recognize the game configuration and actual outcome correctly.

Use actual available evidence, including observed cashout, crash multiplier, payout, and balance changes where available.

Do not record a win merely because a target was configured. If the actual result cannot be established, preserve safe unknown/unverified handling.

# 4. TEST THE COMPLETE WORKFLOW

Update:
- `TimedAutoCashOutTest.kt`
- `BetManagerVerificationTest.kt`

Test these scenarios:

1. Game switch OFF → enable → fresh scan → confirmed ON.
2. Game switch already ON → no unnecessary toggle.
3. Unreadable switch → bet aborted.
4. Failed switch click → bet aborted.
5. Missing target input → bet aborted.
6. Target entry fails → bet aborted.
7. Target readback does not match → bet aborted.
8. Correct switch and target → normal bet proceeds.
9. Disabled built-in feature → normal betting unchanged.
10. Verified settings are stored against the correct bet.
11. Strategy target and game target remain separate during settlement.
12. First multiplier reading above 1.001x does not start timed cashout.
13. Actual upward movement starts the timer.
14. Settled bet cannot receive another cashout action.
15. Both features enabled do not create competing cashout actions.
16. Existing Martingale and recovery tests continue passing.

Tests must exercise the actual application logic, not merely test isolated helper methods.

# 5. STRICT PRESERVATION — NO UNRELATED CHANGES

Keep every existing working feature intact.

Do not:
- Add another floating hand.
- Add another cashout hand.
- Add another AccessibilityService.
- Add another touch driver.
- Replace the existing betting pipeline.
- Rewrite the AutomationEngine.
- Change normal BET execution.
- Change stake calculation or Martingale.
- Change signal recovery.
- Change Pink/Above 10x continuous recovery.
- Change game-session recovery.
- Change monitoring, alarms, notifications, or history.
- Redesign unrelated screens.
- Rename or delete working classes and methods.
- Introduce unnecessary architecture or duplicate configuration fields.

Reuse existing code and existing execution paths.

# 6. MANDATORY COMPLETION AND REPORT

Do not stop after identifying defects. Do not stop after adding settings. Do not stop after writing tests.

Trace and complete the actual end-to-end workflows:

**BetManager Settings → ViewModel → Repository → Configuration → Game Accessibility → Real Game Configuration → Verification → Normal BET → Game Cashout → Result Detection → Settlement.**

For timed cashout, complete:

**Settings → ViewModel → Repository → Live Multiplier Monitoring → Confirmed Upward Movement → Timer → Active Bet Validation → Existing BET Hand Execution → Result Detection.**

After implementation, provide:

1. Every file changed.
2. What was already fully working and preserved.
3. What was missing or defective.
4. What you actually implemented.
5. Whether every setting is connected end to end.
6. Test and build results, including failures.
7. Any real-game behaviour that still needs physical testing.

**FINAL REQUIREMENT: The implementation is not complete merely because the code compiles or settings appear on screen. Both features must be connected to their correct real execution paths, and the application must never claim that the game's Auto Cash Out is configured unless the actual game state has been read and verified.**