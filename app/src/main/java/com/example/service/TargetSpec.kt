package com.example.service

import kotlin.math.abs

/** Canonical identifiers for crash-game controls resolved through the hybrid pipeline. */
enum class ControlId(val key: String, val label: String) {
    TAB_BET("tab_bet", "Bet Tab"),
    TAB_AUTO("tab_auto", "Auto Tab"),
    TOGGLE_AUTO_BET("toggle_auto_bet", "Auto Bet Switch"),
    TOGGLE_AUTO_CASH_OUT("toggle_auto_cash_out", "Auto Cash Out Switch"),
    INPUT_ACO_VALUE("input_aco_value", "Auto Cash Out Target"),
    BTN_BET("btn_bet", "Bet Button"),
    BTN_EXIT("btn_exit", "Exit Control");

    companion object {
        fun fromKey(key: String): ControlId? = entries.firstOrNull { it.key == key }
    }
}

/** Source tier that produced a resolved control target. */
enum class ResolutionLevel(val displayLabel: String) {
    ACCESSIBILITY("Accessibility"),
    VISUAL_OCR("Visual OCR"),
    CALIBRATED_ROI("Calibrated ROI"),
    NONE("None")
}

/** Which betting panel tab is currently active. */
enum class ActiveTabState(val displayLabel: String) {
    BET("Bet"),
    AUTO("Auto"),
    UNKNOWN("Unknown")
}

/**
 * Viewport-relative normalized region of interest in [0f..1f].
 * Never stores raw pixel coordinates so scaling works across screen sizes and aspect ratios.
 */
data class NormalizedRoi(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val referenceAspectRatio: Float = 0f,
    val orientation: Int = 0
) {
    fun isValid(): Boolean =
        x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() &&
            width >= MIN_NORMALIZED_SIZE && height >= MIN_NORMALIZED_SIZE &&
            width <= 1f && height <= 1f &&
            x >= 0f && y >= 0f &&
            (x + width) <= 1.001f && (y + height) <= 1.001f

    /** Returns true when orientation matches and aspect ratio drift stays within tolerance. */
    fun isCompatibleWith(viewport: RectBounds, currentOrientation: Int): Boolean {
        if (!isValid() || viewport.isEmpty) return false
        if (orientation != 0 && currentOrientation != 0 && orientation != currentOrientation) {
            return false
        }
        if (referenceAspectRatio > 0f) {
            val currentAspect = viewport.width.toFloat() / viewport.height.toFloat()
            val relDiff = abs(currentAspect - referenceAspectRatio) / referenceAspectRatio
            if (relDiff > MAX_ASPECT_DRIFT) return false
        }
        return true
    }

    /** Projects this normalized ROI into clamped pixel bounds inside [viewport]. */
    fun toScreenBounds(viewport: RectBounds, currentOrientation: Int = 0): RectBounds? {
        if (!isCompatibleWith(viewport, currentOrientation)) return null
        val left = (viewport.left + x * viewport.width).toInt().coerceIn(viewport.left, viewport.right - 1)
        val top = (viewport.top + y * viewport.height).toInt().coerceIn(viewport.top, viewport.bottom - 1)
        val right = (viewport.left + (x + width) * viewport.width).toInt().coerceIn(left + 1, viewport.right)
        val bottom = (viewport.top + (y + height) * viewport.height).toInt().coerceIn(top + 1, viewport.bottom)
        val rect = RectBounds(left, top, right, bottom)
        return rect.takeIf { !it.isEmpty && it.width >= 4 && it.height >= 4 }
    }

    companion object {
        const val MIN_NORMALIZED_SIZE = 0.01f
        const val MAX_ASPECT_DRIFT = 0.35f

        /** Converts pixel bounds into a clamped normalized ROI relative to [viewport]. */
        fun fromScreenBounds(
            bounds: RectBounds,
            viewport: RectBounds,
            orientation: Int = 0
        ): NormalizedRoi? {
            if (bounds.isEmpty || viewport.isEmpty) return null
            val vw = viewport.width.toFloat()
            val vh = viewport.height.toFloat()
            if (vw <= 1f || vh <= 1f) return null
            val nx = ((bounds.left - viewport.left) / vw).coerceIn(0f, 1f)
            val ny = ((bounds.top - viewport.top) / vh).coerceIn(0f, 1f)
            val nr = ((bounds.right - viewport.left) / vw).coerceIn(0f, 1f)
            val nb = ((bounds.bottom - viewport.top) / vh).coerceIn(0f, 1f)
            val nw = (nr - nx).coerceAtLeast(0f)
            val nh = (nb - ny).coerceAtLeast(0f)
            val roi = NormalizedRoi(
                x = nx,
                y = ny,
                width = nw,
                height = nh,
                referenceAspectRatio = vw / vh,
                orientation = orientation
            )
            return roi.takeIf { it.isValid() }
        }
    }
}

