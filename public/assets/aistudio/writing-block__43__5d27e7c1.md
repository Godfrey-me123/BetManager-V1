# BETMANAGER — FEATURE 1: DETECT AND ENABLE THE ACTUAL GAME AUTO CASH OUT SWITCH

## OBJECTIVE

Fix and complete the functionality that detects and enables the **Auto Cash Out switch inside the external game being controlled by BetManager**.

This is NOT the internal BetManager cashout setting or its automated cashout-hand functionality.

The objective is to make BetManager reliably identify the actual Auto Cash Out toggle in the game, determine its current state, and turn it ON when necessary.

Work exclusively on this feature.

## PHASE 1 — INSPECT EXISTING IMPLEMENTATION

Before changing code, inspect the complete existing implementation.

Investigate:

- `AutoTouchDriver`
- `BetSequence`
- `SwitchState`
- Game screen detection and OCR components.
- Accessibility service and node inspection.
- Existing visual recognition and touch-position detection.
- `gameAutoCashOutEnabled`
- Existing game Auto Cash Out configuration and verification methods.
- Any existing functions responsible for identifying game switches.

Inspect the actual call chain and determine why the app currently fails to identify or enable the external game's Auto Cash Out switch.

Do not assume existing functions work just because they exist.

Identify whether the failure is caused by:
- Incorrect control detection.
- OCR misidentification.
- Accessibility nodes not being available.
- Incorrect switch-state interpretation.
- Incorrect screen coordinates.
- Failure to switch to the Auto tab first.
- Incorrect touch execution.
- Missing post-tap verification.
- Conflicting screen interaction tasks.

Report the root cause internally before implementing the correction.

## PHASE 2 — IDENTIFY THE CORRECT GAME CONTROL

For Aviator, the Auto Cash Out switch is displayed inside the Auto tab.

The interface contains separate controls:

1. Bet tab.
2. Auto tab.
3. Auto Bet switch.
4. Auto Cash Out switch.
5. Auto Cash Out target multiplier field.
6. Main betting button.

The current task is specifically about item 4.

Requirements:

- Identify the Auto tab.
- Determine whether it is currently selected.
- If necessary, open the Auto tab.
- Wait until the Auto settings are visible.
- Re-scan the updated screen.
- Identify the actual Auto Cash Out label and its associated switch.
- Distinguish it from the Auto Bet switch.
- Do not identify controls using text recognition alone when their visual or accessibility association can be checked.

Never assume the Auto Cash Out switch is at a fixed position across all screen sizes.

## PHASE 3 — DETECT THE SWITCH STATE

Implement reliable ON/OFF state recognition.

Use the strongest available evidence in this order:

1. Android accessibility switch state, when exposed.
2. Accessibility node properties and descriptions.
3. Visual switch appearance and position.
4. OCR combined with visual context.

Do not assume that a switch is ON simply because its label is visible.

Do not confuse:
- The switch background colour.
- The switch thumb position.
- The Auto Cash Out label.
- The Auto Bet switch.
- The target multiplier field.

If the state cannot be established confidently, do not tap blindly. Retry detection using the existing recognition infrastructure and report an identifiable failure if it remains uncertain.

## PHASE 4 — ENABLE AUTO CASH OUT

Implement this exact behaviour:

1. Detect the Auto Cash Out switch.
2. Read its current state.
3. If already ON, do nothing.
4. If OFF, interact with the detected switch once.
5. Wait for the interface to update.
6. Detect the switch again.
7. Verify that it is now ON.
8. If it remains OFF, perform a controlled retry only after re-detecting its current state.
9. Stop after the configured safe retry limit.
10. Report failure if the switch cannot be verified ON.

Never repeatedly tap an already enabled switch.

Never tap the Auto Bet switch by mistake.

Never tap the main betting button as a substitute for enabling Auto Cash Out.

## PHASE 5 — COORDINATE SCREEN INTERACTIONS

BetManager already has betting, stake editing and other touch operations.

Do not create a competing touch controller.

Reuse the existing touch infrastructure and coordinate screen interactions so that:

- Only one task controls the relevant screen interaction at a time.
- A stale detection result cannot trigger a later tap.
- Touch locks are released after success, failure or timeout.
- Auto Cash Out configuration does not permanently block normal betting.
- Configuration is performed at an appropriate safe point before the next bet.
- Existing betting and cashout functionality remains intact.

Do not redesign or replace the existing betting engine.

## PHASE 6 — VERIFICATION AND LOGGING

Add focused diagnostic logs:

- Auto tab detected.
- Auto tab opened.
- Auto Cash Out switch detected.
- Detection method used.
- Initial switch state.
- Toggle requested.
- Touch executed.
- State after touch.
- Verification success or failure.
- Retry count and failure reason.

Do not log a successful toggle unless the actual game interface confirms that the switch is ON.

## PHASE 7 — TESTING

Test the following cases:

1. Auto tab already selected.
2. Bet tab selected and Auto tab needs opening.
3. Auto Cash Out initially OFF.
4. Auto Cash Out initially ON.
5. Auto Bet ON while Auto Cash Out is OFF.
6. Auto Bet OFF while Auto Cash Out is ON.
7. Screen scaling or layout changes.
8. Accessibility information unavailable.
9. OCR detection required.
10. First toggle attempt fails.
11. Game interface changes while detection is running.
12. Betting automation requests screen interaction during configuration.

Confirm that the correct switch is enabled without accidentally changing another control.

## STRICT SCOPE LIMIT

This task does NOT include:

- Editing the Auto Cash Out target multiplier.
- Changing the stake input.
- Changing internal BetManager cashout logic.
- Changing betting strategies.
- Changing stake progression.
- Implementing Safety Zone.
- Rebuilding game recognition.
- Replacing the existing touch architecture.

Those features will be handled in separate implementation tasks.

## FINAL DELIVERY REQUIREMENTS

- Modify only files necessary for this feature.
- Preserve all unrelated functionality.
- Build the project.
- Run relevant tests.
- Report the exact root cause.
- List exact modified files.
- Explain the detection and verification method.
- Provide actual test and build results.

**SUCCESS CONDITION: BetManager must correctly identify the external game's Auto Cash Out switch, turn it ON only when it is OFF, and independently verify that it is ON.**