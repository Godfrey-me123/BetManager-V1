package com.example.data.engine

import com.example.data.model.CashOutMode
import com.example.data.model.GameRecoveryState
import com.example.service.GamePhase
import com.example.service.SwitchState

/**
 * Single primary user-facing system state shared by Home status pill and the floating BM bubble.
 */
enum class UiSystemState(
    val label: String,
    val colorArgb: Int
) {
    STOPPED("Stopped", 0xFF6B7280.toInt()),
    DISCONNECTED("Disconnected", 0xFFDC2626.toInt()),
    RECONNECTING("Reconnecting", 0xFFD97706.toInt()),
    FINDING_GAME("Finding Game", 0xFFD97706.toInt()),
    ACO_SETUP("ACO Setup", 0xFF2563EB.toInt()),
    WATCHING("Watching", 0xFF16A34A.toInt()),
    IN_ROUND("In Round", 0xFF7C3AED.toInt()),
    BLOCKED_SAFETY("Safety Blocked", 0xFFDC2626.toInt())
}

/**
 * Simplified 4-state user-facing Auto Cash Out chip derived from [AutoCashOutConfigStatus].
 * Raw engine enum names must never be rendered in user UI.
 */
enum class AcoChipState(val label: String) {
    OFF("Off"),
    SETUP("Setup…"),
    READY("Ready"),
    FIX_NEEDED("Fix needed")
}

data class AcoChipPresentation(
    val state: AcoChipState,
    val chipText: String,
    val shortReason: String
)

data class RecoveryStripPresentation(
    val baseText: String,
    val nextText: String,
    val losses: Int,
    val debtText: String,
    val hasDebt: Boolean,
    val debtJustCleared: Boolean
) {
    fun toHomeLine(): String =
        "Base $baseText → Next $nextText  ·  Losses $losses  ·  Debt $debtText"

    fun toOverlayLine(): String =
        "Base $baseText → Next $nextText  L:$losses  Debt $debtText"
}

/**
 * Pure presentation mapper ensuring Home, Overlay Bubble, Overlay Live/Settings, and Notifications
 * all render the exact same primary status, ACO chip, subtitle, and recovery strip semantics.
 */
object UiPresentationMapper {

    fun mapAcoChip(
        enabled: Boolean,
        status: AutoCashOutConfigStatus,
        switchState: SwitchState,
        requestedTarget: Double?,
        verifiedTarget: Double?,
        warning: String? = null
    ): AcoChipPresentation {
        if (!enabled) {
            return AcoChipPresentation(
                state = AcoChipState.OFF,
                chipText = "Off",
                shortReason = "Disabled"
            )
        }
        val targetsAgree = requestedTarget != null && verifiedTarget != null &&
            AutoCashOutEnforcer.targetsMatch(verifiedTarget, requestedTarget)

        // READY requires fresh verification: switch detected ON *and* a verified numeric target equal to
        // the requested target. The user's setting (enabled=true), a detected switch alone, or an
        // intermediate TARGET_VERIFIED state must never render as Ready.
        val isReady = status == AutoCashOutConfigStatus.READY &&
            switchState == SwitchState.ON &&
            targetsAgree
        if (isReady) {
            val readyLabel = "${AutoCashOutEnforcer.formatTarget(verifiedTarget!!)}×"
            return AcoChipPresentation(
                state = AcoChipState.READY,
                chipText = "Ready $readyLabel",
                shortReason = "Verified ON at $readyLabel"
            )
        }

        val isFixNeeded = switchState == SwitchState.OFF ||
            status == AutoCashOutConfigStatus.VERIFY_MISMATCH ||
            status == AutoCashOutConfigStatus.VERIFICATION_FAILED ||
            status == AutoCashOutConfigStatus.OVERLAY_OCCLUDED ||
            status == AutoCashOutConfigStatus.NEEDS_CALIBRATION

        if (isFixNeeded) {
            val reason = when {
                status == AutoCashOutConfigStatus.OVERLAY_OCCLUDED ->
                    "Overlay blocking ACO — move or hide it"
                switchState == SwitchState.OFF ->
                    "Game switch is OFF"
                status == AutoCashOutConfigStatus.VERIFY_MISMATCH ->
                    if (requestedTarget != null && verifiedTarget != null) {
                        "Target ${AutoCashOutEnforcer.formatTarget(verifiedTarget)}× ≠ ${AutoCashOutEnforcer.formatTarget(requestedTarget)}×"
                    } else {
                        "Target mismatch"
                    }
                status == AutoCashOutConfigStatus.NEEDS_CALIBRATION ->
                    "Controls need calibration"
                status == AutoCashOutConfigStatus.VERIFICATION_FAILED ->
                    "Could not verify target"
                !warning.isNullOrBlank() -> compactReason(warning)
                else -> "Check game ACO controls"
            }
            return AcoChipPresentation(
                state = AcoChipState.FIX_NEEDED,
                chipText = "Fix needed",
                shortReason = reason
            )
        }

        val setupReason = when (status) {
            AutoCashOutConfigStatus.TAB_NOT_ACTIVE -> "Opening Auto tab…"
            AutoCashOutConfigStatus.TREE_EMPTY -> "Scanning visually…"
            AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE -> "Low scan clarity — retrying"
            AutoCashOutConfigStatus.CONFIGURING,
            AutoCashOutConfigStatus.SWITCH_ENABLED,
            AutoCashOutConfigStatus.ENABLED -> "Enabling switch…"
            AutoCashOutConfigStatus.VERIFYING,
            AutoCashOutConfigStatus.TARGET_VERIFIED -> "Verifying target…"
            AutoCashOutConfigStatus.READY -> if (switchState == SwitchState.ON) {
                "Target not verified yet"
            } else {
                "Switch state unreadable — verifying"
            }
            AutoCashOutConfigStatus.SCAN_REQUIRED,
            AutoCashOutConfigStatus.NOT_DETECTED -> "Checking game controls…"
            else -> "Setting up…"
        }
        return AcoChipPresentation(
            state = AcoChipState.SETUP,
            chipText = "Setup…",
            shortReason = setupReason
        )
    }

