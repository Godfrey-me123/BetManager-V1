# BETMANAGER — MANDATORY CODE IMPLEMENTATION, NOT ANALYSIS

You are required to EDIT THE ACTUAL PROJECT SOURCE CODE.

The previous submission (`betmanager (28).zip`) contained no changes compared with version 27. Do not repeat that mistake.

I am not asking for another explanation, audit, recommendation, or implementation plan. I am instructing you to implement the three outstanding corrections directly in the existing project.

## STRICT IMPLEMENTATION RULES

1. Open and inspect the actual existing source files.
2. Identify the exact methods responsible for each problem.
3. Modify the source code directly.
4. Do not merely describe what should be changed.
5. Do not create placeholder functions, TODOs, or unused helper classes.
6. Do not add a second engine when an existing engine can be corrected.
7. Do not replace working systems with simplified alternatives.
8. Preserve all unrelated functionality.
9. After editing, inspect the actual diff and verify that source files have changed.
10. If a requirement cannot be implemented, explain the precise technical blocker. Never pretend it is complete.

# FIX 1 — BLOCK BETTING BEFORE PREVIOUS ROUND SETTLEMENT

This is the highest-priority correction.

### Current failure
The app can submit another bet before the previous round has been properly settled. It can behave as though the previous bet won, use the old/base stake, and then update the recovery stake afterward. This creates a mismatch between the hand's displayed stake and the actual submitted stake.

### Required code behaviour

Implement a strict settlement-to-execution gate.

The following conditions must all be satisfied before a new automatic bet is permitted:

- The previous confirmed bet has been associated with its correct round.
- The previous round has reached a verified settlement state.
- The actual outcome has been classified using the existing evidence-based settlement system.
- Recovery progression has been calculated correctly.
- The new progression has been persisted successfully.
- The authoritative progression version has been updated.
- The actual stake field has been synchronized and verified against that progression.

Until these conditions are satisfied, the next bet MUST be blocked.

### Important implementation details

Audit and correct the actual execution and settlement paths, particularly:

- `AutomationEngine`
- `applyOutcome()`
- `recordCurrentCrashAndSettle()`
- `settleWithoutCrashRead()`
- `executeBetForMap()`
- `BetSequence`
- `pendingSettlementBets`
- `activeBet`
- `authoritativeProgressionVersion`

Implement a reliable previous-round settlement state, or reuse the existing equivalent if already present.

Do not check only whether a pending bet belongs to the current round. A previous round's unresolved bet must also block a new bet.

Do not treat any of the following as proof of a win:

- A successful tap.
- A multiplier appearing above the target.
- A timeout.
- An unconfirmed cash-out.
- A UI update without verified settlement evidence.

An unaccepted tap must not advance recovery progression.

A delayed crash or balance confirmation must still be able to settle the original bet correctly.

### Recovery stake correctness

After a confirmed loss:

1. Calculate the next recovery stake using the existing configured progression.
2. Persist the result.
3. Update the authoritative stake.
4. Synchronize the actual BET input field.
5. Verify the actual field value.
6. Permit a new qualifying signal to execute.

The base stake must never override a valid recovery stake.

An old recovery stake must never override a newer progression version.

The displayed hand value must never be treated as proof that the actual BET field contains that amount.

The amount actually submitted must match the latest authoritative progression.

### Signal handling

A signal detected before settlement is complete must not be saved and executed later using stale stake information.

Discard or invalidate that signal according to the existing signal lifecycle. Wait for a fresh qualifying signal after settlement and stake synchronization are complete.

Do not add arbitrary delays. Correct the execution ordering and synchronization.

# FIX 2 — GAME-EXIT ALARM MUST ARM ONLY AFTER ACTUAL GAME ENTRY

Inspect and modify the existing game recognition and alarm lifecycle.

The alarm must remain unarmed when the user is:

- On the platform home screen.
- In a game lobby.
- Selecting a game.
- Loading a game.
- Configuring the game.

Arm the alarm only after the app positively recognizes the actual active game.

Reuse the existing screen recognition, game identity, and `GameSessionRecoveryManager`.

Once armed:

- Record the actual platform and game identity.
- Monitor that specific active game.
- Detect accidental exits or unexpected departure.
- Trigger the existing alarm when the monitored game is genuinely no longer active, respecting existing loading and transition protections.
- Do not mistake another game or unrelated screen for the original game.
- Preserve existing game recovery and reconnect behaviour.
- Stop the alarm appropriately when the user returns to the monitored game.

Do not create another independent screen-recognition system.

# FIX 3 — USER-CONTROLLED ALARM SOUNDS

The existing alarm sound URI and audio playback system must be made accessible through the settings interface.

Inspect:

- `NotificationSettings`
- `alarmSoundUri`
- `AlarmAudioController`
- `StrategyNotificationManager`
- `SimpleSettingsScreen`
- `MainActivity` if activity-result integration is needed.

Implement these actual controls:

1. Choose System Sound.
2. Choose My Music.
3. Preview Sound.
4. Restore Default.

### System sound selection
Use the Android ringtone/alarm picker to allow selection of available system sounds.

### Personal music selection
Use Android's document/audio picker to allow selection of the user's own audio files.

Use persisted URI permissions where supported. Do not request unnecessary broad storage permissions.

Save the selected URI and display the selected sound's name.

Ensure the chosen sound survives app restarts and is used by the existing game-exit alarm.

Reuse the existing audio controller. Do not create a duplicate alarm engine.

Handle unavailable files safely with a default fallback.

# PROTECTED SYSTEMS — DO NOT MODIFY UNNECESSARILY

These are already working and must remain intact:

- Fast betting and click execution.
- Existing recovery calculation formulas.
- Configured strategy and pattern detection.
- Signal qualification rules.
- Bet acceptance verification.
- Normal in-round manual and timed cash-out.
- Auto Cash Out configuration.
- Overlay and monitoring.
- Game identity and session recovery.
- Existing notifications and vibration.
- Existing UI outside the required alarm sound controls.

Do not slow down the working bet execution path. The settlement gate must block only when the previous outcome or authoritative stake is genuinely unresolved.

# MANDATORY IMPLEMENTATION AND VERIFICATION

After modifying the code:

**A. Show actual source changes**
- List every modified file.
- Identify the exact methods changed.
- Explain the actual defect corrected in each file.
- Show the important before/after logic.

**B. Verify betting scenarios**
- Confirmed loss → recovery stake updated → fresh signal → actual next bet uses recovery stake.
- Previous round unresolved → new signal → no bet.
- Confirmed win → correct progression restored.
- Unaccepted tap → no false settlement or progression change.
- Delayed crash evidence → previous round settled before another bet.
- UI stake, actual field stake, and submitted stake match.

**C. Verify alarm**
- Platform open: unarmed.
- Lobby open: unarmed.
- Actual game entered: armed.
- Unexpected exit: alarm rings.
- Return to monitored game: existing recovery works.

**D. Verify sound controls**
- System sound selection.
- Personal music selection.
- Preview.
- Persistence after restart.
- Actual alarm playback.
- Default fallback.

**E. Build**
Run the available Gradle build and relevant tests. Fix compilation errors caused by your modifications.

If a test cannot be performed, state that explicitly.

# FINAL DELIVERY REQUIREMENT

Do not respond with only an audit or instructions.

You must return the modified project source with the actual changes implemented.

The final response must state:

1. Files actually modified.
2. Changes actually implemented.
3. Tests actually executed and their results.
4. Any remaining limitations.
5. Confirmation that unrelated working systems were preserved.

**A response claiming that the work is complete without actual modified source files and a verifiable source diff is NOT an acceptable completion.**