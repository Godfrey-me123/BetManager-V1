package com.example.service.ocr

import com.example.service.RectBounds

/** One recognised text line from a screenshot (pixel coordinates of the screenshot). */
data class OcrLine(
    val text: String,
    val bounds: RectBounds,
    /** 0.0..1.0. Engines that expose no confidence should pass a conservative value (e.g. 0.8). */
    val confidence: Float = 0.8f
) {
    val centerY: Float get() = bounds.centerY
    val height: Int get() = bounds.height
}

/** Word/element token within a recognised OCR line, used to split horizontally separated UI controls. */
data class OcrWord(
    val text: String,
    val bounds: RectBounds,
    val confidence: Float = 0.8f
)

/** Raw ARGB pixels of a cropped region (used only for visual switch analysis). */
class ArgbRegion(val width: Int, val height: Int, val pixels: IntArray)

fun interface PixelSource {
    fun region(bounds: RectBounds): ArgbRegion?
}

/** A single screenshot reading. OCR never acts on the screen; it only produces this evidence. */
data class OcrFrame(
    val lines: List<OcrLine>,
    val width: Int,
    val height: Int,
    val capturedAtMs: Long,
    val pixels: PixelSource? = null,
    /** Regions that belong to BetManager's own overlay; text inside them is ignored. */
    val excludedRegions: List<RectBounds> = emptyList(),
    val onDispose: (() -> Unit)? = null
)

enum class EvidenceSource { ACCESSIBILITY, OCR, NONE }

/** A value plus where it came from, when, and how sure we are. */
data class Evidence<T>(
    val value: T,
    val source: EvidenceSource,
    val atMs: Long,
    val confidence: Float
)

/** Raw interpretation of ONE frame (not yet validated across frames). */
data class OcrReading(
    val gameRegion: RectBounds? = null,
    val phase: com.example.service.GamePhase = com.example.service.GamePhase.UNKNOWN,
    val liveMultiplier: Evidence<Double>? = null,
    val crashMultiplier: Evidence<Double>? = null,
    val ribbon: List<Double> = emptyList(),
    val balance: Evidence<Double>? = null,
    val currency: String? = null,
    val autoCashOutState: Evidence<com.example.service.SwitchState>? = null,
    val autoCashOutTarget: Evidence<Double>? = null,
    val cashedOutMultiplier: Evidence<Double>? = null,
    val payout: Evidence<Double>? = null,
    val exitControls: List<com.example.service.UiTarget> = emptyList(),
    val betTabTarget: Evidence<com.example.service.UiTarget>? = null,
    val autoTabTarget: Evidence<com.example.service.UiTarget>? = null,
    val activeTab: Evidence<com.example.service.ActiveTabState>? = null,
    val autoBetSwitchTarget: Evidence<com.example.service.UiTarget>? = null,
    val autoCashOutSwitchTarget: Evidence<com.example.service.UiTarget>? = null,
    val autoCashOutTargetField: Evidence<com.example.service.UiTarget>? = null,
    val autoCashOutClearTarget: Evidence<com.example.service.UiTarget>? = null,
    val betButtonTarget: Evidence<com.example.service.UiTarget>? = null,
    val cancelButtonTarget: Evidence<com.example.service.UiTarget>? = null,
    val cashOutButtonTarget: Evidence<com.example.service.UiTarget>? = null,
    val stakeFieldTarget: Evidence<com.example.service.UiTarget>? = null,
    val detectedGameId: String? = null,
    val gameName: String? = null,
    val occludedControls: Set<com.example.service.ControlId> = emptySet(),
    val autoCashOutConfidence: Float = 0f,
    val lowConfidenceAutoCashOut: Boolean = false
) {
    val isEmpty: Boolean
        get() = gameRegion == null && exitControls.isEmpty() && occludedControls.isEmpty()
}

/** Compact record attached to a ScreenMap so the engine/logs can see what came from OCR. */
data class OcrEvidenceSummary(
    val atMs: Long,
    val usedFields: List<String>,
    val conflicts: List<String>
)
