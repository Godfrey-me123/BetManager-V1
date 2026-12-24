# BETMANAGER (17) — PROTECT GAME SESSION, BLOCK THE BETPAWA AVIATOR EXIT BUTTON, AND CONSOLIDATE STAKE OWNERSHIP

Inspect the exact existing project source before making changes.

This is a targeted reliability correction. Preserve all working betting behavior. Do not rebuild the app, redesign the UI, or change unrelated features.

## FIX 1 — PROTECT THE BETPAWA AVIATOR BOTTOM-LEFT X EXIT CONTROL

The bottom-left X in BetPawa Aviator is the game exit control. BetManager must never press it automatically.

1. Identify the X/close/exit control using accessibility text, content descriptions, view IDs, OCR and its actual screen bounds where available.
2. Add a central automated-click safety guard before any automated click or gesture is dispatched.
3. Reject automated touches targeting the identified game exit control, including its clickable parent or overlapping bounds.
4. Explicitly exclude labels and identifiers such as `X`, `close`, `exit`, `leave game`, `quit`, `back`, and corresponding close-icon identifiers from automatic recovery navigation.
5. Apply the guard to automatic BET execution, CASHOUT HAND execution, game recovery navigation, and every other automated touch path.
6. Do not use a blind hardcoded screen coordinate as the only protection. Detect the actual control and verify its bounds. If a potential exit control cannot be distinguished safely, do not tap that uncertain target.
7. Do not disable legitimate BET or CASHOUT controls. Do not interfere with the user's manual touches.
8. Never use GLOBAL_ACTION_BACK to navigate out of the game. Preserve existing keyboard-closing behavior, but only when an actual input-method window is detected.

## FIX 2 — FIND THE ACTUAL CAUSE OF PERIODIC GAME EXITS

The user reports that BetPawa Aviator sometimes exits after approximately 15, 30 or 60 minutes.

Do not assume the cause.

Audit:
- All automated tap and gesture dispatch paths.
- Stale calibrated coordinates and screen-layout changes.
- Recovery navigation target selection.
- Accessibility service interruptions and restarts.
- MainActivity lifecycle and task finishing.
- Browser navigation, page reloads, login expiration and platform session loss.
- Any scheduled task capable of stopping monitoring or closing the game.

Add focused diagnostic logging for every automated touch:
- Timestamp.
- Source function and action type.
- Target text, content description and view ID.
- Target bounds and actual tap coordinates.
- Current package, game and session.
- Whether the touch was accepted, dispatched or rejected by the safety guard.

Also log game disappearance, platform disappearance, browser reload, accessibility disconnection, recovery attempts and app lifecycle events.

Use these records to distinguish an accidental BetManager touch from a platform timeout or external interruption. Do not invent a cause when the evidence is insufficient.

## FIX 3 — RESTORE THE GAME SESSION WITHOUT LOSING RECOVERY PROGRESS

The existing `GameSessionRecoveryManager` and `AutomationEngine` restoration mechanisms must be preserved and corrected, not replaced.

1. Distinguish temporary game-screen exit from intentional BetManager shutdown.
2. When the user presses X inside BetPawa Aviator, preserve the active BetManager session and begin safe game recovery.
3. Preserve current stake, consecutive losses, recovery deficit, game identity, strategy settings, round identity and pending settlement records.
4. Reopen the previously selected game using the saved valid game URL or a verified matching game card.
5. Never click an uncertain navigation target.
6. If the platform requires login, wait for the user. Never automatically enter credentials or bypass authentication.
7. After reopening, synchronize the game and verify the current round before allowing betting.
8. Do not place a bet immediately after reconnecting. Wait for a genuinely new qualifying strategy signal.
9. Restore pending bets against their original rounds. Never convert a pending outcome into a win or loss just because the game disappeared.
10. Make recovery resilient to temporary network failure, browser reload, accessibility interruption and Android process termination.
11. Do not exhaust the existing four-attempt recovery limit in a few seconds. Use bounded backoff and continue safe recovery when appropriate, without creating duplicate loops.
12. Keep an explicit user-requested Stop or Exit distinguishable from an accidental game exit. Do not silently change the user's intentional stop behavior.