    fun isOperationallyActive(
        serviceConnected: Boolean,
        isRunning: Boolean,
        isHeartbeatActive: Boolean,
        isSafetyStopped: Boolean,
        isPausedReconnecting: Boolean
    ): Boolean = serviceConnected && isRunning && isHeartbeatActive && !isSafetyStopped && !isPausedReconnecting

    fun resolveSystemState(
        serviceConnected: Boolean,
        isRunning: Boolean,
        isAlarmActive: Boolean,
        isSafetyStopped: Boolean,
        recoveryState: GameRecoveryState,
        cashOutMode: CashOutMode,
        acoChipState: AcoChipState,
        inRound: Boolean,
        isHeartbeatActive: Boolean = true,
        isPausedReconnecting: Boolean = false
    ): UiSystemState = when {
        isAlarmActive || isSafetyStopped -> UiSystemState.BLOCKED_SAFETY
        isPausedReconnecting && !isRunning -> UiSystemState.RECONNECTING
        !serviceConnected -> UiSystemState.DISCONNECTED
        !isRunning -> UiSystemState.STOPPED
        !isHeartbeatActive -> UiSystemState.RECONNECTING
        recoveryState.isInRecoveryFlow -> UiSystemState.FINDING_GAME
        cashOutMode == CashOutMode.GAME_ACO && acoChipState != AcoChipState.READY -> UiSystemState.ACO_SETUP
        inRound -> UiSystemState.IN_ROUND
        else -> UiSystemState.WATCHING
    }

    fun isInRound(
        phase: GamePhase,
        betLifecycleState: BetLifecycleState
    ): Boolean = phase == GamePhase.IN_FLIGHT ||
        betLifecycleState == BetLifecycleState.BET_DISPATCHED ||
        betLifecycleState == BetLifecycleState.BET_CONFIRMED ||
        betLifecycleState == BetLifecycleState.WAITING_FOR_RESULT

    fun isSafetyStopped(
        monitorStatusLabel: String,
        statusLine: String
    ): Boolean = monitorStatusLabel.equals("Safety Stopped", ignoreCase = true) ||
        statusLine.startsWith("Stopped (Safety):", ignoreCase = true)

