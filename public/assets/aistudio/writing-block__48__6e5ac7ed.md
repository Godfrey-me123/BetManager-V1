# BETMANAGER — FEATURE: COMPLETE AND VERIFIED GAME AUTO CASH OUT CONTROL

## PRIMARY OBJECTIVE

Upgrade the existing Auto Cash Out functionality into a complete, reliable and verified system.

The app must be able to:

1. Detect the game's Auto Cash Out controls.
2. Open or select the correct game section containing those controls.
3. Detect the current ON/OFF state.
4. Automatically switch Auto Cash Out ON when required.
5. Edit the Auto Cash Out target multiplier.
6. Verify that the requested target was actually saved.
7. Display clear warning notifications when detection, activation, editing or verification fails.
8. Remember the verified configuration for the current game session and recheck it when necessary.

This feature controls the **external game's Auto Cash Out settings**, not BetManager's internal cashout logic.

Do not implement other upcoming features.

---

## PHASE 1 — INSPECT THE EXISTING IMPLEMENTATION

Before changing code, inspect the complete existing Auto Cash Out implementation.

Pay particular attention to:

- `AccessibilityController.kt`
- `AutoTouchDriver.kt`
- `BetSequence.kt`
- `AutomationEngine.kt`
- `ScreenEarnerAccessibilityService.kt`
- `CrashMonitorTracker.kt`
- `BetManagerViewModel.kt`
- Existing OCR and game-control detection classes.
- Existing settings, persistence and notification components.
- Game adapters and calibration components.

Search the entire project for:

- `gameAutoCashOutEnabled`
- `gameAutoCashOutTarget`
- `setVerifiedAutoCashOutTarget`
- Auto Cash Out switch detection.
- Auto Cash Out target detection.
- Existing game tab selection.
- Existing verification and warning handling.

Identify which methods are already functional, which are disconnected, which are incomplete and which conflict with one another.

Do not create duplicate implementations when an existing component can be corrected and reused.

Produce a short internal implementation map before modifying the source.

## PHASE 2 — DETECT AND SELECT THE CORRECT CONTROLS

The app must recognise that different games may display Auto Cash Out controls differently.

Some games hide these controls under an Auto tab, while others display them in a betting panel or settings section.

Implement the following behaviour:

1. Identify the active game and its betting interface.
2. Search for the Auto Cash Out control.
3. If hidden, identify the relevant tab or section.
4. Select the correct tab or section using verified game-control information.
5. Wait for the interface to update.
6. Detect the actual Auto Cash Out switch.
7. Detect its current state.
8. Detect the target multiplier input field.

Do not assume a fixed screen position or reuse Aviator coordinates for other games.

Use Accessibility information where available, supported by OCR and visual recognition when necessary.

If the app cannot confidently identify the correct controls, request manual calibration instead of guessing.

Never interact with a similarly named control belonging to another betting panel.

## PHASE 3 — AUTOMATICALLY TOGGLE AUTO CASH OUT ON

Implement reliable switch activation.

Required logic:

- If Auto Cash Out is already ON, leave it ON.
- If it is OFF, activate it.
- Wait for the interface to update.
- Read the switch state again.
- Confirm that it is actually ON.

Do not assume that tapping the switch means activation succeeded.

If the first attempt fails, allow a controlled retry using fresh detection.

Avoid repeatedly tapping a switch whose state is uncertain, because this could turn it OFF after it was successfully activated.

If activation cannot be verified, report the failure and block any betting operation that requires external Auto Cash Out.

Do not silently continue with Auto Cash Out OFF.

## PHASE 4 — EDIT THE TARGET MULTIPLIER

Connect and complete the existing target-setting implementation.

Requirements:

1. Read the current target multiplier.
2. Retrieve the desired target from the existing BetManager setting.
3. Select the correct target input field.
4. Clear the old value safely.
5. Enter the requested target.
6. Apply the value using the correct keyboard action or confirmation control.
7. Wait for the game interface to update.
8. Read the displayed value again.
9. Verify that the actual game value matches the requested value.

Handle decimal values correctly, including values such as:

- 1.50
- 1.80
- 2.00
- 2.50
- 3.00

Do not use string comparison alone if the game formats equivalent numeric values differently.

Validate the target before entering it. Reject empty, malformed, zero, negative or otherwise invalid values.

If the target cannot be edited or verified, show a clear warning and do not report success.

Connect the existing `setVerifiedAutoCashOutTarget()` method if it is suitable. If it is incomplete, repair it instead of creating a competing target-setting system.

## PHASE 5 — COMPLETE CONFIGURATION VERIFICATION

Create one authoritative configuration verification process.

Before reporting the game configuration as ready, confirm all of the following:

- Correct game identified.
- Correct betting panel identified.
- Correct Auto Cash Out section selected.
- Auto Cash Out switch detected.
- Auto Cash Out switch confirmed ON.
- Target field detected.
- Requested target entered.
- Actual displayed target read back.
- Actual target matches the requested target.

The configuration should have a clear verification result:

- NOT DETECTED
- NEEDS CALIBRATION
- CONFIGURING
- ENABLED
- TARGET VERIFIED
- READY
- VERIFICATION FAILED

