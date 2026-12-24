# BETMANAGER — INTEGRATE THREE INDEPENDENT BETTING SYSTEMS INTO THE EXISTING APP

## PRIMARY OBJECTIVE

Implement three connected but independently configurable systems in the existing BetManager Android application:

1. **Normal Betting System** — the existing betting engine and all its current behaviour.
2. **Take More** — an optional game-state-based stake enhancement system.
3. **Loss Protection** — an optional consecutive-loss protection and controlled betting-resumption system.

All three must connect to the existing application architecture, resources, data, ViewModels, repositories, strategy management, automation engine, accessibility services, stake calculation, balance tracking, settlement verification and UI.

This is an integration into the existing application, NOT a new application or a replacement betting engine.

**ABSOLUTE REQUIREMENT: Do not compromise, replace, simplify, remove, bypass or unintentionally change any currently working functionality.**

---

# PART 1 — SOURCE CODE INSPECTION BEFORE IMPLEMENTATION

Before making changes:

1. Inspect the complete existing project.
2. Identify the current source of truth for:
   - Betting decisions.
   - Strategy creation, editing, saving and selection.
   - Strategy evaluation and pattern detection.
   - Multiplier and colour classification.
   - Consecutive wins and losses.
   - Actual bet acceptance and settlement verification.
   - Current stake and base stake calculations.
   - Recovery progression.
   - Live game balance tracking.
   - Bet execution and accessibility gestures.
   - Session identification and game-exit recovery.
   - Settings persistence.
   - Dashboard and navigation.
3. Identify the existing screens and components where these new features belong.
4. Identify existing shared models, repositories, services, flows and event systems that should be reused.
5. Check for duplicate or competing implementations that could cause conflicting decisions.

Do not create duplicate systems where an existing reliable implementation can be extended.

Do not assume class names or file paths. Discover the actual project structure and use its existing naming conventions.

Before implementation, establish which existing components own each responsibility.

---

# PART 2 — NORMAL BETTING SYSTEM: PRESERVE EXISTING BEHAVIOUR

The normal betting system remains the foundation.

Preserve:

- All existing saved strategies.
- Strategy conditions and AND/OR relationships.
- Existing strategy selection and priority rules.
- Existing multiplier and colour classification.
- Existing stake progression.
- Existing balance-based stake calculations.
- Existing recovery progression.
- Existing bet placement and verification.
- Existing win/loss settlement rules.
- Existing daily limits and session rules.
- Existing game identification and monitoring.
- Existing alarms, notifications, overlays and settings.

Do not rewrite the existing strategy evaluator or betting engine simply to accommodate these features.

Do not change the behaviour of normal betting when both new features are disabled.

There must be one authoritative betting execution path. New features must provide inputs or constraints to that path rather than create competing bet-placement engines.

---

# PART 3 — FEATURE A: TAKE MORE

## 3.1 Purpose

Create a separate optional feature named **Take More**.

Its purpose is to monitor the current game's multiplier-colour behaviour and identify configurable conditions where a temporary increase in the normal calculated stake is permitted.

It is an additional stake-enhancement feature.

It is NOT a protection strategy.

It must NOT pause normal betting merely because its conditions have not qualified.

It must NOT decide whether the normal saved strategy should place a bet.

The existing strategy continues deciding when to bet. Take More only determines whether its configured stake enhancement is currently permitted.

## 3.2 Independent settings

Create a dedicated Settings section:

**Settings → Take More**

Include:

- Enable Take More toggle.
- Consecutive-low trigger.
- Number of qualifying pattern occurrences.
- Pattern selection and configuration.
- Stake increase percentage.
- Stake increase activation rules.
- Conditions that prevent or withdraw an increase.
- Number of confirmed wins before restoring normal stake.
- Reset and reactivation rules.
- Current Take More status.

All settings must be persisted using the existing settings architecture.

Disabling Take More must immediately prevent its stake adjustment from affecting new bets. It must not disable normal betting.

## 3.3 Pattern definitions

Use the existing multiplier-colour classification. Do not introduce another classifier.

Current colour interpretation:

- BLUE: multiplier below 2.00x.
- PURPLE: multiplier from 2.00x to below 10.00x.
- PINK: multiplier at or above 10.00x.

Support configurable patterns such as:

| Pattern name  |   | Exact sequence                     |
| ------------- | - | ---------------------------------- |
| 1 by 1        |   | PURPLE → BLUE                      |
| 1 by 2        |   | PURPLE → BLUE → BLUE               |
| 1 by 3        |   | PURPLE → BLUE → BLUE → BLUE        |
| 1 by 4        |   | PURPLE → BLUE → BLUE → BLUE → BLUE |
| Direct Purple |   | PURPLE                             |

The patterns must be configurable and extensible through the existing pattern/strategy infrastructure where practical.

Do not hard-code these as the only possible patterns.

Each pattern must have:

- Enable/disable toggle.
- Exact sequence.
- Required occurrence count.
- Current occurrence count.
- Qualification status.

## 3.4 Occurrence counting

The occurrence counter must be based on the configured observation cycle, not an hourly counter.

Allow configuration of how many consecutive BLUE/low results or other configured trigger conditions must happen before the Take More observation cycle begins.

Then count occurrences of each enabled pattern within that observation cycle.

Example:

- Consecutive-low trigger: 6.
- Pattern: 1 by 1.
- Required occurrences: 2.
- Observed occurrences: 2.

The configured pattern has now qualified as a Take More condition.

Another example:

- Consecutive-low trigger: 6.
- Pattern: 1 by 3.
- Required occurrences: 3.
- Observed occurrences: 2.

This pattern has not yet qualified.

Do not confuse a pattern occurrence with a betting result.

Use completed, distinct crash records. Never count the same crash twice because of repeated screen scans, OCR refreshes, accessibility callbacks or UI recompositions.

Respect game/session boundaries. Do not mix patterns from different games or sessions.

## 3.5 Favourable and avoidance conditions

Take More must support two separate groups of conditions.

**A. Conditions permitting an increase**

These are configurable pattern/occurrence conditions that allow the temporary stake enhancement.

**B. Conditions preventing an increase**

Allow the user to configure patterns or game-state conditions that make the current state unsuitable for increasing the stake.

When an avoidance condition is active:

- Do not apply a new Take More increase.
- If configured to withdraw an active increase, return to the current normal calculated stake safely.
- Do not reset the normal strategy.
- Do not alter the normal recovery progression.
- Do not mark an unconfirmed bet as a win or loss.

Allow the user to choose whether an avoidance condition merely blocks new increases or also withdraws an already active increase.

Pattern occurrence is observational information, not a guarantee of future results. Do not describe it as a prediction or guaranteed winning condition.

## 3.6 Stake enhancement

Add a configurable percentage increase.

Example:

- Normal calculated stake: 1.50 TSh.
- Take More adjustment: +20%.
- Temporary stake: 1.80 TSh.

Use the existing normal stake as the calculation base.

Formula:

Temporary stake = Current normal calculated stake × (1 + configured percentage / 100).

Do not compound increases repeatedly on top of an already increased stake.

The normal calculated stake must remain separately available and unchanged by the temporary adjustment.

Support configurable restoration after a specified number of confirmed wins.

Example:

- Take More increases stake by 20%.
- User configures restoration after 3 confirmed wins.
- BetManager counts only genuinely confirmed wins.
- After the third confirmed win, remove the temporary enhancement.
- Recalculate the normal stake using the latest verified balance and existing stake calculation rules.

Allow the user to configure whether the Take More increase remains active until the win threshold, is withdrawn by an avoidance condition, or is withdrawn when another configured reset condition occurs.

Never count missed, unconfirmed or unplaced bets as wins.

## 3.7 Take More dashboard

Add a Take More status area to the existing dashboard without replacing its current layout or information.

Display:

- Enabled/disabled.
- Current observation cycle.
- Consecutive-low count.
- Enabled pattern occurrence counts.
- Qualified patterns.
- Active avoidance conditions.
- Normal calculated stake.
- Temporary adjustment percentage.
- Actual effective stake.
- Confirmed wins remaining before restoration.
- Current feature state: Monitoring, Qualified, Increase Active, Increase Blocked or Restored.

All values must come from actual application state. No mock values.

---

# PART 4 — FEATURE B: LOSS PROTECTION

## 4.1 Purpose

Create another independent feature named **Loss Protection**.

This feature controls whether new betting is permitted after a configured number of consecutive confirmed losses.

It is separate from Take More.

It must not use Take More's pattern occurrence counts to decide whether protection can be released.