    fun resolveSystemState(
        engineState: EngineUiState,
        cashOutMode: CashOutMode = resolvedMode(engineState.gameAutoCashOutEnabled, engineState.timedAutoCashOutEnabled)
    ): UiSystemState {
        val aco = mapAcoChip(
            enabled = cashOutMode == CashOutMode.GAME_ACO,
            status = engineState.gameAutoCashOutStatus,
            switchState = engineState.gameAutoCashOutState,
            requestedTarget = engineState.gameAutoCashOutRequestedTarget,
            verifiedTarget = engineState.gameAutoCashOutVerifiedTarget,
            warning = engineState.gameAutoCashOutWarning
        )
        return resolveSystemState(
            serviceConnected = engineState.serviceConnected,
            isRunning = engineState.isRunning,
            isAlarmActive = engineState.isAlarmActive,
            isSafetyStopped = engineState.isSafetyStopped || isSafetyStopped(engineState.monitorStatusLabel, engineState.statusLine),
            recoveryState = engineState.recoveryState,
            cashOutMode = cashOutMode,
            acoChipState = aco.state,
            inRound = isInRound(engineState.phase, engineState.betLifecycleState),
            isHeartbeatActive = engineState.isHeartbeatActive,
            isPausedReconnecting = engineState.isPausedReconnecting
        )
    }

    fun resolvedMode(
        gameAutoCashOutEnabled: Boolean,
        timedAutoCashOutEnabled: Boolean
    ): CashOutMode = when {
        gameAutoCashOutEnabled -> CashOutMode.GAME_ACO
        timedAutoCashOutEnabled -> CashOutMode.TIMED
        else -> CashOutMode.MANUAL
    }

    fun resolveShortSubtitle(
        uiState: UiSystemState,
        isAlarmActive: Boolean,
        activeAlarmTitle: String?,
        acoPresentation: AcoChipPresentation,
        rawStatusLine: String,
        isScanStale: Boolean,
        lastScanAgeMs: Long,
        debtJustCleared: Boolean = false,
        isRunning: Boolean = false,
        isHeartbeatActive: Boolean = true,
        handAutoBetEnabled: Boolean = false
    ): String {
        if (isAlarmActive) {
            return activeAlarmTitle?.takeIf { it.isNotBlank() }?.let { "Alarm: $it" }
                ?: "Tap Stop Alarm to silence"
        }
        if (isScanStale && uiState != UiSystemState.STOPPED && uiState != UiSystemState.DISCONNECTED) {
            val secs = (lastScanAgeMs / 1000L).coerceAtLeast(1L)
            return "Scan paused (${secs}s)"
        }
        if (debtJustCleared && (uiState == UiSystemState.WATCHING || uiState == UiSystemState.ACO_SETUP)) {
            return "Debt cleared — back to base stake"
        }
        return when (uiState) {
            UiSystemState.STOPPED -> if (handAutoBetEnabled) {
                "Monitoring off — Auto Bet paused"
            } else {
                "Tap Start to monitor"
            }
            UiSystemState.DISCONNECTED -> "Accessibility disconnected — tap to enable"
            UiSystemState.RECONNECTING -> when {
                isRunning && !isHeartbeatActive -> "Monitoring paused — restarting scan…"
                handAutoBetEnabled -> "Reconnecting — Auto Bet paused"
                else -> compactReason(rawStatusLine).ifBlank { "Reconnecting accessibility…" }
            }
            UiSystemState.BLOCKED_SAFETY -> {
                rawStatusLine
                    .removePrefix("Stopped (Safety):")
                    .trim()
                    .takeIf { it.isNotBlank() }
                    ?.let { compactReason(it) }
                    ?: "Safety limit reached"
            }
            UiSystemState.FINDING_GAME -> "Reconnecting to game…"
            UiSystemState.ACO_SETUP -> acoPresentation.shortReason
            UiSystemState.IN_ROUND -> {
                compactReason(rawStatusLine).ifBlank { "Round in flight" }
            }
            UiSystemState.WATCHING -> "Monitoring signals"
        }
    }

