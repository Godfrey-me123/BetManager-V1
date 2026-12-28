package com.example.data.engine

import com.example.data.model.LogCategory
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyNotificationType
import com.example.service.ActiveTabState
import com.example.service.AutoCashOutDiagnosticCode
import com.example.service.AutoTouchDriver
import com.example.service.ControlId
import com.example.service.NormalizedRoi
import com.example.service.OverlayInteractionController
import com.example.service.RectBounds
import com.example.service.ResolutionLevel
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.TargetResolutionBundle
import com.example.service.TargetSpecResolver
import com.example.service.ocr.OcrNumberParser
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

enum class AutoCashOutLifecycleState {
    UNAVAILABLE,
    NEEDS_VERIFICATION,
    CONFIGURING,
    VERIFYING,
    READY,
    FAILED_RETRYABLE
}

enum class AutoCashOutConfigStatus(val displayLabel: String) {
    NOT_DETECTED("Not Detected"),
    TREE_EMPTY("Tree Empty"),
    SCAN_REQUIRED("Scan Required"),
    TAB_NOT_ACTIVE("Tab Not Active"),
    NEEDS_CALIBRATION("Needs Calibration"),
    OVERLAY_OCCLUDED("Overlay Occluded"),
    SCAN_LOW_CONFIDENCE("Low Confidence"),
    CONFIGURING("Configuring"),
    SWITCH_ENABLED("Switch Enabled"),
    ENABLED("Enabled"),
    VERIFYING("Verifying"),
    TARGET_VERIFIED("Target Verified"),
    READY("Ready"),
    VERIFY_MISMATCH("Verify Mismatch"),
    VERIFICATION_FAILED("Verification Failed");

    val lifecycleState: AutoCashOutLifecycleState
        get() = when (this) {
            NOT_DETECTED, TREE_EMPTY, NEEDS_CALIBRATION, OVERLAY_OCCLUDED ->
                AutoCashOutLifecycleState.UNAVAILABLE
            SCAN_REQUIRED, TAB_NOT_ACTIVE, SCAN_LOW_CONFIDENCE, SWITCH_ENABLED, ENABLED ->
                AutoCashOutLifecycleState.NEEDS_VERIFICATION
            CONFIGURING ->
                AutoCashOutLifecycleState.CONFIGURING
            VERIFYING, TARGET_VERIFIED ->
                AutoCashOutLifecycleState.VERIFYING
            READY ->
                AutoCashOutLifecycleState.READY
            VERIFY_MISMATCH, VERIFICATION_FAILED ->
                AutoCashOutLifecycleState.FAILED_RETRYABLE
        }
}

enum class AutoCashOutNoticeKind {
    NOT_DETECTED,
    TREE_EMPTY,
    TAB_NOT_ACTIVE,
    OVERLAY_OCCLUDED,
    SCAN_LOW_CONFIDENCE,
    NEEDS_CALIBRATION,
    WRONG_PANEL,
    SWITCH_ACTIVATION_FAILED,
    TARGET_EDITING_FAILED,
    TARGET_MISMATCH,
    VERIFY_MISMATCH,
    CONFIG_SUCCESS,
    CONFIG_CHANGED
}

data class AutoCashOutNotice(
    val kind: AutoCashOutNoticeKind,
    val title: String,
    val message: String,
    val occurrenceKey: String,
    val isWarning: Boolean,
    val notificationType: StrategyNotificationType
)

data class AutoCashOutVerificationSnapshot(
    val gameId: String = "",
    val gameName: String = "",
    val packageName: String = "",
    val panelIndex: Int = 1,
    val panelBounds: RectBounds? = null,
    val viewportBounds: RectBounds? = null,
    val requestedEnabled: Boolean = false,
    val detectedState: SwitchState = SwitchState.UNREADABLE,
    val requestedTarget: Double? = null,
    val verifiedTarget: Double? = null,
    val status: AutoCashOutConfigStatus = AutoCashOutConfigStatus.NOT_DETECTED,
    val lastResultMessage: String = "Waiting for game screen",
    val warningMessage: String? = null,
    val evidenceSource: String = "NONE",
    val verifiedAtMs: Long = 0L,
    val needsCalibration: Boolean = false,
    val resolutionLevel: ResolutionLevel = ResolutionLevel.NONE,
    val activeTab: ActiveTabState = ActiveTabState.UNKNOWN,
    val occludedControls: Set<ControlId> = emptySet(),
    val confidence: Float = 0f,
    val orientation: Int = 0,
    val diagnosticCode: String? = null,
    val sessionGeneration: Long = 0L
) {
    val lifecycleState: AutoCashOutLifecycleState
        get() = status.lifecycleState
}

data class AutoCashOutCheckOutcome(
    val snapshot: AutoCashOutVerificationSnapshot,
    val notice: AutoCashOutNotice? = null,
    val isReadyToBet: Boolean = false
)

/**
 * Single authoritative verification state machine for the external game's built-in
 * Auto Cash Out switch and target multiplier. Completely separate from BetManager's
 * internal timed cashout feature.
 *
 * Uses the 3-level hybrid pipeline (Accessibility -> Visual OCR -> Calibrated Normalized ROI)
 * via [TargetSpecResolver], enforces overlay occlusion checks, tab awareness, deduplicated
 * diagnostic notifications, and never approves READY without verified ON state and matching target.
 */
class AutoCashOutVerificationManager {
    private var lastSnapshot: AutoCashOutVerificationSnapshot? = null
    private var verifiedSessionSnapshot: AutoCashOutVerificationSnapshot? = null
    private var lastSessionVerifiedAco: AutoCashOutVerificationSnapshot? = null
    private val emittedNoticeKeys = LinkedHashSet<String>()

    fun currentSnapshot(): AutoCashOutVerificationSnapshot? = lastSnapshot

    fun lastVerifiedSessionSnapshot(): AutoCashOutVerificationSnapshot? = lastSessionVerifiedAco

