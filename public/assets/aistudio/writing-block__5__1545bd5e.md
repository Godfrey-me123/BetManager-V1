# BETMANAGER — ADD AUTOMATIC GAME SESSION RECOVERY

## OBJECTIVE

Implement a new **Automatic Game Session Recovery** feature in the existing BetManager Android application.

The feature must recover a previously selected betting game when the user accidentally exits the game screen, gets logged out, or navigates away from the game while remaining inside the same betting platform.

This is an ADDITION to the existing application, not a replacement or redesign.

**STRICT REQUIREMENT: Keep every existing feature, strategy, betting system, recovery mechanism, UI, database operation, and automation workflow fully functional. Only add the new game session recovery capability and the minimum necessary integrations.**

---

## 1. INSPECT THE EXISTING APPLICATION FIRST

Before writing or modifying code, inspect the entire relevant project architecture.

Identify the existing implementation of:

- AccessibilityService and foreground application detection.
- Betting platform detection.
- Game screen detection.
- OCR and screen recognition.
- Game title and URL identification.
- Browser/WebView navigation handling, if present.
- Floating overlay and automation controls.
- AutomationEngine and betting execution.
- Existing Martingale and stake progression systems.
- Auto Cash Out configuration.
- Multiplier configuration.
- Existing session persistence and restoration.
- Existing start, stop, pause, and resume controls.

Use the existing classes, services, utilities, state managers, and database wherever possible.

Do not create duplicate systems that perform functions already implemented elsewhere.

Identify the precise event or detection point where BetManager knows that the previously selected betting platform is still in the foreground, but the previously active game is no longer present.

**That is the primary integration point for the new recovery trigger.**

Do not activate recovery from every screen-change event.

---

## 2. EXACT CONDITIONS FOR ACTIVATING RECOVERY

The new recovery logic must activate only when all the following conditions are satisfied:

1. A betting session was previously started.
2. A specific betting platform and game were already identified.
3. The betting platform is still detected in the foreground.
4. The previously selected game is no longer detected.
5. The existing session has not been intentionally stopped or cancelled.

Examples of situations that should trigger recovery:

- The user accidentally logs out but remains inside the betting platform.
- The user presses Back and exits the game screen.
- The user navigates to the platform homepage.
- The user opens another section within the same platform.
- The game screen disappears and the platform remains open.
- The platform returns to its lobby or game-selection screen.

### Situations that must NOT trigger recovery

- The user switches to another Android application.
- The user leaves the betting platform entirely.
- The platform application is closed.
- The user intentionally stops BetManager.
- The user has not started a betting session.
- The previously selected game is already open and functioning normally.

Do not confuse a temporary loading screen, animation, network delay, or normal game transition with a missing game.

Use suitable detection confirmation and timeout logic to avoid unnecessary recovery attempts.

---

## 3. SAVE THE ACTIVE GAME SESSION

When a betting session starts, preserve the information needed to recover it.

Reuse existing database entities and persistence mechanisms wherever possible.

The saved session should include:

- Betting platform/package identification.
- Previously selected game title.
- Full game URL or existing game navigation identifier, where available.
- Previous game identification information.
- Current betting session status.
- Selected strategy and its current state.
- Current Martingale stage.
- Consecutive confirmed losses.
- Exact next calculated stake.
- Original/base stake.
- Existing progression configuration.
- Multiplier configuration.
- Auto Cash Out ON/OFF state.
- Pending bet information.
- Pending settlement information.
- Last confirmed game round or crash identifier, where available.
- Session recovery status and last recovery attempt.

Persist important state immediately when it changes, rather than relying only on temporary memory.

Do not reset or overwrite existing session information during recovery.

---

## 4. AUTOMATIC GAME REOPENING

When the recovery trigger is confirmed:

**Step A — Identify the current screen**

Determine whether the user is:

- On the betting platform homepage.
- On the game lobby.
- On another platform page.
- On a login/authentication screen.
- On a loading or error screen.

Reuse existing OCR, AccessibilityService, and screen recognition tools.

**Step B — Recover the original game**

Use the safest available existing navigation method:

1. Reuse the saved full game URL when supported.
2. Otherwise, use the platform's existing game navigation or selection mechanism.
3. Use OCR and screen recognition to locate the previously selected game if necessary.
4. Reopen the same game, not a different game with a similar name.