    fun buildRecoveryStrip(
        baseStake: Double,
        nextStake: Double,
        consecutiveLosses: Int,
        recoveryDeficit: Double,
        currency: String,
        debtJustCleared: Boolean = false
    ): RecoveryStripPresentation {
        val unit = currency.trim().ifBlank { "" }
        fun fmt(v: Double): String {
            val s = StakeCalculator.formatStake(v.coerceAtLeast(0.0))
            return if (unit.isNotBlank()) "$s $unit" else s
        }
        val cleanDeficit = if (recoveryDeficit > 0.01) recoveryDeficit else 0.0
        return RecoveryStripPresentation(
            baseText = fmt(baseStake),
            nextText = fmt(nextStake),
            losses = consecutiveLosses.coerceAtLeast(0),
            debtText = if (cleanDeficit > 0.0) fmt(cleanDeficit) else "0",
            hasDebt = cleanDeficit > 0.0,
            debtJustCleared = debtJustCleared && cleanDeficit == 0.0 && consecutiveLosses == 0
        )
    }

    private fun compactReason(raw: String): String {
        val trimmed = raw
            .replace(Regex("^WARNING:\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^Auto Cash Out READY[^—]*—\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^Game Auto Cash Out ON[^—]*—\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^Note:\\s*Game Auto Cash Out is OFF\\s*—\\s*", RegexOption.IGNORE_CASE), "")
            .trim()
        return if (trimmed.length <= 44) trimmed else trimmed.take(43).trimEnd() + "…"
    }
}

/**
 * Shared stabilizer for [UiSystemState] used by both Home and the floating BM bubble.
 * Suppresses brief non-hard ACO setup/detection flickers (NOT_DETECTED, TAB_NOT_ACTIVE,
 * TREE_EMPTY, SCAN_LOW_CONFIDENCE, VERIFYING, etc.) when previously WATCHING or IN_ROUND,
 * while applying hard failures (STOPPED, BLOCKED_SAFETY, FINDING_GAME, switch OFF,
 * VERIFY_MISMATCH, VERIFICATION_FAILED, OVERLAY_OCCLUDED, NEEDS_CALIBRATION) immediately.
 */
class UiSystemStateStabilizer(
    private val transientDropHoldMs: Long = DEFAULT_TRANSIENT_DROP_HOLD_MS,
    private val transientDropConsecutiveFrames: Int = DEFAULT_TRANSIENT_DROP_CONSECUTIVE_FRAMES
) {
    private var currentState: UiSystemState? = null
    private var pendingSetupSinceMs: Long = 0L
    private var pendingSetupFrames: Int = 0

    fun reset() {
        currentState = null
        pendingSetupSinceMs = 0L
        pendingSetupFrames = 0
    }

    fun resolveState(
        rawState: UiSystemState,
        acoChipState: AcoChipState,
        acoStatus: AutoCashOutConfigStatus,
        acoSwitchState: SwitchState,
        nowMs: Long
    ): UiSystemState {
        val isHardAcoFailure = acoSwitchState == SwitchState.OFF ||
            acoChipState == AcoChipState.FIX_NEEDED ||
            acoStatus == AutoCashOutConfigStatus.VERIFY_MISMATCH ||
            acoStatus == AutoCashOutConfigStatus.VERIFICATION_FAILED ||
            acoStatus == AutoCashOutConfigStatus.OVERLAY_OCCLUDED ||
            acoStatus == AutoCashOutConfigStatus.NEEDS_CALIBRATION

        val isTransientAcoMiss = currentState != null &&
            (currentState == UiSystemState.WATCHING || currentState == UiSystemState.IN_ROUND) &&
            rawState == UiSystemState.ACO_SETUP &&
            !isHardAcoFailure

        if (!isTransientAcoMiss) {
            currentState = rawState
            pendingSetupSinceMs = 0L
            pendingSetupFrames = 0
            return rawState
        }

        if (pendingSetupFrames == 0) {
            pendingSetupSinceMs = nowMs
        }
        pendingSetupFrames++
        val elapsed = (nowMs - pendingSetupSinceMs).coerceAtLeast(0L)
        if (pendingSetupFrames >= transientDropConsecutiveFrames && elapsed >= transientDropHoldMs) {
            currentState = rawState
            pendingSetupSinceMs = 0L
            pendingSetupFrames = 0
        }
        return currentState!!
    }

    companion object {
        const val DEFAULT_TRANSIENT_DROP_HOLD_MS = 1_800L
        const val DEFAULT_TRANSIENT_DROP_CONSECUTIVE_FRAMES = 3
    }
}