    fun hasMatchingSessionVerifiedTarget(
        config: StrategyConfig,
        gameId: String,
        packageName: String,
        sessionGeneration: Long = 0L
    ): Boolean {
        if (!config.gameAutoCashOutEnabled) return false
        val saved = lastSessionVerifiedAco ?: return false
        if (saved.detectedState != SwitchState.ON) return false
        if (sessionGeneration > 0L && saved.sessionGeneration != sessionGeneration) return false
        if (!AutoCashOutEnforcer.targetsMatch(saved.verifiedTarget, config.gameAutoCashOutTarget)) return false
        if (gameId.isNotBlank() && saved.gameId.isNotBlank() &&
            !gameId.equals("unknown", ignoreCase = true) &&
            !saved.gameId.equals("unknown", ignoreCase = true) &&
            !saved.gameId.equals(gameId, ignoreCase = true)
        ) {
            return false
        }
        if (packageName.isNotBlank() && saved.packageName.isNotBlank() &&
            !saved.packageName.equals(packageName, ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    fun reset() {
        lastSnapshot = null
        verifiedSessionSnapshot = null
        lastSessionVerifiedAco = null
        emittedNoticeKeys.clear()
    }

    fun invalidate(reason: String, clearSessionFallback: Boolean = false) {
        verifiedSessionSnapshot = null
        if (clearSessionFallback) {
            lastSessionVerifiedAco = null
        }
        val current = lastSnapshot
        lastSnapshot = (current ?: AutoCashOutVerificationSnapshot(
            gameId = "",
            gameName = "",
            packageName = "",
            panelIndex = 0,
            panelBounds = null,
            viewportBounds = null,
            requestedEnabled = true,
            detectedState = SwitchState.UNREADABLE,
            requestedTarget = null,
            verifiedTarget = null,
            status = AutoCashOutConfigStatus.SCAN_REQUIRED,
            lastResultMessage = reason,
            warningMessage = reason,
            evidenceSource = "INVALIDATED",
            verifiedAtMs = 0L,
            needsCalibration = false,
            resolutionLevel = ResolutionLevel.NONE,
            activeTab = ActiveTabState.UNKNOWN,
            occludedControls = emptySet(),
            confidence = 0f,
            orientation = 0
        )).copy(
            status = AutoCashOutConfigStatus.SCAN_REQUIRED,
            verifiedTarget = null,
            lastResultMessage = reason,
            warningMessage = reason
        )
    }

    /**
     * Pure read-only evaluation run on every screen scan (never taps or edits).
     * Distinguishes TREE_EMPTY, TAB_NOT_ACTIVE, OVERLAY_OCCLUDED, SCAN_LOW_CONFIDENCE,
     * NEEDS_CALIBRATION, VERIFY_MISMATCH, and NOT_DETECTED explicitly.
     */
    fun evaluateLiveScan(
        config: StrategyConfig,
        scan: ScreenMap,
        preferredBounds: RectBounds? = null,
        nowMs: Long = scan.timestampMs,
        calibratedRois: Map<ControlId, NormalizedRoi> = emptyMap(),
        overlayBounds: List<RectBounds> = emptyList(),
        autoTabSwitchEnabled: Boolean = true,
        currentOrientation: Int = 0,
        sessionGeneration: Long = 0L
    ): AutoCashOutCheckOutcome {
        val requestedEnabled = config.gameAutoCashOutEnabled
        val requestedTarget = config.gameAutoCashOutTarget.takeIf { requestedEnabled }
        val gameId = resolveGameId(scan)
        val gameName = scan.gameName.ifBlank { gameId.ifBlank { "Unknown game" } }
        val bundle = TargetSpecResolver.resolve(scan, calibratedRois, overlayBounds, currentOrientation)
        val switchResolved = bundle[ControlId.TOGGLE_AUTO_CASH_OUT]
        val inputResolved = bundle[ControlId.INPUT_ACO_VALUE]
        val autoTabResolved = bundle[ControlId.TAB_AUTO]
        val source = resolveEvidenceSource(scan, bundle)
        val detectedState = scan.autoCashOutState
        val detectedTarget = resolveDetectedTarget(scan)
        val conflict = AutoCashOutEnforcer.hasOcrAutoCashOutConflict(scan)
        val prevVerified = verifiedSessionSnapshot

        val contextChangeReason = prevVerified?.let {
            detectContextChangeReason(
                previous = it,
                gameId = gameId,
                packageName = scan.packageName,
                panelIndex = scan.usingHandIndex,
                panelBounds = preferredBounds,
                viewportBounds = scan.viewportBounds,
                requestedTarget = requestedTarget,
                currentOrientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
        }
        if (contextChangeReason != null) {
            verifiedSessionSnapshot = null
        }

        // Monitoring-only mode when user disabled external Auto Cash Out requirement.
        if (!requestedEnabled) {
            val status = when {
                !scan.gameWindowFound && !scan.treeEmpty -> AutoCashOutConfigStatus.NOT_DETECTED
                bundle.anyAutoCashOutOccluded -> AutoCashOutConfigStatus.OVERLAY_OCCLUDED
                scan.lowConfidenceAutoCashOut -> AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE
                bundle.activeTab == ActiveTabState.BET && autoTabResolved.isResolved -> AutoCashOutConfigStatus.TAB_NOT_ACTIVE
                detectedState == SwitchState.ON && detectedTarget != null -> AutoCashOutConfigStatus.TARGET_VERIFIED
                detectedState == SwitchState.ON -> AutoCashOutConfigStatus.SWITCH_ENABLED
                detectedState == SwitchState.OFF -> AutoCashOutConfigStatus.NOT_DETECTED
                scan.treeEmpty && !switchResolved.isResolved -> AutoCashOutConfigStatus.TREE_EMPTY
                else -> AutoCashOutConfigStatus.NOT_DETECTED
            }
            val msg = when {
                !scan.gameWindowFound && !scan.treeEmpty -> "Game screen not visible"
                bundle.anyAutoCashOutOccluded ->
                    "BetManager's floating window is covering the Auto Cash Out control. Move or hide the overlay."
                scan.lowConfidenceAutoCashOut ->
                    "Visual scan confidence is too low to verify Auto Cash Out safely."
                bundle.activeTab == ActiveTabState.BET && autoTabResolved.isResolved ->
                    "Auto Cash Out controls are in the Auto tab."
                detectedState == SwitchState.OFF -> "Game Auto Cash Out switch is OFF in $gameName"
                detectedState == SwitchState.ON && detectedTarget != null ->
                    "Game Auto Cash Out is ON (${AutoCashOutEnforcer.formatTarget(detectedTarget)}x)"
                detectedState == SwitchState.ON -> "Game Auto Cash Out is ON (target unreadable)"
                scan.treeEmpty && !switchResolved.isResolved ->
                    "Accessibility cannot read the game's internal controls. Switching to visual detection."
                else -> "Game Auto Cash Out switch not detected"
            }
            val warning = when {
                bundle.anyAutoCashOutOccluded -> msg
                scan.gameWindowFound && detectedState == SwitchState.OFF ->
                    "Game Auto Cash Out switch is currently OFF in the game."
                else -> null
            }
            val snap = AutoCashOutVerificationSnapshot(
                gameId = gameId,
                gameName = gameName,
                packageName = scan.packageName,
                panelIndex = scan.usingHandIndex,
                panelBounds = preferredBounds,
                viewportBounds = scan.viewportBounds,
                requestedEnabled = false,
                detectedState = detectedState,
                requestedTarget = null,
                verifiedTarget = detectedTarget.takeIf { detectedState == SwitchState.ON },
                status = status,
                lastResultMessage = msg,
                warningMessage = warning,
                evidenceSource = source,
                verifiedAtMs = nowMs,
                needsCalibration = false,
                resolutionLevel = switchResolved.source,
                activeTab = bundle.activeTab,
                occludedControls = bundle.occludedControls,
                confidence = switchResolved.confidence,
                orientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
            lastSnapshot = snap
            val notice = when {
                bundle.anyAutoCashOutOccluded -> buildNoticeOnce(
                    kind = AutoCashOutNoticeKind.OVERLAY_OCCLUDED,
                    title = "Auto Cash Out Covered by Overlay",
                    message = msg,
                    occurrenceKey = "aco_occluded_${gameId}_${scan.usingHandIndex}",
                    isWarning = true,
                    notificationType = StrategyNotificationType.MONITORING_ERROR
                )
                scan.gameWindowFound && detectedState == SwitchState.OFF -> buildNoticeOnce(
                    kind = AutoCashOutNoticeKind.CONFIG_CHANGED,
                    title = "Auto Cash Out is OFF",
                    message = "Game Auto Cash Out switch is OFF in $gameName.",
                    occurrenceKey = "aco_monitor_off_${gameId}_${scan.usingHandIndex}",
                    isWarning = true,
                    notificationType = StrategyNotificationType.MONITORING_ERROR
                )
                else -> null
            }
            if (!bundle.anyAutoCashOutOccluded) {
                emittedNoticeKeys.removeAll { it.startsWith("aco_occluded_${gameId}_") }
            }
            if (detectedState == SwitchState.ON) {
                emittedNoticeKeys.removeAll { it.startsWith("aco_monitor_off_${gameId}_") }
            }
            return AutoCashOutCheckOutcome(snap, notice, isReadyToBet = true)
        }

        // Required mode (config.gameAutoCashOutEnabled == true)
        if (!scan.gameWindowFound && !scan.treeEmpty && bundle.occludedControls.isEmpty()) {
            val snap = AutoCashOutVerificationSnapshot(
                gameId = gameId,
                gameName = gameName,
                packageName = scan.packageName,
                panelIndex = scan.usingHandIndex,
                panelBounds = preferredBounds,
                viewportBounds = scan.viewportBounds,
                requestedEnabled = true,
                detectedState = SwitchState.UNREADABLE,
                requestedTarget = requestedTarget,
                verifiedTarget = null,
                status = AutoCashOutConfigStatus.NOT_DETECTED,
                lastResultMessage = "Game screen not visible — Auto Cash Out unverified",
                warningMessage = "Auto Cash Out could not be detected because the game screen is not active.",
                evidenceSource = source,
                verifiedAtMs = nowMs,
                needsCalibration = false,
                resolutionLevel = ResolutionLevel.NONE,
                activeTab = bundle.activeTab,
                occludedControls = bundle.occludedControls,
                confidence = 0f,
                orientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
            lastSnapshot = snap
            return AutoCashOutCheckOutcome(snap, notice = null, isReadyToBet = false)
        }

        // Invalid target check
        if (!AutoCashOutEnforcer.isValidTarget(config.gameAutoCashOutTarget)) {
            val warn = "Requested Auto Cash Out target (${config.gameAutoCashOutTarget}) is invalid. Must be >= 1.01x."
            val snap = makeSnap(
                gameId, gameName, scan, preferredBounds, reqTarget = requestedTarget,
                status = AutoCashOutConfigStatus.VERIFY_MISMATCH, msg = warn, warn = warn,
                source = source, nowMs = nowMs, needsCalibration = false,
                bundle = bundle, switchResolved = switchResolved, orientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
            verifiedSessionSnapshot = null
            lastSnapshot = snap
            val notice = buildNoticeOnce(
                kind = AutoCashOutNoticeKind.TARGET_EDITING_FAILED,
                title = "Invalid Auto Cash Out Target",
                message = warn,
                occurrenceKey = "aco_invalid_target_${gameId}_${config.gameAutoCashOutTarget}",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            return AutoCashOutCheckOutcome(snap, notice, isReadyToBet = false)
        }

        // OCR conflict check
        if (conflict != null) {
            val warn = "Conflicting Auto Cash Out reading ($conflict). Pausing until detection agrees."
            val snap = makeSnap(
                gameId, gameName, scan, preferredBounds, reqTarget = requestedTarget,
                status = AutoCashOutConfigStatus.VERIFY_MISMATCH, msg = warn, warn = warn,
                source = source, nowMs = nowMs, needsCalibration = false,
                bundle = bundle, switchResolved = switchResolved, orientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
            verifiedSessionSnapshot = null
            lastSnapshot = snap
            val notice = buildNoticeOnce(
                kind = AutoCashOutNoticeKind.VERIFY_MISMATCH,
                title = "Auto Cash Out Verification Conflict",
                message = warn,
                occurrenceKey = "aco_conflict_${gameId}_${scan.usingHandIndex}_$conflict",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            return AutoCashOutCheckOutcome(snap, notice, isReadyToBet = false)
        }

        // Overlay occlusion check (MUST come before NOT_DETECTED or tab checks!)
        if (bundle.anyAutoCashOutOccluded) {
            val warn = "BetManager's floating window is covering the Auto Cash Out control. Move or hide the overlay."
            verifiedSessionSnapshot = null
            val snap = makeSnap(
                gameId, gameName, scan, preferredBounds, reqTarget = requestedTarget,
                status = AutoCashOutConfigStatus.OVERLAY_OCCLUDED, msg = warn, warn = warn,
                source = source, nowMs = nowMs, needsCalibration = false,
                bundle = bundle, switchResolved = switchResolved, orientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
            lastSnapshot = snap
            val notice = buildNoticeOnce(
                kind = AutoCashOutNoticeKind.OVERLAY_OCCLUDED,
                title = "Auto Cash Out Covered by Overlay",
                message = warn,
                occurrenceKey = "aco_occluded_${gameId}_${scan.usingHandIndex}",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            return AutoCashOutCheckOutcome(snap, notice, isReadyToBet = false)
        } else {
            emittedNoticeKeys.removeAll { it.startsWith("aco_occluded_${gameId}_") }
        }

        // Low OCR confidence check
        if (scan.lowConfidenceAutoCashOut) {
            val warn = "Visual scan confidence is too low to verify Auto Cash Out safely."
            verifiedSessionSnapshot = null
            val snap = makeSnap(
                gameId, gameName, scan, preferredBounds, reqTarget = requestedTarget,
                status = AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE, msg = warn, warn = warn,
                source = source, nowMs = nowMs, needsCalibration = false,
                bundle = bundle, switchResolved = switchResolved, orientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
            lastSnapshot = snap
            val notice = buildNoticeOnce(
                kind = AutoCashOutNoticeKind.SCAN_LOW_CONFIDENCE,
                title = "Low Visual Confidence",
                message = warn,
                occurrenceKey = "aco_low_conf_${gameId}_${scan.usingHandIndex}",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            return AutoCashOutCheckOutcome(snap, notice, isReadyToBet = false)
        }

        val targetMatches = AutoCashOutEnforcer.targetsMatch(detectedTarget, config.gameAutoCashOutTarget)
        val reqLabel = "${AutoCashOutEnforcer.formatTarget(config.gameAutoCashOutTarget)}x"

        // All checks pass in the live scan -> READY!
        val hasVerifiedAcoSwitch = switchResolved.isResolved
        val hasVerifiedAcoInput = inputResolved.isResolved &&
            (scan.autoCashOutTargetField != null || inputResolved.source == ResolutionLevel.CALIBRATED_ROI)

        // Never report READY from stale session fallback if the live scan does not verify BOTH
        // switch ON and a matching target multiplier on an identified ACO input control.
        if (detectedState == SwitchState.ON &&
            hasVerifiedAcoSwitch &&
            hasVerifiedAcoInput &&
            detectedTarget != null &&
            targetMatches &&
            bundle.activeTab != ActiveTabState.BET
        ) {
            val verifiedVal = detectedTarget
            val msg = "ACO fully verified ON (${AutoCashOutEnforcer.formatTarget(verifiedVal)}x)."
            val snap = AutoCashOutVerificationSnapshot(
                gameId = gameId,
                gameName = gameName,
                packageName = scan.packageName,
                panelIndex = scan.usingHandIndex,
                panelBounds = preferredBounds,
                viewportBounds = scan.viewportBounds,
                requestedEnabled = true,
                detectedState = SwitchState.ON,
                requestedTarget = config.gameAutoCashOutTarget,
                verifiedTarget = verifiedVal,
                status = AutoCashOutConfigStatus.READY,
                lastResultMessage = msg,
                warningMessage = null,
                evidenceSource = source,
                verifiedAtMs = nowMs,
                needsCalibration = false,
                resolutionLevel = switchResolved.source,
                activeTab = ActiveTabState.AUTO,
                occludedControls = emptySet(),
                confidence = maxOf(switchResolved.confidence, inputResolved.confidence),
                orientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
            val wasNotReady = prevVerified == null || prevVerified.status != AutoCashOutConfigStatus.READY || contextChangeReason != null
            verifiedSessionSnapshot = snap
            lastSessionVerifiedAco = snap
            lastSnapshot = snap
            clearRecoveryNoticeKeys(gameId)
            val notice = if (wasNotReady) {
                buildNoticeOnce(
                    kind = AutoCashOutNoticeKind.CONFIG_SUCCESS,
                    title = "Auto Cash Out Ready",
                    message = msg,
                    occurrenceKey = "aco_ready_${gameId}_${scan.usingHandIndex}_${AutoCashOutEnforcer.formatTarget(verifiedVal)}",
                    isWarning = false,
                    notificationType = StrategyNotificationType.AUTOMATION_ACTION
                )
            } else {
                null
            }
            return AutoCashOutCheckOutcome(snap, notice, isReadyToBet = true)
        }

        // External drift / specific explicit diagnostic states
        val driftedFromReady = prevVerified?.status == AutoCashOutConfigStatus.READY && contextChangeReason == null
        val isSwitchOff = detectedState == SwitchState.OFF
        val isSwitchOnWrongTarget = detectedState == SwitchState.ON && !targetMatches
        val isTabNotActive = bundle.activeTab == ActiveTabState.BET ||
            (detectedState == SwitchState.UNREADABLE && autoTabResolved.isResolved && !switchResolved.isResolved)
        val isTreeEmpty = scan.treeEmpty && !switchResolved.isResolved && !autoTabResolved.isResolved
        val isOrientationMismatch = bundle.orientationMismatchRois.isNotEmpty() && !switchResolved.isResolved
        val isLayoutOrOrientationContextChange = contextChangeReason?.let {
            it.contains("orientation", ignoreCase = true) || it.contains("layout", ignoreCase = true)
        } == true
        val isNeedsCalib = isOrientationMismatch ||
            (detectedState == SwitchState.UNREADABLE && switchResolved.isResolved) ||
            (scan.gameWindowFound && !switchResolved.isResolved && !autoTabResolved.isResolved && !isTreeEmpty && scan.ocrEvidence != null)

        val status = when {
            isSwitchOnWrongTarget && detectedTarget != null -> AutoCashOutConfigStatus.VERIFY_MISMATCH
            isSwitchOnWrongTarget -> AutoCashOutConfigStatus.SWITCH_ENABLED
            isSwitchOff -> AutoCashOutConfigStatus.VERIFY_MISMATCH
            isTabNotActive -> AutoCashOutConfigStatus.TAB_NOT_ACTIVE
            isTreeEmpty -> AutoCashOutConfigStatus.TREE_EMPTY
            isLayoutOrOrientationContextChange -> AutoCashOutConfigStatus.SCAN_REQUIRED
            isNeedsCalib -> AutoCashOutConfigStatus.NEEDS_CALIBRATION
            else -> AutoCashOutConfigStatus.NOT_DETECTED
        }

        val detLabel = detectedTarget?.let { "${AutoCashOutEnforcer.formatTarget(it)}x" } ?: "unreadable"
        val warning = when {
            driftedFromReady && isSwitchOff -> "ACO switch found but OFF (turned OFF externally in $gameName) — retry scheduled."
            driftedFromReady && isSwitchOnWrongTarget ->
                "Target field found but value incorrect (changed externally). Requested: $reqLabel. Detected: $detLabel. Retry scheduled."
            contextChangeReason != null -> "$contextChangeReason — refreshing and re-verifying Auto Cash Out."
            isSwitchOff -> "ACO switch found but OFF in $gameName — retry scheduled."
            isSwitchOnWrongTarget && detectedTarget != null ->
                "Target field found but value incorrect. Requested: $reqLabel. Detected: $detLabel. Retry scheduled."
            isSwitchOnWrongTarget -> "ACO switch is ON, but target field not found / unreadable — refreshing and retrying."
            isTabNotActive && !autoTabSwitchEnabled ->
                "Auto Cash Out controls are in the Auto tab. Select the Auto tab or enable automatic tab selection."
            isTabNotActive ->
                "Auto Cash Out controls are in the Auto tab. Switching to Auto tab — retry scheduled."
            isTreeEmpty ->
                "ACO switch not found (incomplete accessibility tree). Switching to visual OCR — retry scheduled."
            isOrientationMismatch ->
                "Screen orientation or layout changed. Recalculating Auto Cash Out bounds — retry scheduled."
            isNeedsCalib ->
                "ACO switch not found or unreadable in $gameName — refreshing detection and retrying."
            else -> "ACO switch not found on screen in $gameName — retry scheduled."
        }

        verifiedSessionSnapshot = null
        val snap = makeSnap(
            gameId, gameName, scan, preferredBounds, reqTarget = config.gameAutoCashOutTarget,
            status = status, msg = warning, warn = warning, source = source, nowMs = nowMs,
            needsCalibration = isNeedsCalib, bundle = bundle, switchResolved = switchResolved,
            orientation = currentOrientation,
            sessionGeneration = sessionGeneration
        )
        lastSnapshot = snap

        val notice = when {
            driftedFromReady || contextChangeReason != null -> buildNoticeOnce(
                kind = AutoCashOutNoticeKind.CONFIG_CHANGED,
                title = "Auto Cash Out Configuration Changed",
                message = warning,
                occurrenceKey = "aco_changed_${gameId}_${scan.usingHandIndex}_${detectedState.name}_$detLabel",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            isSwitchOff -> buildNoticeOnce(
                kind = AutoCashOutNoticeKind.SWITCH_ACTIVATION_FAILED,
                title = "Auto Cash Out Switch is OFF",
                message = warning,
                occurrenceKey = "aco_off_${gameId}_${scan.usingHandIndex}",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            isSwitchOnWrongTarget && detectedTarget != null -> buildNoticeOnce(
                kind = AutoCashOutNoticeKind.VERIFY_MISMATCH,
                title = "Auto Cash Out Target Mismatch",
                message = warning,
                occurrenceKey = "aco_mismatch_${gameId}_${scan.usingHandIndex}_${reqLabel}_$detLabel",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            isTabNotActive -> buildNoticeOnce(
                kind = AutoCashOutNoticeKind.TAB_NOT_ACTIVE,
                title = "Auto Tab Not Active",
                message = warning,
                occurrenceKey = "aco_tab_inactive_${gameId}_${scan.usingHandIndex}_$autoTabSwitchEnabled",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            isTreeEmpty -> buildNoticeOnce(
                kind = AutoCashOutNoticeKind.TREE_EMPTY,
                title = "Switching to Visual Detection",
                message = warning,
                occurrenceKey = "aco_tree_empty_${gameId}_${scan.usingHandIndex}",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            isNeedsCalib -> buildNoticeOnce(
                kind = AutoCashOutNoticeKind.NEEDS_CALIBRATION,
                title = "Auto Cash Out Needs Calibration",
                message = warning,
                occurrenceKey = "aco_calib_${gameId}_${scan.usingHandIndex}_${isOrientationMismatch}",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
            else -> buildNoticeOnce(
                kind = AutoCashOutNoticeKind.NOT_DETECTED,
                title = "Auto Cash Out Not Detected",
                message = warning,
                occurrenceKey = "aco_missing_${gameId}_${scan.usingHandIndex}",
                isWarning = true,
                notificationType = StrategyNotificationType.MONITORING_ERROR
            )
        }
        return AutoCashOutCheckOutcome(snap, notice, isReadyToBet = false)
    }

    /**
     * Authoritative pre-bet configuration & verification sequence.
     * Uses hybrid 3-level resolution (Accessibility -> Visual OCR -> Calibrated Normalized ROI),
     * blocks on OVERLAY_OCCLUDED / SCAN_LOW_CONFIDENCE / disabled auto-tab switch,
     * switches to Auto tab when permitted, toggles switch ON safely (no blind double-taps),
     * clears/enters/confirms target multiplier (including 1.10..999.99), verifies numerically,
     * and marks READY only after every single check passes.
     */
    suspend fun ensureConfiguredAndVerified(
        config: StrategyConfig,
        scan: ScreenMap,
        preferredBounds: RectBounds?,
        driver: AutoTouchDriver,
        scanWithPanel: (suspend (RectBounds?) -> ScreenMap)? = null,
        nowMs: Long = scan.timestampMs,
        calibratedRois: Map<ControlId, NormalizedRoi> = emptyMap(),
        overlayBounds: List<RectBounds> = emptyList(),
        autoTabSwitchEnabled: Boolean = true,
        currentOrientation: Int = 0,
        overlayController: OverlayInteractionController? = null,
        sessionGeneration: Long = 0L,
        isSessionCurrent: () -> Boolean = { true },
        onLog: suspend (LogCategory, String, String) -> Unit = { _, _, _ -> }
    ): AutoCashOutCheckOutcome {
        if (!config.gameAutoCashOutEnabled) {
            return evaluateLiveScan(
                config = config,
                scan = scan,
                preferredBounds = preferredBounds,
                nowMs = nowMs,
                calibratedRois = calibratedRois,
                overlayBounds = overlayBounds,
                autoTabSwitchEnabled = autoTabSwitchEnabled,
                currentOrientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
        }
        if (!isSessionCurrent()) {
            val staleBundle = TargetSpecResolver.resolve(scan, calibratedRois, overlayBounds, currentOrientation)
            val staleSnap = makeSnap(
                gameId = resolveGameId(scan),
                gameName = scan.gameName.ifBlank { "Unknown game" },
                scan = scan,
                preferredBounds = preferredBounds,
                reqTarget = config.gameAutoCashOutTarget,
                status = AutoCashOutConfigStatus.SCAN_REQUIRED,
                msg = "Session changed — aborting stale Auto Cash Out setup",
                warn = "Session changed before Auto Cash Out configuration started",
                source = "STALE_SESSION",
                nowMs = nowMs,
                needsCalibration = false,
                bundle = staleBundle,
                switchResolved = staleBundle[ControlId.TOGGLE_AUTO_CASH_OUT],
                orientation = currentOrientation,
                sessionGeneration = sessionGeneration
            )
            return AutoCashOutCheckOutcome(staleSnap, notice = null, isReadyToBet = false)
        }

        val gameId = resolveGameId(scan)
        val gameName = scan.gameName.ifBlank { gameId.ifBlank { "Unknown game" } }
        val reqTarget = config.gameAutoCashOutTarget
        val reqLabel = "${AutoCashOutEnforcer.formatTarget(reqTarget)}x"

        var workingScan = scan
        var activeOverlayBounds = overlayBounds
        var didTempHideOverlay = false
        var overlayRestoreDiagnostic: String? = null

        suspend fun ensureOverlayClearFor(targetBounds: RectBounds?, blockCode: AutoCashOutDiagnosticCode): AutoCashOutCheckOutcome? {
            val checkBundle = TargetSpecResolver.resolve(workingScan, calibratedRois, activeOverlayBounds, currentOrientation)
            val liveOverlaps = overlayController?.overlappingBounds(targetBounds).orEmpty()
            val hitsTarget = if (targetBounds != null && !targetBounds.isEmpty) {
                liveOverlaps.isNotEmpty() ||
                    TargetSpecResolver.isOverlayOccluding(targetBounds, (activeOverlayBounds + workingScan.excludedOverlayBounds).distinct())
            } else {
                liveOverlaps.isNotEmpty() || checkBundle.anyAutoCashOutOccluded
            }
            if (!hitsTarget) return null

            if (overlayController != null && overlayController.hideTemporarily(targetBounds)) {
                didTempHideOverlay = true
                activeOverlayBounds = emptyList()
                workingScan = workingScan.copy(
                    excludedOverlayBounds = emptyList(),
                    occludedControls = emptySet()
                )
                onLog(
                    LogCategory.STAKE,
                    "ACO_OVERLAY_TEMP_HIDDEN",
                    "reason=${blockCode.name} targetBounds=$targetBounds priorOverlaps=$liveOverlaps"
                )
                return null
            }

            onLog(
                LogCategory.STAKE,
                "ACO_SWITCH_OCCLUDED",
                "reason=${blockCode.name} targetBounds=$targetBounds overlayRects=$liveOverlaps"
            )
            val msg = "BetManager's floating window is covering the Auto Cash Out control. Please move or hide the overlay to continue."
            val curBundle = TargetSpecResolver.resolve(workingScan, calibratedRois, activeOverlayBounds, currentOrientation)
            return failOutcome(
                gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                reqTarget = reqTarget, status = AutoCashOutConfigStatus.OVERLAY_OCCLUDED,
                noticeKind = AutoCashOutNoticeKind.OVERLAY_OCCLUDED,
                title = "Auto Cash Out Covered by Overlay",
                message = msg,
                occurrenceKey = "aco_occluded_${gameId}_${workingScan.usingHandIndex}_${blockCode.name}",
                nowMs = nowMs, needsCalibration = false, bundle = curBundle, orientation = currentOrientation,
                diagnosticCode = blockCode.name,
                sessionGeneration = sessionGeneration
            )
        }

        try {
            var bundle = TargetSpecResolver.resolve(workingScan, calibratedRois, activeOverlayBounds, currentOrientation)

            // Step 1: Validate active game window and requested target
            if (!workingScan.gameWindowFound && !workingScan.treeEmpty && bundle.occludedControls.isEmpty()) {
                return failOutcome(
                    gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                    reqTarget = reqTarget, status = AutoCashOutConfigStatus.NOT_DETECTED,
                    noticeKind = AutoCashOutNoticeKind.WRONG_PANEL,
                    title = "Wrong or Inactive Game Panel",
                    message = "Active game panel not detected. Auto Cash Out cannot be configured safely.",
                    occurrenceKey = "aco_wrong_panel_${gameId}_${workingScan.usingHandIndex}",
                    nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
            }
            if (!AutoCashOutEnforcer.isValidTarget(reqTarget)) {
                return failOutcome(
                    gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                    reqTarget = reqTarget, status = AutoCashOutConfigStatus.VERIFY_MISMATCH,
                    noticeKind = AutoCashOutNoticeKind.TARGET_EDITING_FAILED,
                    title = "Invalid Auto Cash Out Target",
                    message = "Invalid target multiplier ($reqTarget). Must be finite and >= 1.01x.",
                    occurrenceKey = "aco_invalid_target_${gameId}_$reqTarget",
                    nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
            }

            // Step 2: Check OCR conflict before trusting live controls
            AutoCashOutEnforcer.hasOcrAutoCashOutConflict(workingScan)?.let { conflict ->
                return failOutcome(
                    gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                    reqTarget = reqTarget, status = AutoCashOutConfigStatus.VERIFY_MISMATCH,
                    noticeKind = AutoCashOutNoticeKind.VERIFY_MISMATCH,
                    title = "Auto Cash Out Conflict",
                    message = "Conflicting Auto Cash Out evidence ($conflict). Blocking bet safely.",
                    occurrenceKey = "aco_conflict_${gameId}_${workingScan.usingHandIndex}_$conflict",
                    nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
            }

            // Step 2b: Clear any interfering overlay BEFORE scanning/selecting/tapping (or fail if unable to hide).
            if (bundle.anyAutoCashOutOccluded) {
                val initBlockCode = if (ControlId.INPUT_ACO_VALUE in bundle.occludedControls && ControlId.TOGGLE_AUTO_CASH_OUT !in bundle.occludedControls) {
                    AutoCashOutDiagnosticCode.OVERLAY_BLOCKING_ACO_INPUT
                } else {
                    AutoCashOutDiagnosticCode.OVERLAY_BLOCKING_ACO_SWITCH
                }
                val initTargetBounds = when {
                    ControlId.TOGGLE_AUTO_CASH_OUT in bundle.occludedControls -> bundle[ControlId.TOGGLE_AUTO_CASH_OUT].bounds
                    ControlId.INPUT_ACO_VALUE in bundle.occludedControls -> bundle[ControlId.INPUT_ACO_VALUE].bounds
                    ControlId.TAB_AUTO in bundle.occludedControls -> bundle[ControlId.TAB_AUTO].bounds
                    else -> null
                }
                ensureOverlayClearFor(initTargetBounds, initBlockCode)?.let { return it }
                bundle = TargetSpecResolver.resolve(workingScan, calibratedRois, activeOverlayBounds, currentOrientation)
            }

            // Step 2c: Low OCR confidence guard (NEVER tap uncertain detections!)
            if (workingScan.lowConfidenceAutoCashOut) {
                val msg = "Visual scan confidence is too low to verify Auto Cash Out safely."
                return failOutcome(
                    gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                    reqTarget = reqTarget, status = AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE,
                    noticeKind = AutoCashOutNoticeKind.SCAN_LOW_CONFIDENCE,
                    title = "Low Visual Confidence",
                    message = msg,
                    occurrenceKey = "aco_low_conf_${gameId}_${workingScan.usingHandIndex}",
                    nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                    diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_STATE_UNKNOWN.name,
                    sessionGeneration = sessionGeneration
                )
            }

            // Step 3: Fast path — reuse verified session state if context matches AND live scan agrees.
            val cached = verifiedSessionSnapshot
            val liveTarget = resolveDetectedTarget(workingScan)
            val contextChanged = cached?.let {
                detectContextChangeReason(
                    previous = it,
                    gameId = gameId,
                    packageName = workingScan.packageName,
                    panelIndex = workingScan.usingHandIndex,
                    panelBounds = preferredBounds,
                    viewportBounds = workingScan.viewportBounds,
                    requestedTarget = reqTarget,
                    currentOrientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
            }
            if (cached != null && cached.status == AutoCashOutConfigStatus.READY &&
                contextChanged == null &&
                bundle.activeTab != ActiveTabState.BET &&
                workingScan.autoCashOutState == SwitchState.ON &&
                AutoCashOutEnforcer.targetsMatch(liveTarget, reqTarget)
            ) {
                lastSnapshot = cached.copy(verifiedAtMs = nowMs, sessionGeneration = sessionGeneration)
                return AutoCashOutCheckOutcome(lastSnapshot!!, notice = null, isReadyToBet = true)
            }
            if (contextChanged != null) {
                verifiedSessionSnapshot = null
                onLog(LogCategory.STAKE, "Auto Cash Out re-verification required", contextChanged)
            }

            // Step 4: Select Auto tab first when on Bet tab or controls are hidden and Auto tab exists.
            val autoTabTarget = bundle[ControlId.TAB_AUTO].target ?: workingScan.autoTabButton
            val needsTabSwitch = bundle.activeTab == ActiveTabState.BET ||
                (workingScan.autoCashOutState == SwitchState.UNREADABLE &&
                    (!bundle[ControlId.TOGGLE_AUTO_CASH_OUT].isResolved || !bundle[ControlId.INPUT_ACO_VALUE].isResolved) &&
                    autoTabTarget != null)

            if (needsTabSwitch && autoTabTarget != null) {
                if (!autoTabSwitchEnabled) {
                    val msg = "Auto Cash Out controls are in the Auto tab. Select the Auto tab or enable automatic tab selection."
                    return failOutcome(
                        gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                        reqTarget = reqTarget, status = AutoCashOutConfigStatus.TAB_NOT_ACTIVE,
                        noticeKind = AutoCashOutNoticeKind.TAB_NOT_ACTIVE,
                        title = "Auto Tab Not Active",
                        message = msg,
                        occurrenceKey = "aco_tab_inactive_${gameId}_${workingScan.usingHandIndex}_false",
                        nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                        sessionGeneration = sessionGeneration
                    )
                }
                ensureOverlayClearFor(autoTabTarget.bounds, AutoCashOutDiagnosticCode.OVERLAY_BLOCKING_ACO_SWITCH)?.let { return it }
                lastSnapshot = makeSnap(
                    gameId, gameName, workingScan, preferredBounds, reqTarget = reqTarget,
                    status = AutoCashOutConfigStatus.CONFIGURING,
                    msg = "Opening Auto tab in $gameName...", warn = null,
                    source = resolveEvidenceSource(workingScan, bundle), nowMs = nowMs,
                    needsCalibration = false, bundle = bundle,
                    switchResolved = bundle[ControlId.TOGGLE_AUTO_CASH_OUT], orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
                onLog(LogCategory.STAKE, "Opening Auto tab to access Game Auto Cash Out controls", "game=$gameName source=${bundle[ControlId.TAB_AUTO].source}")
                val tabScan = driver.selectAutoTab(
                    autoTabButton = autoTabTarget,
                    preferredBetPanelBounds = preferredBounds,
                    scanWithPanel = scanWithPanel
                )
                if (tabScan != null) {
                    workingScan = if (didTempHideOverlay) {
                        tabScan.copy(excludedOverlayBounds = emptyList(), occludedControls = emptySet())
                    } else tabScan
                    bundle = TargetSpecResolver.resolve(workingScan, calibratedRois, activeOverlayBounds, currentOrientation)
                    if (bundle.anyAutoCashOutOccluded) {
                        val bCode = if (ControlId.INPUT_ACO_VALUE in bundle.occludedControls && ControlId.TOGGLE_AUTO_CASH_OUT !in bundle.occludedControls) {
                            AutoCashOutDiagnosticCode.OVERLAY_BLOCKING_ACO_INPUT
                        } else {
                            AutoCashOutDiagnosticCode.OVERLAY_BLOCKING_ACO_SWITCH
                        }
                        val bBounds = bundle[ControlId.TOGGLE_AUTO_CASH_OUT].bounds ?: bundle[ControlId.INPUT_ACO_VALUE].bounds ?: preferredBounds
                        ensureOverlayClearFor(bBounds, bCode)?.let { return it }
                        bundle = TargetSpecResolver.resolve(workingScan, calibratedRois, activeOverlayBounds, currentOrientation)
                    }
                    if (workingScan.lowConfidenceAutoCashOut) {
                        return failOutcome(
                            gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                            reqTarget = reqTarget, status = AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE,
                            noticeKind = AutoCashOutNoticeKind.SCAN_LOW_CONFIDENCE,
                            title = "Low Visual Confidence",
                            message = "Visual scan confidence is too low after switching to the Auto tab.",
                            occurrenceKey = "aco_low_conf_${gameId}_${workingScan.usingHandIndex}",
                            nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                            diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_STATE_UNKNOWN.name,
                            sessionGeneration = sessionGeneration
                        )
                    }
                } else {
                    return failOutcome(
                        gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                        reqTarget = reqTarget, status = AutoCashOutConfigStatus.NEEDS_CALIBRATION,
                        noticeKind = AutoCashOutNoticeKind.NEEDS_CALIBRATION,
                        title = "Auto Cash Out Controls Unavailable",
                        message = "Could not open Auto tab or locate Auto Cash Out controls in $gameName.",
                        occurrenceKey = "aco_autotab_fail_${gameId}_${workingScan.usingHandIndex}",
                        nowMs = nowMs, needsCalibration = true, bundle = bundle, orientation = currentOrientation,
                        diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name,
                        sessionGeneration = sessionGeneration
                    )
                }
            }

            // Step 5: Refuse to proceed if switch control or readable state is unavailable.
            val resolvedSwitch = bundle[ControlId.TOGGLE_AUTO_CASH_OUT]
            val switchStateNow = workingScan.autoCashOutState
            if (resolvedSwitch.isResolved || workingScan.autoCashOutTargetField != null) {
                onLog(
                    LogCategory.STAKE,
                    "ACO_LABEL_FOUND",
                    "game=$gameName tab=${bundle.activeTab} hasSwitch=${resolvedSwitch.isResolved} hasField=${workingScan.autoCashOutTargetField != null} state=${switchStateNow.name}"
                )
            }
            resolvedSwitch.bounds?.let { sb ->
                onLog(
                    LogCategory.STAKE,
                    "ACO_SWITCH_BOUNDS_FOUND",
                    "bounds=$sb center=(${sb.centerX.toInt()},${sb.centerY.toInt()}) source=${resolvedSwitch.source} state=${switchStateNow.name}"
                )
            }
            if (switchStateNow == SwitchState.UNREADABLE) {
                val isTreeEmpty = workingScan.treeEmpty && !resolvedSwitch.isResolved
                val calibNeeded = resolvedSwitch.isResolved || bundle.orientationMismatchRois.isNotEmpty() || (!isTreeEmpty && workingScan.ocrEvidence != null)
                val status = when {
                    isTreeEmpty -> AutoCashOutConfigStatus.TREE_EMPTY
                    calibNeeded -> AutoCashOutConfigStatus.NEEDS_CALIBRATION
                    else -> AutoCashOutConfigStatus.NOT_DETECTED
                }
                val noticeKind = when {
                    isTreeEmpty -> AutoCashOutNoticeKind.TREE_EMPTY
                    calibNeeded -> AutoCashOutNoticeKind.NEEDS_CALIBRATION
                    else -> AutoCashOutNoticeKind.NOT_DETECTED
                }
                val diagCode = if (resolvedSwitch.isResolved) {
                    AutoCashOutDiagnosticCode.ACO_SWITCH_STATE_UNKNOWN.name
                } else {
                    AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name
                }
                val title = when {
                    isTreeEmpty -> "Switching to Visual Detection"
                    calibNeeded -> "Auto Cash Out Needs Calibration"
                    else -> "Auto Cash Out Not Detected"
                }
                val message = when {
                    isTreeEmpty -> "ACO switch not found (incomplete accessibility tree). Trying OCR/visual detection — retry scheduled. ($diagCode)"
                    bundle.orientationMismatchRois.isNotEmpty() ->
                        "Screen orientation or layout changed. Recalculating Auto Cash Out regions — retry scheduled. ($diagCode)"
                    resolvedSwitch.isResolved ->
                        "ACO switch found but state unreadable in $gameName — refreshing evidence and retrying. ($diagCode)"
                    else ->
                        "ACO switch not found in $gameName — retry scheduled. ($diagCode)"
                }
                return failOutcome(
                    gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                    reqTarget = reqTarget, status = status, noticeKind = noticeKind,
                    title = title, message = message,
                    occurrenceKey = "aco_switch_missing_${gameId}_${workingScan.usingHandIndex}_${status.name}",
                    nowMs = nowMs, needsCalibration = calibNeeded, bundle = bundle, orientation = currentOrientation,
                    diagnosticCode = diagCode,
                    sessionGeneration = sessionGeneration
                )
            }

            // Step 6: Confirm switch area unobstructed, reject Auto Bet confusion, toggle ON if OFF, and verify ON.
            var currentState = switchStateNow
            if (currentState == SwitchState.OFF) {
                val switchTarget = resolvedSwitch.target ?: workingScan.autoCashOutSwitchTarget
                if (switchTarget == null) {
                    return failOutcome(
                        gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                        reqTarget = reqTarget, status = AutoCashOutConfigStatus.NOT_DETECTED,
                        noticeKind = AutoCashOutNoticeKind.SWITCH_ACTIVATION_FAILED,
                        title = "Auto Cash Out Switch Missing",
                        message = "Auto Cash Out switch bounds could not be resolved (${AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name}).",
                        occurrenceKey = "aco_switch_not_found_${gameId}_${workingScan.usingHandIndex}",
                        nowMs = nowMs, needsCalibration = true, bundle = bundle, orientation = currentOrientation,
                        diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name,
                        sessionGeneration = sessionGeneration
                    )
                }
                // Confirm switch bounds are completely unobstructed before tapping!
                ensureOverlayClearFor(switchTarget.bounds, AutoCashOutDiagnosticCode.OVERLAY_BLOCKING_ACO_SWITCH)?.let { return it }

                onLog(
                    LogCategory.STAKE,
                    "ACO_SWITCH_OFF",
                    "bounds=${switchTarget.bounds} tap=(${switchTarget.bounds.centerX.toInt()},${switchTarget.bounds.centerY.toInt()}) before=OFF source=${resolvedSwitch.source}"
                )
                lastSnapshot = makeSnap(
                    gameId, gameName, workingScan, preferredBounds, reqTarget = reqTarget,
                    status = AutoCashOutConfigStatus.CONFIGURING,
                    msg = "Enabling Game Auto Cash Out...", warn = null,
                    source = resolveEvidenceSource(workingScan, bundle), nowMs = nowMs,
                    needsCalibration = false, bundle = bundle,
                    switchResolved = resolvedSwitch, orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
                val toggleRes = driver.setVerifiedAutoCashOutStateDetailed(
                    switchTarget = switchTarget,
                    desiredState = SwitchState.ON,
                    preferredBetPanelBounds = preferredBounds,
                    scanWithPanel = { b ->
                        val fresh = scanWithPanel?.invoke(b) ?: driver.scanPanel(b)
                        if (didTempHideOverlay) fresh.copy(excludedOverlayBounds = emptyList(), occludedControls = emptySet()) else fresh
                    },
                    initialScan = workingScan,
                    onDiagnosticLog = onLog
                )
                if (!toggleRes.success || toggleRes.verifiedState != SwitchState.ON) {
                    val diagCode = toggleRes.diagnosticCode ?: AutoCashOutDiagnosticCode.ACO_SWITCH_VERIFY_FAILED.name
                    val reason = toggleRes.errorReason ?: "Unable to activate the Auto Cash Out switch in the game."
                    onLog(LogCategory.ERROR, "Auto Cash Out switch activation failed", "[$diagCode] $reason")
                    return failOutcome(
                        gameId = gameId, gameName = gameName,
                        scan = workingScan.copy(autoCashOutState = toggleRes.verifiedState),
                        preferredBounds = preferredBounds, reqTarget = reqTarget,
                        status = AutoCashOutConfigStatus.VERIFY_MISMATCH,
                        noticeKind = AutoCashOutNoticeKind.SWITCH_ACTIVATION_FAILED,
                        title = "Auto Cash Out Activation Failed",
                        message = "Unable to activate the Auto Cash Out switch in the game. ($reason) [$diagCode]",
                        occurrenceKey = "aco_toggle_fail_${gameId}_${workingScan.usingHandIndex}_${toggleRes.verifiedState.name}_$diagCode",
                        nowMs = nowMs, needsCalibration = toggleRes.uncertain, bundle = bundle, orientation = currentOrientation,
                        diagnosticCode = diagCode,
                        sessionGeneration = sessionGeneration
                    )
                }
                currentState = SwitchState.ON
                lastSnapshot = makeSnap(
                    gameId, gameName, workingScan, preferredBounds, reqTarget = reqTarget,
                    status = AutoCashOutConfigStatus.VERIFYING,
                    msg = "Configuration succeeded — verification pending (switch ON)", warn = null,
                    source = resolveEvidenceSource(workingScan, bundle), nowMs = nowMs,
                    needsCalibration = false, bundle = bundle,
                    switchResolved = resolvedSwitch, orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
                onLog(LogCategory.STAKE, "ACO_VERIFY_RESULT", "switch=ON verified after taps=${toggleRes.tappedCount}; scanning target")
                // Re-scan after enabling the switch so a newly revealed target field & updated target value are discovered.
                if (workingScan.ocrEvidence != null || resolvedSwitch.source == ResolutionLevel.VISUAL_OCR) {
                    kotlinx.coroutines.delay(50L)
                }
                workingScan = (scanWithPanel?.invoke(preferredBounds) ?: driver.scanPanel(preferredBounds)).let {
                    if (didTempHideOverlay) it.copy(excludedOverlayBounds = emptyList(), occludedControls = emptySet()) else it
                }
                bundle = TargetSpecResolver.resolve(workingScan, calibratedRois, activeOverlayBounds, currentOrientation)
                val needsFollowupTargetScan = (bundle[ControlId.INPUT_ACO_VALUE].target == null && workingScan.autoCashOutTargetField == null) ||
                    (workingScan.autoCashOutTarget == null && (bundle[ControlId.INPUT_ACO_VALUE].target != null || workingScan.autoCashOutTargetField != null))
                if (needsFollowupTargetScan) {
                    kotlinx.coroutines.delay(50L)
                    workingScan = (scanWithPanel?.invoke(preferredBounds) ?: driver.scanPanel(preferredBounds)).let {
                        if (didTempHideOverlay) it.copy(excludedOverlayBounds = emptyList(), occludedControls = emptySet()) else it
                    }
                    bundle = TargetSpecResolver.resolve(workingScan, calibratedRois, activeOverlayBounds, currentOrientation)
                }
            }

            if (currentState != SwitchState.ON) {
                return failOutcome(
                    gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                    reqTarget = reqTarget, status = AutoCashOutConfigStatus.VERIFY_MISMATCH,
                    noticeKind = AutoCashOutNoticeKind.SWITCH_ACTIVATION_FAILED,
                    title = "Auto Cash Out Verification Failed",
                    message = "Unable to activate the Auto Cash Out switch in the game. (state=$currentState) [${AutoCashOutDiagnosticCode.ACO_SWITCH_VERIFY_FAILED.name}].",
                    occurrenceKey = "aco_not_on_${gameId}_${workingScan.usingHandIndex}_${currentState.name}",
                    nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                    diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_VERIFY_FAILED.name,
                    sessionGeneration = sessionGeneration
                )
            }

            // Step 7: ONLY AFTER switch ON is verified, ensure target input is unobstructed, edit & verify numerically.
            var verifiedTarget = resolveDetectedTarget(workingScan)
            val hasIdentifiedTargetInput = bundle[ControlId.INPUT_ACO_VALUE].isResolved &&
                (workingScan.autoCashOutTargetField != null || bundle[ControlId.INPUT_ACO_VALUE].source == ResolutionLevel.CALIBRATED_ROI)
            if (!hasIdentifiedTargetInput || !AutoCashOutEnforcer.targetsMatch(verifiedTarget, reqTarget)) {
                val fieldTarget = bundle[ControlId.INPUT_ACO_VALUE].target ?: workingScan.autoCashOutTargetField
                if (fieldTarget == null) {
                    return failOutcome(
                        gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                        reqTarget = reqTarget, status = AutoCashOutConfigStatus.NEEDS_CALIBRATION,
                        noticeKind = AutoCashOutNoticeKind.TARGET_EDITING_FAILED,
                        title = "Auto Cash Out Target Field Missing",
                        message = "Switch is ON, but target field not found in $gameName — refreshing detection and retrying.",
                        occurrenceKey = "aco_field_missing_${gameId}_${workingScan.usingHandIndex}",
                        nowMs = nowMs, needsCalibration = true, bundle = bundle, orientation = currentOrientation,
                        sessionGeneration = sessionGeneration
                    )
                }
                if (!fieldTarget.isEnabled || (!fieldTarget.isEditable && !fieldTarget.isClickable && !fieldTarget.nodeId.startsWith("ocr_"))) {
                    return failOutcome(
                        gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                        reqTarget = reqTarget, status = AutoCashOutConfigStatus.VERIFICATION_FAILED,
                        noticeKind = AutoCashOutNoticeKind.TARGET_EDITING_FAILED,
                        title = "Auto Cash Out Target Disabled",
                        message = "Auto Cash Out switch is ON, but target input is still disabled/not editable.",
                        occurrenceKey = "aco_field_disabled_${gameId}_${workingScan.usingHandIndex}",
                        nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                        sessionGeneration = sessionGeneration
                    )
                }
                onLog(
                    LogCategory.STAKE,
                    "ACO_TARGET_UNLOCKED",
                    "fieldBounds=${fieldTarget.bounds} enabled=${fieldTarget.isEnabled} editable=${fieldTarget.isEditable} state=ON"
                )
                // Ensure floating overlay is cleared from the target input bounds too!
                ensureOverlayClearFor(fieldTarget.bounds, AutoCashOutDiagnosticCode.OVERLAY_BLOCKING_ACO_INPUT)?.let { return it }

                val formatted = AutoCashOutEnforcer.formatTarget(reqTarget)
                onLog(LogCategory.STAKE, "Updating Game Auto Cash Out target", "detected=${verifiedTarget ?: "null"} requested=$formatted")
                val entryRes = driver.setVerifiedAutoCashOutTarget(
                    fieldBounds = fieldTarget.bounds,
                    initialTarget = fieldTarget,
                    expectedValue = reqTarget,
                    formattedText = formatted,
                    preferredBetPanelBounds = preferredBounds,
                    scanWithPanel = { b ->
                        val fresh = scanWithPanel?.invoke(b) ?: driver.scanPanel(b)
                        if (didTempHideOverlay) fresh.copy(excludedOverlayBounds = emptyList(), occludedControls = emptySet()) else fresh
                    },
                    initialScan = workingScan,
                    onDiagnosticLog = onLog
                )
                if (!entryRes.success || !AutoCashOutEnforcer.targetsMatch(entryRes.readBackValue, reqTarget)) {
                    val readVal = entryRes.readBackValue
                    val isMismatch = readVal != null
                    val detLabel = readVal?.let { "${AutoCashOutEnforcer.formatTarget(it)}x" } ?: "unreadable"
                    val message = if (isMismatch) {
                        "Target field found but value incorrect. Requested: $reqLabel. Detected: $detLabel. Retry scheduled."
                    } else {
                        "Configuration action failed: ${entryRes.errorReason ?: "Target editing failed in $gameName."} Retry scheduled."
                    }
                    val noticeMessage = if (isMismatch) {
                        "Requested: $reqLabel. Detected: $detLabel."
                    } else {
                        message
                    }
                    onLog(LogCategory.ERROR, "Auto Cash Out target verification failed", message)
                    return failOutcome(
                        gameId = gameId, gameName = gameName,
                        scan = workingScan.copy(autoCashOutState = SwitchState.ON, autoCashOutTarget = readVal),
                        preferredBounds = preferredBounds, reqTarget = reqTarget,
                        status = if (isMismatch) AutoCashOutConfigStatus.VERIFY_MISMATCH else AutoCashOutConfigStatus.VERIFICATION_FAILED,
                        noticeKind = if (isMismatch) AutoCashOutNoticeKind.VERIFY_MISMATCH else AutoCashOutNoticeKind.TARGET_EDITING_FAILED,
                        title = if (isMismatch) "Auto Cash Out Target Mismatch" else "Auto Cash Out Target Edit Failed",
                        message = message,
                        noticeMessage = noticeMessage,
                        occurrenceKey = "aco_target_fail_${gameId}_${workingScan.usingHandIndex}_${reqLabel}_$detLabel",
                        nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                        sessionGeneration = sessionGeneration
                    )
                }
                verifiedTarget = entryRes.readBackValue ?: reqTarget
                lastSnapshot = makeSnap(
                    gameId, gameName, workingScan, preferredBounds, reqTarget = reqTarget,
                    status = AutoCashOutConfigStatus.VERIFYING,
                    msg = "Configuration succeeded — verification pending (${AutoCashOutEnforcer.formatTarget(verifiedTarget)}x)", warn = null,
                    source = resolveEvidenceSource(workingScan, bundle), nowMs = nowMs,
                    needsCalibration = false, bundle = bundle,
                    switchResolved = resolvedSwitch, orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
                onLog(
                    LogCategory.STAKE,
                    "ACO_TARGET_EDIT_VERIFIED",
                    "requested=$reqLabel verified=${AutoCashOutEnforcer.formatTarget(verifiedTarget)}x fieldBounds=${fieldTarget.bounds}"
                )
            }

            // Step 8: Final check — mark READY only after BOTH switch ON and target numeric verification pass.
            val finalTarget = verifiedTarget
            if (finalTarget == null || !AutoCashOutEnforcer.targetsMatch(finalTarget, reqTarget)) {
                val detLabel = finalTarget?.let { "${AutoCashOutEnforcer.formatTarget(it)}x" } ?: "unreadable"
                return failOutcome(
                    gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                    reqTarget = reqTarget, status = AutoCashOutConfigStatus.VERIFY_MISMATCH,
                    noticeKind = AutoCashOutNoticeKind.VERIFY_MISMATCH,
                    title = "Auto Cash Out Target Mismatch",
                    message = "Requested: $reqLabel. Detected: $detLabel.",
                    occurrenceKey = "aco_final_mismatch_${gameId}_${workingScan.usingHandIndex}_${reqLabel}_$detLabel",
                    nowMs = nowMs, needsCalibration = false, bundle = bundle, orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
            }

            // Abort without publishing READY if a newer session generation started during setup.
            if (!isSessionCurrent()) {
                val staleSnap = makeSnap(
                    gameId = gameId, gameName = gameName, scan = workingScan, preferredBounds = preferredBounds,
                    reqTarget = reqTarget, status = AutoCashOutConfigStatus.SCAN_REQUIRED,
                    msg = "Session changed — discarding stale Auto Cash Out verification",
                    warn = "Session changed during Auto Cash Out verification",
                    source = "STALE_SESSION", nowMs = nowMs, needsCalibration = false,
                    bundle = bundle, switchResolved = resolvedSwitch, orientation = currentOrientation,
                    sessionGeneration = sessionGeneration
                )
                return AutoCashOutCheckOutcome(staleSnap, notice = null, isReadyToBet = false)
            }
            val successMsg = "Game Auto Cash Out enabled. Target verified: ${AutoCashOutEnforcer.formatTarget(finalTarget)}x."
            val readySnap = AutoCashOutVerificationSnapshot(
                gameId = gameId,
                gameName = gameName,
                packageName = workingScan.packageName,
                panelIndex = workingScan.usingHandIndex,
                panelBounds = preferredBounds,
                viewportBounds = workingScan.viewportBounds,
                requestedEnabled = true,
                detectedState = SwitchState.ON,
                requestedTarget = reqTarget,
                verifiedTarget = finalTarget,
                status = AutoCashOutConfigStatus.READY,
                lastResultMessage = successMsg,
                warningMessage = null,
                evidenceSource = resolveEvidenceSource(workingScan, bundle),
                verifiedAtMs = nowMs,
                needsCalibration = false,
                resolutionLevel = resolvedSwitch.source,
                activeTab = ActiveTabState.AUTO,
                occludedControls = emptySet(),
                confidence = maxOf(resolvedSwitch.confidence, bundle[ControlId.INPUT_ACO_VALUE].confidence),
                orientation = currentOrientation,
                diagnosticCode = overlayRestoreDiagnostic,
                sessionGeneration = sessionGeneration
            )
            verifiedSessionSnapshot = readySnap
            lastSessionVerifiedAco = readySnap
            lastSnapshot = readySnap
            clearRecoveryNoticeKeys(gameId)
            val notice = buildNoticeOnce(
                kind = AutoCashOutNoticeKind.CONFIG_SUCCESS,
                title = "Auto Cash Out Ready",
                message = successMsg,
                occurrenceKey = "aco_ready_${gameId}_${workingScan.usingHandIndex}_${AutoCashOutEnforcer.formatTarget(finalTarget)}",
                isWarning = false,
                notificationType = StrategyNotificationType.AUTOMATION_ACTION
            )
            onLog(LogCategory.STAKE, successMsg, "game=$gameName source=${readySnap.evidenceSource}")
            return AutoCashOutCheckOutcome(readySnap, notice, isReadyToBet = true)
        } finally {
            if (didTempHideOverlay && overlayController != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    val restored = runCatching { overlayController.restoreAfterInteraction(waitForKeyboardClose = true) }.getOrDefault(false)
                    if (restored) {
                        onLog(LogCategory.STAKE, "ACO_OVERLAY_RESTORED", "Temporarily hidden overlay restored cleanly")
                    } else {
                        overlayRestoreDiagnostic = "OVERLAY_RESTORE_PENDING"
                    }
                }
            }
        }
    }

    private fun clearRecoveryNoticeKeys(gameId: String) {
        emittedNoticeKeys.removeAll {
            it.startsWith("aco_off_${gameId}_") ||
                it.startsWith("aco_toggle_fail_${gameId}_") ||
                it.startsWith("aco_target_fail_${gameId}_") ||
                it.startsWith("aco_mismatch_${gameId}_") ||
                it.startsWith("aco_switch_missing_${gameId}_") ||
                it.startsWith("aco_changed_${gameId}_") ||
                it.startsWith("aco_occluded_${gameId}_") ||
                it.startsWith("aco_tab_inactive_${gameId}_") ||
                it.startsWith("aco_tree_empty_${gameId}_") ||
                it.startsWith("aco_low_conf_${gameId}_")
        }
    }

    private fun makeSnap(
        gameId: String,
        gameName: String,
        scan: ScreenMap,
        preferredBounds: RectBounds?,
        reqTarget: Double?,
        status: AutoCashOutConfigStatus,
        msg: String,
        warn: String?,
        source: String,
        nowMs: Long,
        needsCalibration: Boolean,
        bundle: TargetResolutionBundle,
        switchResolved: com.example.service.ResolvedTarget,
        orientation: Int,
        diagnosticCode: String? = null,
        sessionGeneration: Long = 0L
    ): AutoCashOutVerificationSnapshot = AutoCashOutVerificationSnapshot(
        gameId = gameId,
        gameName = gameName,
        packageName = scan.packageName,
        panelIndex = scan.usingHandIndex,
        panelBounds = preferredBounds,
        viewportBounds = scan.viewportBounds,
        requestedEnabled = true,
        detectedState = scan.autoCashOutState,
        requestedTarget = reqTarget,
        verifiedTarget = null,
        status = status,
        lastResultMessage = msg,
        warningMessage = warn,
        evidenceSource = source,
        verifiedAtMs = nowMs,
        needsCalibration = needsCalibration,
        resolutionLevel = switchResolved.source,
        activeTab = bundle.activeTab,
        occludedControls = bundle.occludedControls,
        confidence = switchResolved.confidence,
        orientation = orientation,
        diagnosticCode = diagnosticCode,
        sessionGeneration = sessionGeneration
    )

    private fun failOutcome(
        gameId: String,
        gameName: String,
        scan: ScreenMap,
        preferredBounds: RectBounds?,
        reqTarget: Double,
        status: AutoCashOutConfigStatus,
        noticeKind: AutoCashOutNoticeKind,
        title: String,
        message: String,
        occurrenceKey: String,
        nowMs: Long,
        needsCalibration: Boolean,
        bundle: TargetResolutionBundle,
        orientation: Int,
        diagnosticCode: String? = null,
        sessionGeneration: Long = 0L,
        noticeMessage: String = message
    ): AutoCashOutCheckOutcome {
        verifiedSessionSnapshot = null
        val snap = makeSnap(
            gameId = gameId,
            gameName = gameName,
            scan = scan,
            preferredBounds = preferredBounds,
            reqTarget = reqTarget,
            status = status,
            msg = message,
            warn = message,
            source = resolveEvidenceSource(scan, bundle),
            nowMs = nowMs,
            needsCalibration = needsCalibration,
            bundle = bundle,
            switchResolved = bundle[ControlId.TOGGLE_AUTO_CASH_OUT],
            orientation = orientation,
            diagnosticCode = diagnosticCode,
            sessionGeneration = sessionGeneration
        )
        lastSnapshot = snap
        val notice = buildNoticeOnce(
            kind = noticeKind,
            title = title,
            message = noticeMessage,
            occurrenceKey = occurrenceKey,
            isWarning = true,
            notificationType = StrategyNotificationType.MONITORING_ERROR
        )
        return AutoCashOutCheckOutcome(snap, notice, isReadyToBet = false)
    }

    private fun buildNoticeOnce(
        kind: AutoCashOutNoticeKind,
        title: String,
        message: String,
        occurrenceKey: String,
        isWarning: Boolean,
        notificationType: StrategyNotificationType
    ): AutoCashOutNotice? {
        if (!emittedNoticeKeys.add(occurrenceKey)) return null
        return AutoCashOutNotice(
            kind = kind,
            title = title,
            message = message,
            occurrenceKey = occurrenceKey,
            isWarning = isWarning,
            notificationType = notificationType
        )
    }

    private fun detectContextChangeReason(
        previous: AutoCashOutVerificationSnapshot,
        gameId: String,
        packageName: String,
        panelIndex: Int,
        panelBounds: RectBounds?,
        viewportBounds: RectBounds?,
        requestedTarget: Double?,
        currentOrientation: Int,
        sessionGeneration: Long = 0L
    ): String? {
        if (sessionGeneration > 0L && previous.sessionGeneration != sessionGeneration) {
            return "Session generation changed (${previous.sessionGeneration} -> $sessionGeneration)"
        }
        if (previous.gameId.isNotBlank() && gameId.isNotBlank() && !previous.gameId.equals(gameId, ignoreCase = true)) {
            return "Active game changed (${previous.gameName} -> $gameId)"
        }
        if (previous.packageName.isNotBlank() && packageName.isNotBlank() && !previous.packageName.equals(packageName, ignoreCase = true)) {
            return "Active app changed"
        }
        if (previous.panelIndex != panelIndex) {
            return "Betting panel changed (Panel ${previous.panelIndex} -> Panel $panelIndex)"
        }
        if (previous.panelBounds != null && panelBounds != null && !boundsClose(previous.panelBounds, panelBounds, 24)) {
            return "Betting panel layout moved"
        }
        if (previous.orientation != 0 && currentOrientation != 0 && previous.orientation != currentOrientation) {
            return "Screen orientation changed"
        }
        if (previous.viewportBounds != null && viewportBounds != null &&
            (abs(previous.viewportBounds.width - viewportBounds.width) > 24 ||
                abs(previous.viewportBounds.height - viewportBounds.height) > 24)
        ) {
            return "Screen size or orientation changed"
        }
        if (requestedTarget != null && !AutoCashOutEnforcer.targetsMatch(previous.requestedTarget, requestedTarget)) {
            return "Requested Auto Cash Out target changed"
        }
        return null
    }

    private fun boundsClose(a: RectBounds, b: RectBounds, tolerancePx: Int): Boolean =
        abs(a.left - b.left) <= tolerancePx &&
            abs(a.top - b.top) <= tolerancePx &&
            abs(a.right - b.right) <= tolerancePx &&
            abs(a.bottom - b.bottom) <= tolerancePx

    private fun resolveGameId(scan: ScreenMap): String =
        scan.detectedGameId?.takeIf { it.isNotBlank() }
            ?: scan.gameName.takeIf { it.isNotBlank() }
            ?: scan.packageName

    private fun resolveEvidenceSource(scan: ScreenMap, bundle: TargetResolutionBundle): String {
        val swSource = bundle[ControlId.TOGGLE_AUTO_CASH_OUT].source
        return when {
            swSource == ResolutionLevel.CALIBRATED_ROI -> "CALIBRATED_ROI"
            scan.autoCashOutStateSource == "OCR" || scan.autoCashOutTargetSource == "OCR" || swSource == ResolutionLevel.VISUAL_OCR -> "OCR"
            swSource == ResolutionLevel.ACCESSIBILITY || scan.autoCashOutState != SwitchState.UNREADABLE -> "ACCESSIBILITY"
            else -> "NONE"
        }
    }

    private fun resolveDetectedTarget(scan: ScreenMap): Double? {
        val field = scan.autoCashOutTargetField
        val src = scan.autoCashOutTargetSource.trim().uppercase(Locale.US)
        val hasValidAcoEvidence = field != null ||
            src == "A11Y" ||
            src == "ACCESSIBILITY" ||
            src == "OCR" ||
            src == "CALIBRATED_ROI"
        if (!hasValidAcoEvidence) return null
        val direct = scan.autoCashOutTarget?.takeIf { it.isFinite() && it >= 1.01 }
        if (direct != null) return direct
        val raw = field?.primaryText().orEmpty()
        return OcrNumberParser.parseTargetValue(raw)
    }
}

object AutoCashOutEnforcer {
    const val TARGET_TOLERANCE: Double = 0.01

    fun formatTarget(value: Double): String =
        if (value.isFinite()) String.format(Locale.US, "%.2f", value) else "invalid"

    fun isValidTarget(value: Double): Boolean = value.isFinite() && value >= 1.01

    fun targetsMatch(a: Double?, b: Double?, tolerance: Double = TARGET_TOLERANCE): Boolean {
        if (a == null || b == null || !a.isFinite() || !b.isFinite()) return false
        return abs(a - b) <= tolerance
    }

    fun hasOcrAutoCashOutConflict(scan: ScreenMap): String? =
        scan.ocrEvidence?.conflicts?.firstOrNull {
            it.contains("autoCashOut", ignoreCase = true)
        }

    suspend fun enforceOrVerify(
        config: StrategyConfig,
        scan: ScreenMap,
        preparedState: SwitchState?,
        preparedTarget: Double?,
        preferredBounds: RectBounds?,
        driver: AutoTouchDriver,
        onLog: suspend (LogCategory, String, String) -> Unit
    ): Pair<SwitchState, Double?>? {
        val effectiveScan = scan.copy(
            autoCashOutState = if (scan.autoCashOutState != SwitchState.UNREADABLE) scan.autoCashOutState else (preparedState ?: SwitchState.UNREADABLE),
            autoCashOutTarget = scan.autoCashOutTarget ?: preparedTarget
        )
        val outcome = AutoCashOutVerificationManager().ensureConfiguredAndVerified(
            config = config,
            scan = effectiveScan,
            preferredBounds = preferredBounds,
            driver = driver,
            onLog = onLog
        )
        return if (outcome.isReadyToBet) {
            outcome.snapshot.detectedState to outcome.snapshot.verifiedTarget
        } else {
            null
        }
    }
}