/** Declarative specification describing how a control can be matched across tiers. */
data class TargetSpec(
    val controlId: ControlId,
    val labelHints: List<String>,
    val minConfidence: Float = 0.70f,
    val requiresAutoTab: Boolean = false
) {
    companion object {
        val ALL: List<TargetSpec> = listOf(
            TargetSpec(ControlId.TAB_BET, listOf("bet"), minConfidence = 0.65f),
            TargetSpec(ControlId.TAB_AUTO, listOf("auto"), minConfidence = 0.65f),
            TargetSpec(ControlId.TOGGLE_AUTO_BET, listOf("auto bet", "autobet"), minConfidence = 0.70f, requiresAutoTab = true),
            TargetSpec(ControlId.TOGGLE_AUTO_CASH_OUT, listOf("auto cash out", "auto cashout", "auto-cash-out"), minConfidence = 0.72f, requiresAutoTab = true),
            TargetSpec(ControlId.INPUT_ACO_VALUE, listOf("auto cash out target", "cash out at"), minConfidence = 0.72f, requiresAutoTab = true),
            TargetSpec(ControlId.BTN_BET, listOf("bet", "place bet"), minConfidence = 0.70f),
            TargetSpec(ControlId.BTN_EXIT, listOf("close", "exit", "back"), minConfidence = 0.75f)
        )
    }
}

/** Single resolved control target produced by [TargetSpecResolver]. */
data class ResolvedTarget(
    val controlId: ControlId,
    val source: ResolutionLevel = ResolutionLevel.NONE,
    val bounds: RectBounds? = null,
    val target: UiTarget? = null,
    val confidence: Float = 0f,
    val state: SwitchState? = null,
    val numericValue: Double? = null,
    val occludedByOverlay: Boolean = false,
    val diagnostic: String? = null
) {
    val isResolved: Boolean get() = source != ResolutionLevel.NONE && bounds != null && !bounds.isEmpty
    val isActionable: Boolean get() = isResolved && !occludedByOverlay && target != null
}

/** Full hybrid resolution output for one screen snapshot. */
data class TargetResolutionBundle(
    val targets: Map<ControlId, ResolvedTarget>,
    val activeTab: ActiveTabState,
    val occludedControls: Set<ControlId>,
    val treeEmpty: Boolean,
    val orientationMismatchRois: Set<ControlId> = emptySet()
) {
    operator fun get(controlId: ControlId): ResolvedTarget =
        targets[controlId] ?: ResolvedTarget(controlId)

    val anyAutoCashOutOccluded: Boolean
        get() = ControlId.TOGGLE_AUTO_CASH_OUT in occludedControls ||
            ControlId.INPUT_ACO_VALUE in occludedControls ||
            (activeTab == ActiveTabState.BET && ControlId.TAB_AUTO in occludedControls)
}

/**
 * Pure 3-level hybrid control resolver:
 * 1) Accessibility node tree
 * 2) Visual OCR detection (excluding BetManager overlay regions)
 * 3) User-calibrated normalized ROI (aspect-ratio & orientation checked)
 *
 * Also checks whether BetManager's own floating overlay is occluding any resolved control.
 */
object TargetSpecResolver {
    private const val MIN_OCCLUSION_OVERLAP_RATIO = 0.15f

    fun isOcrSynthetic(target: UiTarget?): Boolean =
        target != null && target.nodeId.startsWith("ocr_")

    fun isCalibratedSynthetic(target: UiTarget?): Boolean =
        target != null && target.nodeId.startsWith("roi_")

    fun isOverlayOccluding(targetBounds: RectBounds?, overlayBounds: List<RectBounds>): Boolean {
        if (targetBounds == null || targetBounds.isEmpty || overlayBounds.isEmpty()) return false
        val targetArea = targetBounds.area.toFloat().coerceAtLeast(1f)
        return overlayBounds.any { overlay ->
            if (overlay.isEmpty || !overlay.overlaps(targetBounds)) return@any false
            if (overlay.containsPoint(targetBounds.centerX, targetBounds.centerY)) return@any true
            val overlapRatio = targetBounds.overlapArea(overlay).toFloat() / targetArea
            overlapRatio >= MIN_OCCLUSION_OVERLAP_RATIO
        }
    }