It must have its own selected recovery strategy.

## 4.2 Independent settings

Create:

**Settings → Loss Protection**

Include:

- Enable/disable toggle.
- Consecutive confirmed-loss threshold.
- Recovery strategy selector.
- Option to use an existing saved strategy.
- Option to create and save a dedicated protection strategy.
- Protection status.
- Current consecutive-loss count.
- Current selected recovery strategy.
- Waiting/resumption status.

Use the existing strategy creation, editing, storage and evaluation infrastructure.

Do not create a separate incompatible strategy format.

## 4.3 Loss counting

Only count a loss when the existing settlement system has established that an actual bet was placed and a real financial loss occurred.

Do not count:

- Missed bets.
- Unplaced bets.
- Unconfirmed taps.
- Unconfirmed outcomes.
- Timeouts without settlement evidence.
- Screen changes or game exits.
- Rounds where no actual stake was deducted.

Use the existing authoritative settlement result.

Default consecutive-loss threshold: 6.

Allow the user to change it.

A genuinely confirmed win resets the consecutive-loss counter according to the protection rules.

## 4.4 Protection activation

When the configured loss threshold is reached:

1. Immediately block new bet execution.
2. Cancel unexecuted queued bets safely.
3. Preserve any active or uncertain pending bet until its actual outcome is resolved.
4. Continue monitoring the game.
5. Continue collecting the data required by the selected protection strategy.
6. Display that Loss Protection is active.
7. Do not reset the existing stake progression or recovery state.

Protection must not terminate the app or unnecessarily stop its monitoring services.

## 4.5 Recovery strategy

The user must be able to:

- Select an existing saved strategy.
- Or create and save a dedicated Loss Protection strategy.

Only the selected or created Loss Protection strategy may authorize the recovery signal while protection is active.

Do not automatically use every saved normal strategy while protection is active.

Evaluate the selected strategy using the existing strategy evaluation engine and the actual configured conditions.

When the selected strategy qualifies:

- Release the protection block.
- Permit the existing betting engine to resume normal decision-making.
- Preserve the current stake and recovery progression.
- Do not force a bet simply because protection was released.
- The normal execution path must still verify the selected strategy's actual betting signal and all existing safety checks.

The selected strategy is a release/resumption condition. It must not become a second independent bet-placement engine.

After resumption, normal saved strategies operate according to the existing application rules.

## 4.6 Loss Protection dashboard

Display:

- Protection enabled/disabled.
- Current consecutive confirmed losses.
- Configured loss threshold.
- Selected recovery strategy.
- Protection state: Normal, Triggered, Monitoring, Recovery Signal Found or Released.
- Whether betting is currently blocked.
- Reason for the current state.

---

# PART 5 — INTEGRATION OF ALL THREE SYSTEMS

This section is critical.

The systems are independent in their configuration and responsibilities but must be coordinated through the existing authoritative betting engine.

Use the following responsibility separation:

| System          | Responsibility                                                   |
| --------------- | ---------------------------------------------------------------- |
| Normal Betting  | Decides when to bet using existing saved strategies              |
| Take More       | Determines whether a temporary stake enhancement is permitted    |
| Loss Protection | Determines whether new betting is currently blocked or permitted |

## 5.1 One authoritative effective-stake calculation

There must never be multiple components independently changing the actual stake.

Create or extend one authoritative stake-resolution point in the existing architecture.

It must resolve:

1. Existing normal calculated stake.
2. Existing normal recovery progression.
3. Take More adjustment, if enabled and qualified.
4. Existing game stake limits and all current safety constraints.

Loss Protection must block betting independently of the effective-stake calculation.

Do not allow Take More to override Loss Protection.

Do not allow Take More to change the base stake permanently.

Do not allow temporary adjustments to compound.

Do not allow a temporary adjustment to bypass existing stake validation, game limits or balance checks.

The final effective stake must be validated before the existing bet-placement process proceeds.

## 5.2 Required priority

Apply this order:

1. Verify the game/session is valid.
2. Verify there is no unresolved pending or uncertain bet.
3. Verify Loss Protection is not blocking betting.
4. Evaluate the existing normal strategy.
5. Calculate the normal stake using existing rules.
6. Apply the Take More adjustment only if its independent conditions qualify.
7. Validate the final stake against all existing safety constraints.
8. Execute through the existing bet execution and verification path.
9. Settle through the existing authoritative result tracking.

