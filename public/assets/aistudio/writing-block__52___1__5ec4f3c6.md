# BETMANAGER — GAME SESSION RECOVERY, AUTOMATIC SCREEN RETURN AND OVERLAY STABILITY

## REFERENCE PROJECT
betmanager (24).zip

## TARGET PROJECT
The current BetManager application.

## PRIMARY OBJECTIVE

Inspect the reference ZIP and current application.

Identify and reproduce the reference project's safe session-recovery, screen-navigation, game-identity detection and floating-overlay stability architecture where applicable.

The current application must preserve its existing features and configuration.

Make targeted changes only.

This task is separate from ACO implementation.

Do not modify the existing ACO configuration or verification logic.

---

## TASK 1 — GAME SCREEN DETECTION

Inspect:

- GameSessionRecoveryManager.kt
- ScreenEarnerAccessibilityService.kt
- AccessibilityController.kt
- GameAdapters.kt
- ScanScheduler.kt
- Relevant session models.
- Existing game identity detection components.

Identify how the application determines whether the selected game interface is visible.

Distinguish between:

- Correct game screen visible.
- Game application visible but wrong screen.
- Browser visible but wrong page.
- Game screen temporarily loading.
- Game screen unavailable.
- Accessibility information unavailable.
- Game identity uncertain.

Do not treat the application being open as proof that the correct game screen is visible.

Preserve the selected game identity.

## TASK 2 — SAFE SCREEN RECOVERY

Implement reliable recovery of the selected application screen.

Support:

- Standalone Android applications.
- Browser-based applications.
- Betting-platform interfaces.

Preserve existing session information when the screen changes.

Use only valid, previously saved navigation destinations.

Do not invent application package names or URLs.

If navigation cannot be verified, report the actual failure.

Do not treat a launch request, notification or navigation action as proof of successful recovery.

## TASK 3 — RECOVERY STATE MANAGEMENT

Use one authoritative recovery-state manager.

Inspect all existing recovery states and transitions.

Prevent:

- Permanent REOPENING_GAME states.
- Permanent VERIFYING_GAME states.
- Stale GAME_MISSING states.
- Duplicate recovery observers.
- Conflicting state writers.
- Recovery notifications that report success prematurely.
- Uncontrolled retry loops.

Ensure failed navigation attempts produce a recoverable failure state.

Use controlled retry timing and cancellation.

Preserve the user's original session state.

## TASK 4 — STOP AND CANCELLATION

An explicit user Stop command must:

- Cancel outstanding recovery operations.
- Cancel pending navigation attempts.
- Stop retry scheduling.
- Prevent unwanted screen reopening.
- Preserve stored session information.
- Leave the application in a consistent stopped state.

A delayed recovery callback must never override an explicit Stop command.

## TASK 5 — FLOATING OVERLAY STABILITY

Inspect:

- FloatingHandsOverlayManager.kt
- Overlay lifecycle components.
- AutomationEngine.kt
- Accessibility observers.
- Overlay refresh and rendering jobs.
- Relevant Android service lifecycle components.

Identify every state writer responsible for:

- Floating-hand visibility.
- Hand position.
- Hand label.
- Hand appearance.
- BM bubble visibility.
- Overlay attachment.
- Overlay recreation.

Correct conflicting state updates.

Requirements:

1. Floating overlays must not disappear during ordinary screen transitions.
2. Temporary accessibility failures must not unnecessarily destroy overlays.
3. Duplicate overlay instances must be prevented.
4. Repeated refresh jobs must not compete.
5. Existing user-selected hand positions must be preserved.
6. Screen orientation changes must be handled correctly.
7. Overlay recreation must not produce duplicate windows.
8. Service restarts must restore the appropriate saved overlay state.
9. Temporary loading screens must not cause repeated overlay destruction and recreation.
10. Existing UI appearance and functionality must remain intact.

Separate overlay lifecycle state from game-screen detection state.

## TASK 6 — SESSION PRESERVATION

Preserve:

- Selected game identity.
- Existing session identifiers.
- Existing user settings.
- Recovery history.
- Existing database records.
- Existing configuration.
- Existing ACO verification data.

Do not reset or recreate sessions simply because a screen temporarily disappears.

Do not modify database schemas unless a necessary, justified migration is identified.

## TASK 7 — DIAGNOSTICS

Add precise diagnostics for:

- Game screen disappearance.
- Game identity mismatch.
- Navigation destination resolution.
- Recovery attempt.
- Navigation dispatch.
- Navigation failure.
- Retry scheduling.
- Recovery cancellation.
- Actual screen visibility.
- Overlay attachment.
- Overlay recreation.
- Duplicate overlay prevention.
- Explicit Stop.

Include timestamps and session identifiers where appropriate.

Avoid repeatedly displaying generic errors.

## TASK 8 — REGRESSION TESTS

Test:

1. Temporary game-screen disappearance.
2. Wrong game screen detection.
3. Browser navigation failure.
4. Standalone application unavailable.
5. Failed navigation recovery.
6. Retry cancellation.
7. Explicit Stop during recovery.
8. Delayed callbacks after Stop.
9. Session preservation.
10. Duplicate overlay prevention.
11. Overlay visibility during screen transitions.
12. Orientation changes.
13. Accessibility service interruption.
14. Overlay restoration after service restart.
15. Existing ACO configuration preservation.
16. Existing unrelated application functionality.

## STRICT IMPLEMENTATION RULES

- Inspect before editing.
- Compare the reference and target projects.
- Reuse existing architecture where appropriate.
- Do not create duplicate recovery managers.
- Do not replace the entire overlay system unnecessarily.
- Do not modify ACO configuration.
- Do not change database records unnecessarily.
- Do not remove existing features.
- Do not silently change defaults.
- Do not claim tests passed unless executed.

## FINAL DELIVERABLE

Return a complete corrected Android project ZIP.

Include:

1. Root causes identified.
2. Exact files added.
3. Exact files modified.
4. Exact files preserved.
5. Corrected recovery-state transitions.
6. Overlay lifecycle corrections.
7. Regression test results.
8. Android build result.
9. Remaining limitations.

The final ZIP must retain the original project structure and be ready to open in Android Studio.