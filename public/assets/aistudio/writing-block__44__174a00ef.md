# BETMANAGER — FEATURE 2: DETECT, EDIT AND VERIFY GAME AUTO CASH OUT TARGET

## OBJECTIVE

Implement reliable editing of the Auto Cash Out target multiplier inside the external game.

This is the actual game setting, not BetManager's internal automated cashout target.

The previous feature handles detecting and enabling the Auto Cash Out switch. This feature focuses exclusively on identifying, editing and verifying its target multiplier.

## PHASE 1 — INSPECT EXISTING CODE

Inspect the existing implementation before making changes.

Pay particular attention to:

- `AutoTouchDriver`
- `BetSequence`
- Existing game Auto Cash Out target settings.
- `gameAutoCashOutTarget`
- `setVerifiedAutoCashOutTarget()`
- OCR and visual recognition.
- Accessibility text-field detection.
- Existing stake input editing and verification methods.

Identify why the actual game's target multiplier cannot reliably be located or edited.

Reuse the existing stake-entry infrastructure where appropriate, but do not assume the stake field and multiplier field are the same control.

## PHASE 2 — IDENTIFY THE TARGET FIELD

For Aviator:

1. Open the Auto tab if necessary.
2. Confirm that the Auto Cash Out settings are visible.
3. Locate the Auto Cash Out target input associated with its switch.
4. Distinguish this input from:
   - Stake input.
   - Auto Bet controls.
   - Other numeric fields.
   - Close or reset X control.
   - Main betting button.

The target field may initially display a value such as 2.00.

Do not use a permanent screen coordinate as the only identification method.

Use accessibility information first where available, supported by OCR and visual detection.

## PHASE 3 — EDIT THE TARGET

Use the configured `gameAutoCashOutTarget` as the authoritative desired value.

Required sequence:

1. Detect the target input.
2. Read its current displayed value.
3. Compare it with the configured target.
4. If they match, do not edit.
5. If they differ, focus the correct input.
6. Select the existing value completely.
7. Enter the configured target multiplier.
8. Dismiss the numeric keyboard if necessary.
9. Read the displayed value again.
10. Verify that it matches the configured target.

Support decimal values correctly.

Examples:

- 1.50
- 1.80
- 2.00
- 2.50
- 3.00
- 5.00

Do not accidentally enter the target into the stake field.

## PHASE 4 — VERIFICATION AND RETRIES

Do not assume that a successful touch means the value was saved.

Verification must establish:

- Correct target input was selected.
- Old value was replaced.
- New value is displayed.
- Displayed value matches the configured target.
- The Auto Cash Out switch remains ON.

If verification fails:

1. Re-detect the target field.
2. Re-read its value.
3. Retry the edit within a safe configurable limit.
4. Stop if the control cannot be reliably identified.

Do not use endless retries.

Do not tap the Auto Cash Out switch unnecessarily during target editing.

## PHASE 5 — COORDINATE WITH EXISTING AUTOMATION

Reuse the existing touch controller.

Do not create another independent screen-interaction system.

Ensure that:

- Only one task performs screen gestures at a time.
- Target editing does not compete with stake editing.
- Target editing does not trigger the main BET button.
- Stale field coordinates are not reused after layout changes.
- Touch locks are released on every exit path.
- Normal betting resumes once target configuration is verified.

If the game is already in an active flight, do not perform configuration gestures that could interfere with cashout.

## PHASE 6 — LOGGING

Record:

- Configured target.
- Detected displayed target.
- Target input identification method.
- Field focus result.
- Old value.
- Entered value.
- Read-back value.
- Verification result.
- Retry count.
- Exact failure reason.

Do not report success without independent read-back verification.

## PHASE 7 — TESTING

Test:

1. Existing target already matches configuration.
2. Existing target differs from configuration.
3. Editing 2.00 to 1.50.
4. Editing 2.00 to 3.00.
5. Decimal entry and formatting.
6. Numeric keyboard behaviour.
7. Wrong field detection prevention.
8. Accessibility unavailable, requiring visual/OCR detection.
9. Failed field focus.
10. Failed first edit followed by successful retry.
11. Layout changes during editing.
12. Auto Cash Out switch remains ON after editing.

## STRICT SCOPE

Do not modify:

- Auto Cash Out switch detection and activation from Feature 1.
- Internal BetManager cashout execution.
- Stake progression.
- Betting strategies.
- Safety Zone.
- Main BET/CANCEL/CASHOUT execution logic.

Only make changes required for external game target multiplier editing.

## FINAL DELIVERY

Provide:

1. Root cause of target editing failure.
2. Exact files changed.
3. Implementation details.
4. Test results.
5. Build result.

**SUCCESS CONDITION: BetManager must enter the configured multiplier into the actual game's Auto Cash Out target field, read it back, and verify the correct value before considering configuration complete.**