    fun resolve(
        scan: ScreenMap,
        calibratedRois: Map<ControlId, NormalizedRoi> = emptyMap(),
        overlayBounds: List<RectBounds> = emptyList(),
        currentOrientation: Int = 0
    ): TargetResolutionBundle {
        val effectiveOverlay = (overlayBounds + scan.excludedOverlayBounds).distinct()
        val viewport = scan.viewportBounds
        val specsById = TargetSpec.ALL.associateBy { it.controlId }
        val resolved = linkedMapOf<ControlId, ResolvedTarget>()
        val occluded = linkedSetOf<ControlId>()
        occluded.addAll(scan.occludedControls)
        val orientationMismatch = linkedSetOf<ControlId>()

        fun resolveOne(
            id: ControlId,
            candidate: UiTarget?,
            switchState: SwitchState? = null,
            numericVal: Double? = null,
            sourceHint: String? = null
        ): ResolvedTarget {
            val requiresAutoTab = specsById[id]?.requiresAutoTab == true
            if (requiresAutoTab && scan.activeTab == ActiveTabState.BET) {
                return ResolvedTarget(
                    controlId = id,
                    source = ResolutionLevel.NONE,
                    diagnostic = "Control requires Auto tab"
                )
            }
            val base: ResolvedTarget = when {
                candidate != null && !candidate.bounds.isEmpty && !isOcrSynthetic(candidate) && !isCalibratedSynthetic(candidate) -> {
                    ResolvedTarget(
                        controlId = id,
                        source = ResolutionLevel.ACCESSIBILITY,
                        bounds = candidate.bounds,
                        target = candidate,
                        confidence = 1f,
                        state = switchState,
                        numericValue = numericVal
                    )
                }
                candidate != null && !candidate.bounds.isEmpty && isOcrSynthetic(candidate) -> {
                    val conf = if (scan.autoCashOutConfidence > 0f && id in setOf(ControlId.TOGGLE_AUTO_CASH_OUT, ControlId.INPUT_ACO_VALUE)) {
                        scan.autoCashOutConfidence
                    } else {
                        0.85f
                    }
                    ResolvedTarget(
                        controlId = id,
                        source = ResolutionLevel.VISUAL_OCR,
                        bounds = candidate.bounds,
                        target = candidate,
                        confidence = conf,
                        state = switchState,
                        numericValue = numericVal
                    )
                }
                sourceHint == "OCR" && (switchState != null || numericVal != null) -> {
                    // OCR read a state/value even if tight bounds were unavailable; check calibrated ROI for bounds
                    val roi = calibratedRois[id]
                    val roiBounds = if (roi != null && viewport != null) {
                        if (!roi.isCompatibleWith(viewport, currentOrientation)) {
                            orientationMismatch += id
                            null
                        } else {
                            roi.toScreenBounds(viewport, currentOrientation)
                        }
                    } else {
                        null
                    }
                    ResolvedTarget(
                        controlId = id,
                        source = if (roiBounds != null) ResolutionLevel.CALIBRATED_ROI else ResolutionLevel.VISUAL_OCR,
                        bounds = roiBounds,
                        target = roiBounds?.let { syntheticTarget(id, it) },
                        confidence = if (scan.autoCashOutConfidence > 0f) scan.autoCashOutConfidence else 0.80f,
                        state = switchState,
                        numericValue = numericVal
                    )
                }
                calibratedRois[id] != null && viewport != null -> {
                    val roi = calibratedRois.getValue(id)
                    if (!roi.isCompatibleWith(viewport, currentOrientation)) {
                        orientationMismatch += id
                        ResolvedTarget(
                            controlId = id,
                            source = ResolutionLevel.NONE,
                            diagnostic = "Calibrated region invalid for current orientation or aspect ratio"
                        )
                    } else {
                        val b = roi.toScreenBounds(viewport, currentOrientation)
                        if (b != null) {
                            ResolvedTarget(
                                controlId = id,
                                source = ResolutionLevel.CALIBRATED_ROI,
                                bounds = b,
                                target = syntheticTarget(id, b),
                                confidence = 0.78f,
                                state = switchState,
                                numericValue = numericVal
                            )
                        } else {
                            ResolvedTarget(
                                controlId = id,
                                source = ResolutionLevel.NONE,
                                diagnostic = "Calibrated region fell outside game viewport"
                            )
                        }
                    }
                }
                else -> ResolvedTarget(controlId = id, source = ResolutionLevel.NONE)
            }

            val hitOverlay = (id in scan.occludedControls) || isOverlayOccluding(base.bounds, effectiveOverlay)
            if (hitOverlay) {
                occluded += id
            }
            return base.copy(
                occludedByOverlay = hitOverlay,
                diagnostic = if (hitOverlay) "Covered by BetManager overlay" else base.diagnostic
            )
        }

        resolved[ControlId.TAB_BET] = resolveOne(ControlId.TAB_BET, scan.betTabButton)
        resolved[ControlId.TAB_AUTO] = resolveOne(ControlId.TAB_AUTO, scan.autoTabButton)
        resolved[ControlId.TOGGLE_AUTO_BET] = resolveOne(ControlId.TOGGLE_AUTO_BET, scan.autoBetSwitchTarget)
        resolved[ControlId.TOGGLE_AUTO_CASH_OUT] = resolveOne(
            id = ControlId.TOGGLE_AUTO_CASH_OUT,
            candidate = scan.autoCashOutSwitchTarget,
            switchState = scan.autoCashOutState.takeIf { it != SwitchState.UNREADABLE },
            sourceHint = scan.autoCashOutStateSource
        )
        resolved[ControlId.INPUT_ACO_VALUE] = resolveOne(
            id = ControlId.INPUT_ACO_VALUE,
            candidate = scan.autoCashOutTargetField,
            numericVal = scan.autoCashOutTarget,
            sourceHint = scan.autoCashOutTargetSource
        )
        resolved[ControlId.BTN_BET] = resolveOne(ControlId.BTN_BET, scan.betButton)
        resolved[ControlId.BTN_EXIT] = resolveOne(ControlId.BTN_EXIT, scan.exitControlTargets.firstOrNull())

        val inferredTab = when {
            scan.activeTab != ActiveTabState.UNKNOWN -> scan.activeTab
            resolved[ControlId.TOGGLE_AUTO_CASH_OUT]?.isResolved == true ||
                resolved[ControlId.INPUT_ACO_VALUE]?.isResolved == true -> ActiveTabState.AUTO
            else -> ActiveTabState.UNKNOWN
        }

        return TargetResolutionBundle(
            targets = resolved,
            activeTab = inferredTab,
            occludedControls = occluded,
            treeEmpty = scan.treeEmpty,
            orientationMismatchRois = orientationMismatch
        )
    }