Do not bypass any existing execution checks.

## 5.3 Independent toggles

The following combinations must all work correctly:

| Normal | Take More | Protection | Expected behaviour                             |
| ------ | --------- | ---------- | ---------------------------------------------- |
| ON     | OFF       | OFF        | Existing normal behaviour                      |
| ON     | ON        | OFF        | Normal betting with optional stake enhancement |
| ON     | OFF       | ON         | Normal betting with loss protection            |
| ON     | ON        | ON         | Both independent features operate together     |
| OFF    | ON        | OFF        | No betting; Take More must not start betting   |
| OFF    | OFF       | ON         | No betting; protection cannot create bets      |

The normal betting system remains the foundation.

New feature toggles must not accidentally toggle or reset unrelated settings.

---

# PART 6 — CONNECT EACH FEATURE TO ITS EXISTING UI SECTION

Do not build a disconnected settings screen or duplicate navigation.

Inspect the existing navigation and Settings screen and integrate the following sections into their appropriate existing locations.

## 6.1 Settings navigation

Add separate entries:

- Normal Betting — retain existing section.
- Take More — new independent section.
- Loss Protection — new independent section.

Each section must have its own enable/disable control, configuration fields, save behaviour and validation.

Use the existing UI components, design system and settings persistence.

## 6.2 Take More Settings screen

Provide editable controls for:

- Enable Take More.
- Consecutive-low trigger.
- Pattern enable/disable.
- Pattern sequence.
- Required occurrence count for each pattern.
- Favourable conditions.
- Avoidance conditions.
- Whether avoidance blocks or withdraws an active increase.
- Stake increase percentage.
- Number of confirmed wins before restoration.
- Reset conditions.

Show a clear explanation of what each condition does.

Validate invalid, negative, empty or conflicting values.

Do not allow invalid settings to reach the betting engine.

## 6.3 Loss Protection Settings screen

Provide editable controls for:

- Enable Loss Protection.
- Consecutive-loss threshold.
- Recovery strategy selection.
- Existing saved strategy selection.
- Create a new dedicated protection strategy.
- Edit or replace the selected protection strategy.
- Save and validation feedback.

Clearly distinguish a normal strategy from the strategy assigned to Loss Protection.

Do not silently change the user's existing saved strategies.

## 6.4 Main dashboard

Integrate compact status cards or panels into the existing dashboard.

The user should be able to see:

**Normal Betting**

- Existing status and existing information.

**Take More**

- Feature status.
- Current pattern qualification.
- Current stake enhancement.
- Current effective stake.
- Wins remaining before restoration.

**Loss Protection**

- Feature status.
- Consecutive confirmed losses.
- Configured threshold.
- Selected recovery strategy.
- Whether betting is blocked.

Do not overload the dashboard with duplicate information.

Use expandable details or dedicated screens where necessary.

## 6.5 Live monitoring and overlay

If the existing live monitoring screen or floating overlay already displays game state, integrate only the most useful additional status information.

Do not create another overlay service.

Do not duplicate game names, round labels or existing information.

Keep the existing overlay controls and touch protections intact.

---

# PART 7 — PERSISTENCE AND SESSION SAFETY

Persist all user configuration through the existing settings/repository architecture.

Persist the necessary runtime state so that:

- App recreation does not silently disable either feature.
- A game exit does not erase confirmed loss counts.
- An accessibility interruption does not create a false reset.
- Reconnection does not duplicate pattern occurrences.
- A pending bet is not incorrectly settled or discarded.
- Take More does not apply its increase twice.
- Loss Protection does not release without its selected recovery condition.
- A restored normal stake is based on the latest verified balance.

Use game ID, session generation, round identity or the existing equivalent to prevent stale events from affecting a new game/session.

Define which runtime values survive an app restart and which reset only after a valid new session.

Never reset financial history or daily settled records merely because these features are enabled, disabled or reconfigured.

When a user disables a feature, stop applying its effects safely without deleting its saved configuration.

---

# PART 8 — SAFETY AND FAILURE HANDLING

Preserve every existing safety check.

In particular:

