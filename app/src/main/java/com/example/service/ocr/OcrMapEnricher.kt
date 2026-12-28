package com.example.service.ocr

import com.example.service.GamePhase
import com.example.service.ScreenMap
import com.example.service.SwitchState
import kotlin.math.abs

/**
 * Merges OCR evidence into an accessibility-built ScreenMap.
 *
 * Priority: 1) fresh accessibility values are kept as they are,
 * 2) OCR fills only MISSING values, and only when fresh + confident + repeated by the previous frame,
 * 3) an OCR value that contradicts a readable accessibility value is never trusted: the field is downgraded
 *    to "unreadable" (state) / null (target) so the existing "do not bet without verified Auto Cash Out" rule aborts safely.
 * Nothing here taps, types or navigates; the engine stays the only actor.
 */
class OcrMapEnricher(
    private val maxFrameAgeMs: Long = 2_000L,
    private val repeatWindowMs: Long = 3_500L,
    private val highConfidence: Float = 0.85f,
    private val fillConfidence: Float = 0.75f
) {
    private var prev: OcrReading? = null
    private var prevAtMs: Long = 0L

    fun reset() { prev = null; prevAtMs = 0L }

    fun enrich(
        map: ScreenMap,
        frame: OcrFrame?,
        nowMs: Long = frame?.capturedAtMs ?: map.timestampMs,
        calibratedRois: Map<com.example.service.ControlId, com.example.service.NormalizedRoi> = emptyMap()
    ): ScreenMap {
        if (frame == null || nowMs - frame.capturedAtMs > maxFrameAgeMs || nowMs < frame.capturedAtMs - 50L) return map
        val hint = listOfNotNull(map.siteUrl, map.platformHost, map.fullUrl, map.packageName).joinToString(" ")
        val cur = OcrScreenInterpreter.interpret(frame, OcrPlatformProfile.forHint(hint), calibratedRois)
        val before = prev
        val repeated = before != null && (frame.capturedAtMs - prevAtMs) in 0..repeatWindowMs
        prev = cur
        prevAtMs = frame.capturedAtMs
        var m = map
        val used = mutableListOf<String>()
        val conflicts = mutableListOf<String>()
        if (m.viewportBounds == null && frame.width > 0 && frame.height > 0) {
            m = m.copy(viewportBounds = com.example.service.RectBounds(0, 0, frame.width, frame.height))
        }
        if (frame.excludedRegions.isNotEmpty()) {
            m = m.copy(excludedOverlayBounds = (m.excludedOverlayBounds + frame.excludedRegions).distinct())
        }
        if (cur.occludedControls.isNotEmpty()) {
            m = m.copy(occludedControls = m.occludedControls + cur.occludedControls)
            used += "occludedControls"
        }
        if (cur.exitControls.isNotEmpty()) {
            val protectedGameBounds = listOfNotNull(
                m.betButton,
                m.cancelButton,
                m.cashOutButton,
                m.stakeField,
                m.stakeMinusButton,
                m.stakePlusButton,
                m.autoCashOutSwitchTarget,
                m.autoCashOutTargetField
            ).map { it.bounds }.filter { !it.isEmpty }
            val filteredExits = cur.exitControls.filter { exit ->
                protectedGameBounds.none { it.overlaps(exit.bounds) }
            }
            if (filteredExits.isNotEmpty()) {
                val mergedExits = (m.exitControlTargets + filteredExits).distinctBy {
                    "${it.primaryText().lowercase()}|${it.bounds.left},${it.bounds.top},${it.bounds.right},${it.bounds.bottom}"
                }
                m = m.copy(exitControlTargets = mergedExits)
                used += "exitControls"
            }
        }
        if (cur.gameRegion == null) {
            return if (used.isEmpty()) m else m.copy(ocrEvidence = OcrEvidenceSummary(frame.capturedAtMs, used, conflicts))
        }

        // Flag empty Accessibility tree when Accessibility found no inner game controls yet OCR sees the game.
        val a11yHadNoInnerControls = m.betButton == null &&
            m.cancelButton == null &&
            m.cashOutButton == null &&
            m.stakeField == null &&
            m.autoTabButton == null &&
            m.autoCashOutSwitchTarget == null &&
            m.autoCashOutTargetField == null
        if (a11yHadNoInnerControls) {
            m = m.copy(treeEmpty = true)
            used += "treeEmpty"
        }

        // Promote wrapper-classified screens (e.g. betPawa bottom chrome "Deposit"/"×" classified as PLATFORM_HOME)
        // when OCR sees the real Aviator game, unless Accessibility explicitly classified a LOGIN_SCREEN.
        if (m.platformScreenType != com.example.service.PlatformScreenType.LOGIN_SCREEN &&
            m.platformScreenType != com.example.service.PlatformScreenType.GAME_ACTIVE
        ) {
            m = m.copy(platformScreenType = com.example.service.PlatformScreenType.GAME_ACTIVE)
            used += "gameActive"
        }
        if (m.detectedGameId.isNullOrBlank() && !cur.detectedGameId.isNullOrBlank()) {
            m = m.copy(
                detectedGameId = cur.detectedGameId,
                gameName = cur.gameName ?: m.gameName
            )
            used += "detectedGameId"
        }

        // Tab & control bounds from OCR (single high-confidence frame ok for UI awareness & tab navigation)
        if (m.betTabButton == null && cur.betTabTarget != null) {
            m = m.copy(betTabButton = cur.betTabTarget.value); used += "betTab"
        }
        if (m.autoTabButton == null && cur.autoTabTarget != null) {
            m = m.copy(autoTabButton = cur.autoTabTarget.value); used += "autoTab"
        }
        if (m.activeTab == com.example.service.ActiveTabState.UNKNOWN && cur.activeTab != null) {
            m = m.copy(activeTab = cur.activeTab.value); used += "activeTab"
        }
        if (m.autoBetSwitchTarget == null && cur.autoBetSwitchTarget != null) {
            m = m.copy(autoBetSwitchTarget = cur.autoBetSwitchTarget.value); used += "autoBetSwitch"
        }
        if (m.autoCashOutSwitchTarget == null && cur.autoCashOutSwitchTarget != null) {
            m = m.copy(autoCashOutSwitchTarget = cur.autoCashOutSwitchTarget.value); used += "autoCashOutSwitch"
        }
        if (m.autoCashOutTargetField == null && cur.autoCashOutTargetField != null) {
            m = m.copy(autoCashOutTargetField = cur.autoCashOutTargetField.value); used += "autoCashOutTargetField"
        }
        if (m.autoCashOutClearButton == null && cur.autoCashOutClearTarget != null) {
            m = m.copy(autoCashOutClearButton = cur.autoCashOutClearTarget.value); used += "autoCashOutClear"
        }
        val anchorBetBounds = m.betButton?.bounds ?: cur.betButtonTarget?.value?.bounds
        val acoRowBounds = listOfNotNull(
            m.autoCashOutSwitchTarget?.bounds,
            m.autoCashOutTargetField?.bounds,
            cur.autoCashOutSwitchTarget?.value?.bounds,
            cur.autoCashOutTargetField?.value?.bounds
        ).filter { !it.isEmpty }
        fun overlapsAcoRow(bounds: com.example.service.RectBounds): Boolean =
            acoRowBounds.any { aco ->
                aco.overlaps(bounds) ||
                    (aco.verticalOverlap(bounds) > 0 && abs(aco.centerY - bounds.centerY) <= maxOf(aco.height, bounds.height, 24))
            }

        if (m.cancelButton == null && cur.cancelButtonTarget != null) {
            val cand = cur.cancelButtonTarget.value
            val matchesSlot = anchorBetBounds == null || anchorBetBounds.overlaps(cand.bounds)
            if (matchesSlot && !overlapsAcoRow(cand.bounds)) {
                m = m.copy(cancelButton = cand); used += "cancelButton"
            }
        }
        if (m.cashOutButton == null && cur.cashOutButtonTarget != null) {
            val cand = cur.cashOutButtonTarget.value
            val matchesSlot = anchorBetBounds == null || anchorBetBounds.overlaps(cand.bounds)
            if (matchesSlot && !overlapsAcoRow(cand.bounds)) {
                m = m.copy(cashOutButton = cand); used += "cashOutButton"
            }
        }
        if (m.betButton == null && m.cancelButton == null && cur.betButtonTarget != null) {
            val candidate = cur.betButtonTarget.value
            val protectedBounds = listOfNotNull(
                m.stakeField?.bounds,
                m.autoBetSwitchTarget?.bounds,
                m.autoCashOutSwitchTarget?.bounds,
                m.autoCashOutTargetField?.bounds
            ).filter { !it.isEmpty }
            if (protectedBounds.none { it.overlaps(candidate.bounds) }) {
                m = m.copy(betButton = candidate); used += "betButton"
            }
        }
        if (m.stakeField == null && cur.stakeFieldTarget != null) {
            val candidate = cur.stakeFieldTarget.value
            val protectedBounds = listOfNotNull(
                m.betButton?.bounds,
                m.cancelButton?.bounds,
                m.cashOutButton?.bounds,
                m.autoCashOutSwitchTarget?.bounds,
                m.autoCashOutTargetField?.bounds
            ).filter { !it.isEmpty }
            if (protectedBounds.none { it.overlaps(candidate.bounds) }) {
                m = m.copy(stakeField = candidate); used += "stakeField"
            }
        }
        if (cur.autoCashOutConfidence > 0f) {
            m = m.copy(
                autoCashOutConfidence = cur.autoCashOutConfidence,
                lowConfidenceAutoCashOut = cur.lowConfidenceAutoCashOut
            )
        } else if (cur.lowConfidenceAutoCashOut) {
            m = m.copy(lowConfidenceAutoCashOut = true)
        }

        fun <T> same(a: Evidence<T>?, b: Evidence<T>?, eq: (T, T) -> Boolean) =
            repeated && a != null && b != null && eq(a.value, b.value)
        val dEq = { a: Double, b: Double -> abs(a - b) < 0.0051 }

        // phase
        val singleHighConfFlight = cur.phase == GamePhase.IN_FLIGHT &&
            cur.liveMultiplier != null &&
            cur.liveMultiplier.confidence >= highConfidence
        if ((m.phase == GamePhase.UNKNOWN || (m.phase == GamePhase.BETTING_OPEN && m.betButton == null && singleHighConfFlight)) &&
            cur.phase != GamePhase.UNKNOWN &&
            ((repeated && before!!.phase == cur.phase) || singleHighConfFlight)
        ) {
            m = m.copy(phase = cur.phase); used += "phase"
        }
        // live multiplier: never a historical chip (interpreter already excludes the ribbon row)
        if (m.liveMultiplier == null && cur.liveMultiplier != null && cur.phase == GamePhase.IN_FLIGHT) {
            val prevLive = before?.liveMultiplier
            val risingOrSame = repeated && prevLive != null && cur.liveMultiplier.value >= prevLive.value - 0.01
            if (cur.liveMultiplier.confidence >= highConfidence || risingOrSame) {
                val upgradedPhase = if (m.phase == GamePhase.UNKNOWN || (m.phase == GamePhase.BETTING_OPEN && m.betButton == null)) {
                    GamePhase.IN_FLIGHT
                } else {
                    m.phase
                }
                m = m.copy(liveMultiplier = cur.liveMultiplier.value, phase = upgradedPhase)
                used += "liveMultiplier"
            }
        }
        // actual crash multiplier (needs a repeated reading so a half-drawn number is never recorded)
        if (m.lastCrashMultiplier == null && same(before?.crashMultiplier, cur.crashMultiplier, dEq)) {
            m = m.copy(lastCrashMultiplier = cur.crashMultiplier!!.value, phase = GamePhase.CRASHED); used += "crash"
        }
        // history ribbon only when accessibility has none and two frames agree
        if (m.ribbonMultipliers.isEmpty() && cur.ribbon.size >= 3 && repeated && before!!.ribbon == cur.ribbon) {
            m = m.copy(ribbonMultipliers = cur.ribbon); used += "ribbon"
        }
        // balance
        if (m.balance == null && cur.balance != null && cur.balance.confidence >= fillConfidence &&
            same(before?.balance, cur.balance, dEq)
        ) {
            m = m.copy(balance = cur.balance.value, currency = cur.currency ?: m.currency); used += "balance"
        }
        // Auto Cash Out state
        val ocrState = cur.autoCashOutState
        if (ocrState != null) {
            if (m.autoCashOutState == SwitchState.UNREADABLE) {
                if (ocrState.confidence >= fillConfidence && same(before?.autoCashOutState, ocrState) { a, b -> a == b }) {
                    m = m.copy(autoCashOutState = ocrState.value, autoCashOutStateSource = EvidenceSource.OCR.name); used += "autoCashOutState"
                }
            } else if (ocrState.value != m.autoCashOutState && ocrState.confidence >= highConfidence) {
                conflicts += "autoCashOutState a11y=${m.autoCashOutState} ocr=${ocrState.value}"
            }
        }
        // Auto Cash Out target
        val ocrTarget = cur.autoCashOutTarget
        if (ocrTarget != null) {
            val a11y = m.autoCashOutTarget
            val targetFillMinConf = if (cur.autoCashOutTargetField != null) minOf(fillConfidence, 0.60f) else fillConfidence
            if (a11y == null) {
                if (ocrTarget.confidence >= targetFillMinConf && same(before?.autoCashOutTarget, ocrTarget, dEq)) {
                    m = m.copy(autoCashOutTarget = ocrTarget.value, autoCashOutTargetSource = EvidenceSource.OCR.name); used += "autoCashOutTarget"
                }
            } else if (abs(a11y - ocrTarget.value) > 0.05 && ocrTarget.confidence >= highConfidence) {
                conflicts += "autoCashOutTarget a11y=$a11y ocr=${ocrTarget.value}"
            }
        }
        // cash-out confirmation / payout (supporting evidence for the existing settlement logic)
        if (m.cashedOutMultiplier == null && same(before?.cashedOutMultiplier, cur.cashedOutMultiplier, dEq)) {
            m = m.copy(cashedOutMultiplier = cur.cashedOutMultiplier!!.value); used += "cashedOutMultiplier"
        }
        if (m.winBannerAmount == null && same(before?.payout, cur.payout, dEq)) {
            m = m.copy(winBannerAmount = cur.payout!!.value); used += "payout"
        }

        return if (used.isEmpty() && conflicts.isEmpty()) m
        else m.copy(ocrEvidence = OcrEvidenceSummary(frame.capturedAtMs, used, conflicts))
    }
}