Do not invent URLs or guess game navigation paths.

If the platform requires authentication, stop automatic navigation and allow the user to log in normally.

Never bypass authentication, security checks, CAPTCHA, or access restrictions.

**Step C — Confirm successful reopening**

Do not assume that clicking a game means it has opened successfully.

Verify:

- The correct platform is still active.
- The correct game is visible.
- The game has finished loading sufficiently.
- The game screen matches the previously selected game.

Only mark recovery successful after sufficient confirmation.

---

## 5. RESTORE THE PREVIOUS BETTING STATE

After successfully reopening the correct game, restore the previous configuration.

Restore:

- Selected strategy.
- Current progression mode.
- Exact Martingale stage.
- Exact next stake amount.
- Consecutive confirmed loss count.
- Original stake.
- Existing progression settings.
- Multiplier.
- Auto Cash Out ON/OFF configuration.
- Relevant pending bet and settlement information.

### Critical Martingale requirement

If the user was already recovering losses before interruption, BetManager must continue from that exact recovery stage.

Example:

- Initial stake: TZS 5.
- First confirmed loss: next stake becomes TZS 10.
- Second confirmed loss: next stake becomes TZS 20.
- User accidentally exits the game.
- BetManager recovers the original game.

The next valid betting opportunity must still use TZS 20, subject to the existing strategy and execution rules.

Do not return to TZS 5 simply because the game was reopened.

Do not count the interruption as a win or loss.

Do not calculate progression a second time for a previously settled round.

**Use the existing stake calculator and progression authority. Do not introduce another Martingale calculator.**

---

## 6. SAFE RESUMPTION

After game recovery:

1. Confirm the correct game is active.
2. Confirm that the game is ready for betting.
3. Reconcile any pending bet or settlement using existing logic.
4. Restore the existing betting configuration.
5. Return the automation system to its appropriate previous operational state.

Do not immediately place a bet merely because the game reopened.

The existing strategy must determine whether a betting opportunity is valid.

If the existing strategy requires a new signal, continue waiting for that signal.

If the existing continuous recovery mode is active, preserve its existing recovery obligation and rules.

Do not generate a new strategy signal simply because recovery succeeded.

Do not duplicate an already submitted bet.

---

## 7. HANDLE INTERRUPTIONS AND FAILED RECOVERY

Implement safe recovery handling for:

- Slow platform loading.
- Internet disconnection.
- Game unavailable.
- Login required.
- Game URL no longer valid.
- OCR recognition failure.
- Incorrect game detected.
- Repeated navigation failures.
- Platform maintenance or error pages.

Requirements:

- Retain the original session state.
- Do not reset progression.
- Avoid repeatedly clicking or navigating without confirmation.
- Use controlled retry intervals and a reasonable retry limit.
- Avoid creating multiple recovery processes.
- Allow the user to intervene when automatic recovery cannot continue.
- Resume recovery safely when the platform becomes available again.

If recovery cannot be completed, show a clear status through the existing floating overlay or notification mechanism.

Never report successful recovery without verifying the game.

---

## 8. INTEGRATION WITH EXISTING SYSTEMS

Reuse the existing:

- AccessibilityService.
- Foreground package detection.
- OCR engine.
- Game recognition logic.
- Game navigation tools.
- Floating overlay.
- AutomationEngine.
- StakeCalculator.
- StrategyEngine.
- Session persistence.
- Existing betting execution pipeline.

Do not create a second betting engine, second game detector, second stake calculator, or competing AccessibilityService.

The new recovery feature must not interfere with:

- Pink Strategy.
- Bet After Above 10x.
- Other existing strategies.
- Signal-based recovery.
- Continuous recovery.
- Martingale progression.
- Double, Add, Keep, and other existing progression settings.
- Existing Auto Cash Out functionality.
- Existing betting execution and settlement.
- Existing history and reporting.

All existing strategies must continue working exactly as before.

---

## 9. RECOVERY STATE AND DUPLICATE-PROTECTION

Implement a small, independent recovery state machine using the existing architecture where practical.

Suggested states:

- IDLE
- SESSION_ACTIVE
- GAME_MISSING
- RECOVERY_PENDING
- REOPENING_GAME
- VERIFYING_GAME
- RESTORING_SESSION
- READY_TO_RESUME
- RECOVERY_FAILED

These states describe the recovery process only. They must not replace the existing betting engine's states.