    private fun syntheticTarget(id: ControlId, bounds: RectBounds): UiTarget = UiTarget(
        nodeId = "roi_${id.key}",
        bounds = bounds,
        text = id.label,
        contentDescription = "Calibrated ${id.label}",
        viewId = "calibrated_${id.key}",
        className = "CalibratedRoi",
        isEditable = id == ControlId.INPUT_ACO_VALUE,
        isClickable = true,
        isEnabled = true,
        isVisible = true,
        isCheckable = id == ControlId.TOGGLE_AUTO_CASH_OUT || id == ControlId.TOGGLE_AUTO_BET
    )
}

/** Exact diagnostic codes for Auto Cash Out switch activation and overlay interference. */
enum class AutoCashOutDiagnosticCode {
    ACO_SWITCH_NOT_FOUND,
    ACO_SWITCH_STATE_UNKNOWN,
    ACO_SWITCH_TAP_FAILED,
    ACO_SWITCH_VERIFY_FAILED,
    OVERLAY_BLOCKING_ACO_SWITCH,
    OVERLAY_BLOCKING_ACO_INPUT,
    OVERLAY_HIDE_FAILED,
    OVERLAY_RESTORE_FAILED
}

/**
 * Allows Auto Cash Out interaction sequences to temporarily hide or clear interfering
 * BetManager overlay windows while preserving their exact state and positions for safe restore.
 */
interface OverlayInteractionController {
    /** Returns overlay window rectangles overlapping [targetBounds], or all visible overlay bounds if null. */
    fun overlappingBounds(targetBounds: RectBounds?): List<RectBounds>

    /** Temporarily hides/removes interfering overlay windows; returns true only once confirmed unobstructed. */
    suspend fun hideTemporarily(targetBounds: RectBounds?): Boolean

    /**
     * Restores any temporarily hidden overlay windows with their preserved state and position.
     * When [waitForKeyboardClose] is true, defers restoration while the IME keyboard is visible.
     */
    suspend fun restoreAfterInteraction(waitForKeyboardClose: Boolean = true): Boolean
}