IMPORTANT: `MainActivity.onDestroy()` must not automatically treat every activity destruction or ordinary navigation event as a deliberate request to erase the betting session. Separate configuration changes, temporary activity destruction, process recreation and explicit user exit.

## FIX 4 — ONE AUTHORITATIVE STAKE SOURCE AND UPDATE PATH

Inspect `AutomationEngine.applyOutcome()`, `syncStakeWithConfig()`, `resetProgressionToBase()`, startup restoration, `start()`, `BetManagerRepository`, and `GameSessionSnapshot`.

The current project has one main progression calculator, but current stake is also copied into multiple state and persistence locations. Ensure these copies cannot compete.

Required architecture:

1. Keep `StakeCalculator` as the only stake calculation implementation.
2. Keep `AutomationEngine` as the owner of active stake progression.
3. Keep `applyOutcome()` as the only normal outcome-based progression operation.
4. Route legitimate manual reset and configuration synchronization through one serialized progression update path under the existing `progressionLock`.
5. Make one persisted progression record authoritative for current stake, consecutive losses and recovery deficit.
6. Treat any progression values duplicated in `GameSessionSnapshot` or UI state as synchronized snapshots, not independent authorities.
7. Startup and reconnection must restore the authoritative progression record consistently. Do not allow a stale session snapshot to overwrite a newer confirmed progression.
8. Save a confirmed outcome and its resulting progression reliably before publishing the completed transition.
9. Prevent concurrent settings callbacks, startup restoration, reconnect logic and settlement callbacks from overwriting each other's stake updates.
10. Never reset to base stake merely because the game disappeared, the app was recreated, the accessibility service restarted, or a screen was changed.
11. A confirmed loss advances progression once. A verified win applies the existing configured win behavior. An unverified result leaves progression unchanged.
12. Preserve the configured DOUBLE, ADD and KEEP behavior, limits, stop-after-loss settings and existing bet-time configuration snapshots.

Do not add another StakeCalculator, another progression manager, or another independent currentStake variable that controls actual bets.

## STRICT PRESERVATION RULES

Do not change:
- Betting strategy definitions or signal conditions.
- Bet timing, sequence timing or delays.
- Bet placement logic except for the central exit-control safety guard.
- Loss and win classification except where required to preserve existing verified outcomes.
- Martingale, ADD or KEEP formulas.
- Target multiplier or cashout behavior.
- Existing working BET HAND and CASHOUT HAND separation.
- Overlay layout, settings screens, alarms or unrelated notifications.

Do not work on Auto Cashout.

## REQUIRED TESTS

Add focused tests proving:

1. BetPawa bottom-left X is identified and automatically rejected.
2. A recovery navigation attempt cannot click X.
3. A stale coordinate overlapping X is rejected.
4. Normal BET and CASHOUT targets remain usable.
5. Temporary game exit preserves the session and recovery stake.
6. Reopening the game restores the correct game and pending bet.
7. App activity recreation does not erase an active session.
8. Explicit user Stop/Exit remains distinguishable from accidental game exit.
9. Recovery waits for a fresh qualifying signal after reopening.
10. Concurrent configuration updates and settlement cannot overwrite a newer stake.
11. A confirmed loss advances stake once, and an unverified outcome does not change it.
12. Repeated recovery events do not create duplicate monitoring loops.

Run the available unit tests and Gradle build. Report:
- Confirmed root causes.
- Suspected causes that still need device evidence.
- Exact files and functions changed.
- Tests actually executed and their results.
- Any remaining unverified behavior.

Make only the changes necessary for these requirements. Preserve all unrelated working functionality and the improved betting results from the current version.