Enforce these protections:

- Only one recovery process per active session.
- Do not repeatedly reopen a game already being restored.
- Do not duplicate pending bets.
- Do not duplicate settlement processing.
- Do not change a confirmed loss into an unconfirmed loss.
- Do not reset an existing recovery obligation.
- Do not resume betting while the game identity is uncertain.

Make recovery operations idempotent wherever possible.

---

## 10. USER INTERFACE

Keep the existing UI intact.

Do not redesign the home screen, strategy screens, overlay, or settings.

Use the existing floating overlay or notification system to communicate recovery status.

Possible status messages:

- Game screen lost.
- Recovering previous game.
- Reopening selected game.
- Waiting for login.
- Verifying game.
- Restoring betting session.
- Game recovered.
- Recovery unsuccessful — user action required.

Do not add unnecessary buttons or settings if existing controls can handle the feature.

The user must retain control over starting, stopping, and resuming automation.

---

## 11. STRICT IMPLEMENTATION RULES

1. Preserve all existing working functionality.
2. Modify only files necessary for this feature.
3. Reuse existing classes and tools instead of duplicating them.
4. Do not replace the existing betting architecture.
5. Do not change strategy calculations or signal conditions.
6. Do not change existing progression formulas or limits.
7. Do not change existing database records unnecessarily.
8. If a database migration is required, make it backward-compatible.
9. Preserve existing user settings and saved sessions.
10. Do not remove existing functionality to simplify implementation.
11. Do not introduce arbitrary delays where existing event-driven detection is available.
12. Do not use aggressive repeated clicks or navigation.
13. Do not automatically place bets during game restoration.

---

## 12. TESTING AND ACCEPTANCE CRITERIA

Verify the new functionality against these scenarios:

**Test 1 — Accidental game exit**

- Start a betting session.
- Open the selected game.
- Exit to the platform homepage.
- Confirm that BetManager detects the missing game.
- Confirm that it reopens the same game.

**Test 2 — Navigation within platform**

- Start a session.
- Navigate to another section of the same platform.
- Confirm recovery activates only after the game is confirmed missing.

**Test 3 — Accidental logout**

- Start a session.
- Return to a login screen.
- Confirm that recovery waits for normal user authentication.
- Confirm that the original game session information remains saved.

**Test 4 — Martingale preservation**

- Start with TZS 5.
- Record two confirmed losses.
- Confirm the next stake is TZS 20.
- Exit the game.
- Recover the game.
- Confirm that the next valid bet still uses TZS 20.

**Test 5 — No false losses**

- Exit the game between rounds.
- Confirm that the interruption does not increment the loss counter.

**Test 6 — No duplicate betting**

- Interrupt the game while a bet is pending.
- Recover the game.
- Confirm that the existing pending bet is reconciled instead of placing another bet.

**Test 7 — Other applications**

- Switch to another Android application.
- Confirm that this new recovery logic does not activate.

**Test 8 — Normal operation**

- Keep the game open and running.
- Confirm that normal betting, signals, progression, settlement, and overlay operation remain unchanged.

**Test 9 — Existing recovery systems**

- Verify signal-based recovery still behaves exactly as before.
- Verify continuous recovery still behaves exactly as before.
- Confirm that neither recovery mechanism is reset or replaced by game session recovery.

---

## 13. FINAL DELIVERY REQUIREMENTS

After implementation:

1. List the exact files modified.
2. Explain where the new recovery trigger is connected.
3. Explain how the system distinguishes a missing game from leaving the betting platform.
4. Explain how the previous game is identified and reopened.
5. Explain how the exact Martingale state is preserved.
6. Explain how pending bets and settlements are protected against duplication.
7. Report which acceptance tests were actually performed.
8. Identify any platform-specific limitations that prevent reliable recovery.

Do not claim a test passed unless it was actually performed.

## FINAL INSTRUCTION

Implement this as a narrowly scoped extension to the existing BetManager application.

**The central trigger is:**

PREVIOUS BETTING SESSION ACTIVE + SAME BETTING PLATFORM STILL IN FOREGROUND + PREVIOUSLY SELECTED GAME NO LONGER DETECTED = START GAME SESSION RECOVERY.

Recover the original game, verify it, restore the previous betting state, and make the existing automation system ready to continue.

Everything else in BetManager must remain fully operational and unchanged.