Do not use READY unless all required checks have passed.

Do not treat an old successful configuration as proof that the current game interface is still configured correctly.

Recheck after:
- Switching games.
- Switching betting panels.
- Reopening the game.
- Changing the game layout or orientation.
- Detecting that the external setting has changed.
- Losing confidence in the detected controls.

Avoid unnecessary repeated configuration when the current settings are already verified.

## PHASE 6 — WARNING NOTIFICATIONS

Implement clear user notifications for important failures and changes.

Examples:

**Auto Cash Out not detected**
"Auto Cash Out control was not found. Open the game's Auto settings or calibrate the control."

**Wrong game panel**
"Auto Cash Out control could not be verified in the selected betting panel."

**Switch activation failed**
"Auto Cash Out could not be enabled. Automatic betting requiring this setting is paused."

**Target editing failed**
"Could not update the game's Auto Cash Out target. Please check the target field."

**Target mismatch**
"Auto Cash Out target verification failed. Requested: 2.00x. Detected: 1.50x."

**Configuration successful**
"Game Auto Cash Out enabled. Target verified: 2.00x."

**Configuration changed**
"The game's Auto Cash Out setting changed. Verification is required before continuing."

Notifications must be connected to real detection and verification results, not just attempted actions.

Use the existing notification architecture. Avoid creating duplicate notification managers.

Warnings should be visible in the app and use existing notification capabilities where appropriate. Prevent repeated identical warning notifications from flooding the user.

## PHASE 7 — BETTING SAFETY AND INTEGRATION

Integrate this feature with the existing betting sequence.

Rules:

1. Existing strategy logic remains responsible for authorising a bet.
2. Existing betting executor remains responsible for executing it.
3. Existing touch controller remains responsible for physical interactions.
4. Auto Cash Out configuration must not create a second betting executor.
5. Do not allow a bet that requires external Auto Cash Out when the required configuration is unverified.
6. Do not interfere with normal BET, CANCEL or CASHOUT behaviour.
7. Do not tap the shared game button to configure Auto Cash Out.
8. Never confuse external Auto Cash Out with BetManager's internal cashout controls.
9. Do not change stake progression, recovery calculations or strategy conditions.

If configuration fails, pause the affected betting operation and explain why. Do not falsely mark the game as configured.

## PHASE 8 — USER INTERFACE

Keep the existing design and improve only the relevant Auto Cash Out status presentation.

Display:

- Game name.
- Detected Auto Cash Out state.
- Requested target multiplier.
- Actual verified target multiplier.
- Configuration status.
- Last verification result.
- Clear warning when something is wrong.

Use simple status labels and existing UI components.

Do not redesign unrelated screens.

Do not add unnecessary settings or duplicate target inputs.

## PHASE 9 — TESTS AND VALIDATION

Add or update automated tests for:

1. Switch already ON.
2. Switch OFF and successfully enabled.
3. Switch activation fails.
4. Switch cannot be detected.
5. Auto tab initially hidden.
6. Correct tab selected and controls detected.
7. Correct target entered and verified.
8. Target remains unchanged.
9. Target entry fails.
10. Target read-back differs from requested value.
11. Decimal multiplier formatting.
12. Game panel changes.
13. Game changes.
14. Screen orientation or layout changes.
15. Repeated verification does not repeatedly toggle the switch.
16. Warning notification appears only for the corresponding real failure.
17. Betting is blocked when required configuration is unverified.
18. Existing normal betting and cashout behaviour remains intact.

Test both Accessibility-based detection and OCR/visual fallback where supported.

Do not claim real-game verification based only on mocked tests. Clearly separate automated test results from actual device/game testing.

## PHASE 10 — FINAL IMPLEMENTATION REPORT

After implementation, provide:

1. Root problems found in the original code.
2. Exact files modified.
3. Existing methods reused.
4. Methods repaired or newly added.
5. How game controls are detected.
6. How the correct Auto Cash Out section is selected.
7. How ON/OFF activation is verified.
8. How target editing and read-back verification work.
9. How warnings are triggered.
10. How failed configuration prevents unsafe betting.
11. Automated test results.
12. Build and compilation results.
13. Any remaining limitations requiring real-device testing.

If Gradle cannot download dependencies or tests cannot run, report the exact reason. Do not claim success without evidence.

---

## STRICT DEVELOPMENT RULES

- Inspect the current project before editing.
- Make targeted changes; do not rebuild the app.
- Preserve all unrelated features and existing user settings.
- Reuse the existing `AccessibilityController`, `AutoTouchDriver` and `BetSequence` architecture where appropriate.
- Do not introduce competing touch controllers, automation loops or betting executors.
- Do not use fixed coordinates as universal control locations.
- Do not treat an attempted tap as a successful action.
- Do not silently continue when required Auto Cash Out verification fails.
- Complete and test this feature before starting any other feature.
- Do not modify Safety Zone, Take More, Loss Protection or unrelated strategy logic.

**ACCEPTANCE CONDITION:** This feature is complete only when BetManager can detect the correct external game's Auto Cash Out controls, select the correct section, enable the switch when OFF, edit the target, read back and verify both settings, provide accurate warning notifications when something fails, and safely prevent dependent betting when configuration cannot be verified.