- Do not execute two bets for one round.
- Do not execute from stale strategy signals.
- Do not bypass fresh stake verification.
- Do not use stale accessibility field values as proof of the current stake.
- Do not interpret a tap callback as proof of bet acceptance.
- Do not count an unconfirmed outcome as a win or loss.
- Do not retry an uncertain bet blindly.
- Do not allow a feature to override an existing stop condition.
- Do not click known game exit controls during fallback gestures.
- Do not weaken game/session identity checks.
- Do not change existing gesture coordinates or execution safeguards without a separately justified need.

If any feature encounters invalid state, unavailable data or conflicting conditions, fail safely:

- Do not apply an unverified stake increase.
- Do not release Loss Protection without its valid selected-strategy signal.
- Do not place a bet when the authoritative state is uncertain.
- Record a useful diagnostic reason.
- Keep the application available for inspection.

---

# PART 9 — TESTING REQUIREMENTS

Add or extend tests using the project's existing testing framework.

Do not remove existing tests merely because the implementation changes.

Test each feature independently and then test their interaction.

### Normal betting regression

- Both new features disabled.
- Existing saved strategy still works.
- Existing stake progression is unchanged.
- Existing settlement remains unchanged.
- Existing balance calculations remain unchanged.

### Take More

- Feature disabled.
- One pattern occurrence below threshold.
- Pattern reaches required occurrence count.
- Multiple patterns qualify.
- Avoidance condition blocks an increase.
- Avoidance condition withdraws an increase when configured.
- Percentage adjustment is correct.
- Adjustment does not compound.
- Confirmed wins restore the normal stake at the configured threshold.
- Balance changes during temporary adjustment.
- Duplicate scans do not duplicate occurrences.
- New session does not inherit stale pattern occurrences.

### Loss Protection

- Six confirmed losses activate protection by default.
- Custom loss threshold works.
- Unconfirmed bet does not count.
- Missed bet does not count.
- Confirmed win resets the loss sequence correctly.
- Protection blocks new bets.
- Monitoring continues during protection.
- Selected recovery strategy qualifies.
- An unselected normal strategy cannot release protection.
- Release does not force a bet.
- Existing stake progression remains intact.
- App restart does not silently release protection.

### Combined behaviour

- Both features disabled.
- Take More only.
- Loss Protection only.
- Both enabled.
- Loss Protection blocks betting while Take More qualifies.
- Take More cannot override protection.
- Protection releases while Take More remains independently active.
- Effective stake is calculated only once.
- No duplicate bet execution.
- No stale events or stale pattern counts.
- No regression in existing betting behaviour.

---

# PART 10 — IMPLEMENTATION CONTROL

Implement this in the existing codebase using the smallest safe set of changes.

Do not:

- Rebuild the app.
- Replace the betting engine.
- Replace the strategy system.
- Replace the accessibility service.
- Create a parallel betting execution engine.
- Introduce mock data.
- Change unrelated UI or features.
- Delete existing functionality.
- Change existing database structures unnecessarily.
- Introduce duplicate sources of truth.
- Modify the normal stake progression merely to simplify Take More.
- Combine Take More and Loss Protection into one toggle or state machine.

Prefer extending existing models and services where safe.

If a new model or service is necessary, explain why it cannot safely be implemented through the existing architecture.

Use clear ownership boundaries and a single authoritative state for each responsibility.

If a requested integration conflicts with existing working logic, do not silently choose a behaviour. Identify the conflict and preserve the existing behaviour until a safe resolution is established.

---

# PART 11 — REQUIRED FINAL REPORT

After implementation, provide:

1. Exact files inspected.
2. Exact files modified.
3. New classes, models or services introduced and why.
4. Existing services and ViewModels reused.
5. Exact Settings navigation locations added.
6. Exact dashboard and live monitoring integration.
7. How the three systems share the existing betting engine.
8. How effective stake is calculated.
9. How confirmed wins and losses are counted.
10. How settings and runtime state are persisted.
11. Tests added or updated.
12. Tests actually executed and their results.
13. Build result, including any errors.
14. Any unimplemented requirements or unresolved conflicts.
15. Confirmation of whether normal betting behaviour was preserved, supported by regression test evidence.

Do not claim that a build or test passed unless it was actually executed and passed.

**FINAL ACCEPTANCE CONDITION:**

The application must retain its existing working normal betting behaviour. Take More and Loss Protection must be separately configurable, independently enabled or disabled, correctly connected to existing resources and UI, and coordinated through the existing authoritative betting and settlement infrastructure without competing with or bypassing it.
