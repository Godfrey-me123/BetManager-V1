package com.example.service.ocr

import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.SwitchState

/** Per-platform tuning. Shared extraction rules; only data differs. */
data class OcrPlatformProfile(
    val id: String,
    /** Fraction of frame height (from top) in which balance is searched when no "Balance" label exists. */
    val balanceBandFraction: Float = 0.22f,
    val minOcrConfidence: Float = 0.55f,
    val minAcoConfidence: Float = 0.72f
) {
    companion object {
        val BETPAWA = OcrPlatformProfile("betpawa")
        val BETWAY = OcrPlatformProfile("betway", balanceBandFraction = 0.18f)
        val GENERIC = OcrPlatformProfile("generic")

        fun forHint(hint: String?): OcrPlatformProfile {
            val h = hint?.lowercase().orEmpty()
            return when {
                h.contains("betway") -> BETWAY
                h.contains("betpawa") -> BETPAWA
                else -> GENERIC
            }
        }
    }
}

/**
 * Turns ONE OCR frame into raw readings. Pure function: no touch, no navigation, no decisions.
 * The game region is located first; everything outside it (ads, page text, BetManager overlay) is ignored.
 */
object OcrScreenInterpreter {

    private val GAME_ANCHORS = listOf(
        "flew away", "auto cash", "auto-cash", "auto bet", "autobet",
        "cash out", "cashout", "next round", "place your bet", "aviator",
        "all bets", "total win", "bet tzs"
    )
    private val OVERLAY_KEYWORDS = listOf(
        "betmanager", "game aco", "timed cashout", "drag cash", "cont. rec", "full screen"
    )

    fun interpret(
        frame: OcrFrame,
        profile: OcrPlatformProfile = OcrPlatformProfile.GENERIC,
        calibratedRois: Map<com.example.service.ControlId, com.example.service.NormalizedRoi> = emptyMap()
    ): OcrReading {
        val rawNonOverlay = frame.lines
            .filter { l -> frame.excludedRegions.none { it.overlaps(l.bounds) } }
            .filter { l ->
                val lower = l.text.lowercase()
                OVERLAY_KEYWORDS.none { lower.contains(it) }
            }
        val nonOverlayLines = expandMergedControlLines(rawNonOverlay)
        val lines = nonOverlayLines.filter { it.confidence >= profile.minOcrConfidence }

        val viewport = if (frame.width > 0 && frame.height > 0) {
            RectBounds(0, 0, frame.width, frame.height)
        } else null

        // Check calibrated ROIs against excluded overlay regions even when text is covered
        val occluded = linkedSetOf<com.example.service.ControlId>()
        if (viewport != null && frame.excludedRegions.isNotEmpty()) {
            for ((cid, roi) in calibratedRois) {
                val b = roi.toScreenBounds(viewport) ?: continue
                if (com.example.service.TargetSpecResolver.isOverlayOccluding(b, frame.excludedRegions)) {
                    occluded += cid
                }
            }
        }

        if (lines.isEmpty()) {
            return OcrReading(occludedControls = occluded)
        }

        // 0. Check Bet/Auto tab pair even before anchor check so an Auto-tab-only crop counts as a game panel
        val (rawBetTab, rawAutoTab) = detectTabPair(lines)
        val hasTabPair = rawBetTab != null && rawAutoTab != null

        // 1. Game region from anchors
        val anchors = lines.filter { l -> GAME_ANCHORS.any { l.text.lowercase().contains(it) } || isMultiplierLabel(l) }.toMutableList()
        if (hasTabPair) {
            anchors += rawBetTab!!
            anchors += rawAutoTab!!
        }
        val multAnchors = findRibbonRow(anchors.filter { isMultiplierLabel(it) })
        val hasStrongAnchor = hasTabPair ||
            anchors.any { l -> GAME_ANCHORS.any { l.text.lowercase().contains(it) } } ||
            (multAnchors.size >= 3 && anchors.any { it !in multAnchors && isMultiplierLabel(it) && it.height >= frame.height * 0.035f })
        if (!hasStrongAnchor) {
            val nonGameExits = detectOcrExitControls(lines, frame, acoLabel = null)
            return OcrReading(exitControls = nonGameExits, occludedControls = occluded)
        }
        val region = RectBounds(
            left = 0,
            top = (anchors.minOf { it.bounds.top } - frame.height / 10).coerceAtLeast(0),
            right = frame.width,
            bottom = (anchors.maxOf { it.bounds.bottom } + frame.height / 20).coerceAtMost(frame.height)
        )
        val inGame = lines.filter { region.overlaps(it.bounds) }
        val inGameAllConf = nonOverlayLines.filter { region.overlaps(it.bounds) }

        // 2. Multipliers: ribbon (history row) vs live (large, isolated)
        val mults = inGame.filter { isMultiplierLabel(it) }
        val ribbonRow = findRibbonRow(mults)
        val ribbonIds = ribbonRow.toSet()
        val ribbonValues = ribbonRow.sortedBy { it.bounds.left }
            .mapNotNull { OcrNumberParser.parseMultiplierLabel(it.text) }
        val acoLabel = inGameAllConf.firstOrNull { isAutoCashOutLabel(it.text) }
        val detectedExitControls = detectOcrExitControls(lines, frame, acoLabel = acoLabel)
        val autoBetLabel = inGame.firstOrNull { isAutoBetLabel(it.text) }
        val candidates = mults.filter { it !in ribbonIds && (acoLabel == null || !sameRow(it, acoLabel)) }
        val medianRibbonH = ribbonRow.map { it.height }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        val minHeight = maxOf(frame.height * 0.035f, medianRibbonH * 1.6f)
        val big = candidates.filter { it.height >= minHeight }.maxByOrNull { it.height }

        val flew = inGame.any { it.text.lowercase().contains("flew away") }
        val waiting = inGame.any {
            val t = it.text.lowercase()
            t.contains("next round") || t.contains("place your bet") || t.contains("waiting")
        }

        var phase = GamePhase.UNKNOWN
        var live: Evidence<Double>? = null
        var crash: Evidence<Double>? = null
        val bigValue = big?.let { OcrNumberParser.parseMultiplierLabel(it.text) }
        if (big != null && bigValue != null) {
            val sizeFactor = (big.height / (frame.height * 0.08f)).coerceIn(0.6f, 1f)
            val ev = Evidence(bigValue, EvidenceSource.OCR, frame.capturedAtMs, (big.confidence * sizeFactor).coerceIn(0f, 1f))
            if (flew) { crash = ev; phase = GamePhase.CRASHED } else { live = ev; phase = GamePhase.IN_FLIGHT }
        } else if (flew) {
            phase = GamePhase.CRASHED // crash banner but multiplier unreadable: no value invented
        } else if (waiting) {
            phase = GamePhase.BETTING_OPEN
        }

        // 3. Balance
        val (balance, currency) = readBalance(lines, frame, profile)

        // 4. Tabs (Bet / Auto) and Active Tab state
        val betTabTarget = rawBetTab?.let {
            Evidence(
                value = com.example.service.UiTarget(
                    nodeId = "ocr_tab_bet",
                    bounds = it.bounds,
                    text = it.text.trim(),
                    contentDescription = "OCR Bet tab",
                    viewId = "ocr_tab_bet",
                    className = "OcrTab",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                source = EvidenceSource.OCR,
                atMs = frame.capturedAtMs,
                confidence = it.confidence
            )
        }
        val autoTabTarget = rawAutoTab?.let {
            Evidence(
                value = com.example.service.UiTarget(
                    nodeId = "ocr_tab_auto",
                    bounds = it.bounds,
                    text = it.text.trim(),
                    contentDescription = "OCR Auto tab",
                    viewId = "ocr_tab_auto",
                    className = "OcrTab",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                source = EvidenceSource.OCR,
                atMs = frame.capturedAtMs,
                confidence = it.confidence
            )
        }
        if (rawBetTab != null && com.example.service.TargetSpecResolver.isOverlayOccluding(rawBetTab.bounds, frame.excludedRegions)) {
            occluded += com.example.service.ControlId.TAB_BET
        }
        if (rawAutoTab != null && com.example.service.TargetSpecResolver.isOverlayOccluding(rawAutoTab.bounds, frame.excludedRegions)) {
            occluded += com.example.service.ControlId.TAB_AUTO
        }

        var activeTabEv: Evidence<com.example.service.ActiveTabState>? = null
        if (rawBetTab != null && rawAutoTab != null) {
            val visualTab = if (frame.pixels != null) {
                val (betSampleRect, autoSampleRect) = expandTabSampleBounds(rawBetTab.bounds, rawAutoTab.bounds, frame.width, frame.height)
                val bPx = frame.pixels.region(betSampleRect) ?: frame.pixels.region(rawBetTab.bounds)
                val aPx = frame.pixels.region(autoSampleRect) ?: frame.pixels.region(rawAutoTab.bounds)
                if (bPx != null && aPx != null) SwitchVisualAnalyzer.detectActiveTab(bPx, aPx)
                else com.example.service.ActiveTabState.UNKNOWN
            } else {
                com.example.service.ActiveTabState.UNKNOWN
            }
            val inferredTab = when {
                visualTab != com.example.service.ActiveTabState.UNKNOWN -> visualTab
                acoLabel != null || autoBetLabel != null -> com.example.service.ActiveTabState.AUTO
                else -> com.example.service.ActiveTabState.BET
            }
            activeTabEv = Evidence(
                value = inferredTab,
                source = EvidenceSource.OCR,
                atMs = frame.capturedAtMs,
                confidence = if (visualTab != com.example.service.ActiveTabState.UNKNOWN) 0.90f else 0.80f
            )
        } else if (acoLabel != null || autoBetLabel != null) {
            activeTabEv = Evidence(
                value = com.example.service.ActiveTabState.AUTO,
                source = EvidenceSource.OCR,
                atMs = frame.capturedAtMs,
                confidence = 0.82f
            )
        }

        // 4b. Auto Bet switch target (optional control in Auto tab)
        var autoBetSwitchEv: Evidence<com.example.service.UiTarget>? = null
        if (autoBetLabel != null) {
            val row = inGame.filter { it !== autoBetLabel && sameRow(it, autoBetLabel) && it.bounds.left > autoBetLabel.bounds.right }
            val swBounds = computeSwitchBounds(autoBetLabel, row, frame.width)
            if (!swBounds.isEmpty) {
                if (com.example.service.TargetSpecResolver.isOverlayOccluding(swBounds, frame.excludedRegions)) {
                    occluded += com.example.service.ControlId.TOGGLE_AUTO_BET
                }
                autoBetSwitchEv = Evidence(
                    value = com.example.service.UiTarget(
                        nodeId = "ocr_aco_autobet_switch",
                        bounds = swBounds,
                        text = "Auto Bet",
                        contentDescription = "OCR Auto Bet switch",
                        viewId = "ocr_toggle_auto_bet",
                        className = "OcrSwitch",
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true,
                        isCheckable = true
                    ),
                    source = EvidenceSource.OCR,
                    atMs = frame.capturedAtMs,
                    confidence = autoBetLabel.confidence
                )
            }
        }

        // 4c. Auto Cash Out switch, target field, confidence & overlay occlusion
        var acoState: Evidence<SwitchState>? = null
        var acoTarget: Evidence<Double>? = null
        var acoSwitchTargetEv: Evidence<com.example.service.UiTarget>? = null
        var acoTargetFieldEv: Evidence<com.example.service.UiTarget>? = null
        var acoConfidence = 0f
        var acoLowConfidence = false

        var acoClearTargetEv: Evidence<com.example.service.UiTarget>? = null

        if (acoLabel != null) {
            val rowAllConf = inGameAllConf.filter { it !== acoLabel && sameRow(it, acoLabel) }
            val row = rowAllConf.filter { it.confidence >= profile.minOcrConfidence }
            val rightItems = row.filter { it.bounds.left > acoLabel.bounds.right }.sortedBy { it.bounds.left }
            val textState = row.firstOrNull { it.text.trim().lowercase() in setOf("on", "off") }
            val targetPair = rowAllConf
                .filter { it.bounds.left >= acoLabel.bounds.left }
                .mapNotNull { l -> OcrNumberParser.parseTargetValue(l.text)?.let { l to it } }
                .firstOrNull()

            // Determine switch ROI strictly between the label and the target field (if present)
            val rightBoundForSwitch = targetPair?.first?.bounds?.left ?: rightItems.firstOrNull { it !== textState }?.bounds?.left
            val switchBounds = textState?.bounds ?: computeSwitchBounds(
                label = acoLabel,
                rightRow = rightItems,
                frameWidth = frame.width,
                hardRightLimit = rightBoundForSwitch
            )

            // Flag overlay occlusion on expected switch/target areas even if pixels/text are hidden
            if (!switchBounds.isEmpty && com.example.service.TargetSpecResolver.isOverlayOccluding(switchBounds, frame.excludedRegions)) {
                occluded += com.example.service.ControlId.TOGGLE_AUTO_CASH_OUT
            }
            val expectedInputArea = targetPair?.first?.bounds ?: if (!switchBounds.isEmpty) {
                RectBounds(
                    left = (switchBounds.right + 8).coerceAtMost(frame.width - 1),
                    top = acoLabel.bounds.top - acoLabel.height / 4,
                    right = (switchBounds.right + maxOf(acoLabel.height * 4, 140)).coerceAtMost(frame.width),
                    bottom = acoLabel.bounds.bottom + acoLabel.height / 4
                )
            } else {
                RectBounds(0, 0, 0, 0)
            }
            if (!expectedInputArea.isEmpty && com.example.service.TargetSpecResolver.isOverlayOccluding(expectedInputArea, frame.excludedRegions)) {
                occluded += com.example.service.ControlId.INPUT_ACO_VALUE
            }

            if (acoLabel.confidence < profile.minOcrConfidence) {
                acoLowConfidence = true
                acoConfidence = acoLabel.confidence
            }

            var resolvedSwitchBounds = switchBounds
            if (textState != null) {
                val st = if (textState.text.trim().equals("on", true)) SwitchState.ON else SwitchState.OFF
                acoState = Evidence(st, EvidenceSource.OCR, frame.capturedAtMs, textState.confidence)
                acoConfidence = maxOf(acoConfidence, textState.confidence)
                if (textState.confidence < profile.minAcoConfidence) acoLowConfidence = true
            } else if (frame.pixels != null && !switchBounds.isEmpty && com.example.service.ControlId.TOGGLE_AUTO_CASH_OUT !in occluded) {
                frame.pixels.region(switchBounds)?.let { px ->
                    val r = SwitchVisualAnalyzer.analyse(px)
                    r.tightScreenBounds(switchBounds)?.let { tight ->
                        resolvedSwitchBounds = tight
                    }
                    if (r.state != SwitchState.UNREADABLE) {
                        val visualConf = minOf(0.96f, 0.68f + r.confidence * 0.45f)
                        acoState = Evidence(r.state, EvidenceSource.OCR, frame.capturedAtMs, visualConf)
                        acoConfidence = maxOf(acoConfidence, visualConf)
                        if (visualConf < profile.minAcoConfidence) acoLowConfidence = true
                    } else if (r.confidence in 0.01f..0.49f) {
                        acoLowConfidence = true
                    }
                }
            }

            val overlapsTargetField = targetPair != null && !resolvedSwitchBounds.isEmpty &&
                resolvedSwitchBounds.overlaps(targetPair.first.bounds)
            if (overlapsTargetField) {
                resolvedSwitchBounds = RectBounds(0, 0, 0, 0)
            }
            if (!resolvedSwitchBounds.isEmpty && com.example.service.ControlId.TOGGLE_AUTO_CASH_OUT !in occluded) {
                val switchConf = acoState?.confidence ?: acoLabel.confidence
                acoSwitchTargetEv = Evidence(
                    value = com.example.service.UiTarget(
                        nodeId = "ocr_aco_switch",
                        bounds = resolvedSwitchBounds,
                        text = "Auto Cash Out",
                        contentDescription = "OCR Auto Cash Out switch",
                        viewId = "ocr_toggle_auto_cash_out",
                        className = "OcrSwitch",
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true,
                        isCheckable = true,
                        isChecked = when (acoState?.value) {
                            SwitchState.ON -> true
                            SwitchState.OFF -> false
                            else -> null
                        }
                    ),
                    source = EvidenceSource.OCR,
                    atMs = frame.capturedAtMs,
                    confidence = switchConf
                )
            }

            if (targetPair != null) {
                val (tgtLine, tgtVal) = targetPair
                if (acoState?.value == SwitchState.ON && tgtLine.confidence < profile.minOcrConfidence) {
                    acoLowConfidence = true
                }
                acoConfidence = maxOf(acoConfidence, tgtLine.confidence)
                if (tgtLine.confidence >= profile.minOcrConfidence) {
                    acoTarget = Evidence(tgtVal, EvidenceSource.OCR, frame.capturedAtMs, tgtLine.confidence)
                    acoTargetFieldEv = Evidence(
                        value = com.example.service.UiTarget(
                            nodeId = "ocr_aco_target_field",
                            bounds = tgtLine.bounds,
                            text = tgtLine.text.trim(),
                            contentDescription = "OCR Auto Cash Out target field",
                            viewId = "ocr_input_aco_value",
                            className = "OcrEditText",
                            isEditable = true,
                            isClickable = true,
                            isEnabled = true,
                            isVisible = true
                        ),
                        source = EvidenceSource.OCR,
                        atMs = frame.capturedAtMs,
                        confidence = tgtLine.confidence
                    )
                }
                val clearGlyphLine = rowAllConf.firstOrNull { cand ->
                    cand !== tgtLine &&
                        cand.text.trim().lowercase() in setOf("x", "×", "✕", "✖", "✗", "✘") &&
                        cand.bounds.left >= tgtLine.bounds.right - 8 &&
                        (cand.bounds.left - tgtLine.bounds.right) <= maxOf(frame.width * 0.25f, 220f)
                }
                if (clearGlyphLine != null) {
                    acoClearTargetEv = Evidence(
                        value = com.example.service.UiTarget(
                            nodeId = "ocr_aco_clear_btn",
                            bounds = clearGlyphLine.bounds,
                            text = clearGlyphLine.text.trim(),
                            contentDescription = "OCR Auto Cash Out clear button",
                            viewId = "ocr_aco_clear",
                            className = "OcrButton",
                            isClickable = true,
                            isEnabled = true,
                            isVisible = true
                        ),
                        source = EvidenceSource.OCR,
                        atMs = frame.capturedAtMs,
                        confidence = clearGlyphLine.confidence
                    )
                }
            }
        }

        // 4d. Primary Bet / Cancel / CashOut buttons and Stake field (fallback when Accessibility exposes no inner nodes)
        val panelTopY = rawAutoTab?.bounds?.bottom ?: rawBetTab?.bounds?.bottom ?: (frame.height / 3)
        val secondPanelTabTopY = findSecondPanelTabTopY(inGame, rawBetTab, rawAutoTab)
        val basePanelBottomY = acoLabel?.bounds?.bottom?.plus(30)
            ?: inGame.firstOrNull {
                val tl = it.text.trim().lowercase()
                tl == "all bets" || tl == "previous" || tl == "total win"
            }?.bounds?.top
            ?: frame.height
        val panelBottomY = if (secondPanelTabTopY != null && secondPanelTabTopY > panelTopY + 40) {
            minOf(basePanelBottomY, secondPanelTabTopY - 8)
        } else {
            basePanelBottomY
        }

        val betButtonTargetEv = detectOcrBetButton(inGame, rawBetTab, rawAutoTab, panelTopY, panelBottomY, frame.capturedAtMs)
        val cancelButtonTargetEv = detectOcrCancelButton(inGame, betButtonTargetEv?.value, panelTopY, panelBottomY, frame.capturedAtMs)
        val cashOutButtonTargetEv = detectOcrCashOutButton(inGame, acoLabel, betButtonTargetEv?.value, panelTopY, panelBottomY, frame.capturedAtMs)
        val stakeFieldTargetEv = detectOcrStakeField(
            lines = inGame,
            betButton = betButtonTargetEv?.value,
            rawBetTab = rawBetTab,
            acoLabel = acoLabel,
            panelTopY = panelTopY,
            panelBottomY = panelBottomY,
            capturedAtMs = frame.capturedAtMs
        )

        if (phase == GamePhase.UNKNOWN && !flew && big == null && betButtonTargetEv != null && cancelButtonTargetEv == null && ribbonValues.size >= 3) {
            phase = GamePhase.BETTING_OPEN
        }

        // 5. Cash-out confirmation / payout (not the "Cash out" button text)
        var cashed: Evidence<Double>? = null
        var payout: Evidence<Double>? = null
        for (l in inGame) {
            val t = l.text.lowercase()
            if (t.contains("cashed out") || t.contains("you won") || t.contains("you win")) {
                val m = Regex("""(\d{1,4}[.,]\d{1,2})\s*[xX×]""").find(l.text)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
                if (m != null && m >= 1.01 && cashed == null) cashed = Evidence(m, EvidenceSource.OCR, frame.capturedAtMs, l.confidence)
                val rest = Regex("""\d{1,4}[.,]\d{1,2}\s*[xX×]""").replace(l.text, " ")
                val amt = OcrNumberParser.parseAmount(rest.replace(Regex("(?i)cashed out|you won|you win"), " "))
                if (amt != null && amt > 0 && payout == null) payout = Evidence(amt, EvidenceSource.OCR, frame.capturedAtMs, l.confidence)
            }
        }

        val detectedGameName = inGame.firstOrNull { it.text.lowercase().contains("aviator") }?.let { "Aviator" }
            ?: if (hasTabPair || acoLabel != null || ribbonValues.size >= 3) "Aviator" else null
        val detectedGameId = if (detectedGameName != null) "aviator" else null

        return OcrReading(
            gameRegion = region,
            phase = phase,
            liveMultiplier = live,
            crashMultiplier = crash,
            ribbon = ribbonValues,
            balance = balance,
            currency = currency,
            autoCashOutState = acoState,
            autoCashOutTarget = acoTarget,
            cashedOutMultiplier = cashed,
            payout = payout,
            exitControls = detectedExitControls,
            betTabTarget = betTabTarget,
            autoTabTarget = autoTabTarget,
            activeTab = activeTabEv,
            autoBetSwitchTarget = autoBetSwitchEv,
            autoCashOutSwitchTarget = acoSwitchTargetEv,
            autoCashOutTargetField = acoTargetFieldEv,
            autoCashOutClearTarget = acoClearTargetEv,
            betButtonTarget = betButtonTargetEv,
            cancelButtonTarget = cancelButtonTargetEv,
            cashOutButtonTarget = cashOutButtonTargetEv,
            stakeFieldTarget = stakeFieldTargetEv,
            detectedGameId = detectedGameId,
            gameName = detectedGameName,
            occludedControls = occluded,
            autoCashOutConfidence = acoConfidence,
            lowConfidenceAutoCashOut = acoLowConfidence
        )
    }

    private fun expandMergedControlLines(input: List<OcrLine>): List<OcrLine> {
        val out = ArrayList<OcrLine>(input.size + 4)
        for (line in input) {
            val trimmed = line.text.trim()
            val compactLower = trimmed.lowercase().replace(Regex("\\s+"), " ")
            // Handle unsplit "Bet Auto" tab header
            if (compactLower == "bet auto" && line.bounds.width >= 40) {
                val mid = line.bounds.centerX.toInt()
                out += OcrLine("Bet", RectBounds(line.bounds.left, line.bounds.top, mid, line.bounds.bottom), line.confidence)
                out += OcrLine("Auto", RectBounds(mid + 1, line.bounds.top, line.bounds.right, line.bounds.bottom), line.confidence)
                continue
            }
            // Handle unsplit "Auto bet ... Auto Cash Out [value] [x]" row
            val autoCashMatch = Regex("(?i)auto\\s*[-_]?\\s*cash\\s*(?:out)?").find(trimmed)
            val autoBetMatch = Regex("(?i)auto\\s*[-_]?\\s*bet").find(trimmed)
            if (autoCashMatch != null && autoBetMatch != null && autoBetMatch.range.first < autoCashMatch.range.first) {
                val totalLen = trimmed.length.coerceAtLeast(1)
                val acoFracStart = (autoCashMatch.range.first.toFloat() / totalLen).coerceIn(0.15f, 0.85f)
                val splitX = line.bounds.left + (line.bounds.width * acoFracStart).toInt()
                out += OcrLine(
                    trimmed.substring(0, autoCashMatch.range.first).trim(),
                    RectBounds(line.bounds.left, line.bounds.top, (splitX - 2).coerceAtLeast(line.bounds.left + 8), line.bounds.bottom),
                    line.confidence
                )
                out += OcrLine(
                    trimmed.substring(autoCashMatch.range.first).trim(),
                    RectBounds(splitX, line.bounds.top, line.bounds.right, line.bounds.bottom),
                    line.confidence
                )
                continue
            }
            out += line
        }
        return out
    }

    private fun expandTabSampleBounds(
        betBounds: RectBounds,
        autoBounds: RectBounds,
        frameWidth: Int,
        frameHeight: Int
    ): Pair<RectBounds, RectBounds> {
        val midX = (betBounds.right + autoBounds.left) / 2
        val padY = maxOf(6, betBounds.height / 3)
        val padX = maxOf(24, maxOf(betBounds.width, autoBounds.width) / 2)
        val top = (minOf(betBounds.top, autoBounds.top) - padY).coerceAtLeast(0)
        val bottom = (maxOf(betBounds.bottom, autoBounds.bottom) + padY).coerceAtMost(frameHeight)
        val betRect = RectBounds(
            left = (betBounds.left - padX).coerceAtLeast(0),
            top = top,
            right = minOf(midX - 2, betBounds.right + padX).coerceAtLeast(betBounds.right),
            bottom = bottom
        )
        val autoRect = RectBounds(
            left = maxOf(midX + 2, autoBounds.left - padX).coerceAtMost(autoBounds.left),
            top = top,
            right = (autoBounds.right + padX).coerceAtMost(frameWidth),
            bottom = bottom
        )
        return betRect to autoRect
    }

    private fun detectOcrBetButton(
        lines: List<OcrLine>,
        rawBetTab: OcrLine?,
        rawAutoTab: OcrLine?,
        panelTopY: Int,
        panelBottomY: Int,
        capturedAtMs: Long
    ): Evidence<com.example.service.UiTarget>? {
        val minY = if (rawBetTab != null && rawAutoTab != null) maxOf(rawBetTab.bounds.bottom, rawAutoTab.bounds.bottom) + 4 else panelTopY
        val candidate = lines.firstOrNull { line ->
            if (line === rawBetTab || line === rawAutoTab) return@firstOrNull false
            if (line.bounds.top < minY || line.bounds.bottom > panelBottomY + 40) return@firstOrNull false
            val t = line.text.trim().lowercase()
            !t.contains("auto") &&
                !t.contains("cancel") &&
                !t.contains("cash") &&
                !t.contains("all bets") &&
                !t.contains("bet tzs") &&
                (t == "bet" || Regex("^bet\\s+\\d[\\d,.*\\s]*(?:tzs|kes|ugx|usd|ngn|ghs)?$", RegexOption.IGNORE_CASE).matches(t))
        } ?: return null

        val stackedAmount = lines.firstOrNull { other ->
            other !== candidate &&
                other.bounds.top >= candidate.bounds.bottom - 6 &&
                other.bounds.top <= candidate.bounds.bottom + maxOf(candidate.height * 2, 70) &&
                kotlin.math.abs(other.bounds.centerX - candidate.bounds.centerX) <= maxOf(candidate.bounds.width, 160) &&
                OcrNumberParser.parseAmount(other.text) != null &&
                !other.text.lowercase().contains("auto")
        }
        val combinedBounds = if (stackedAmount != null) {
            RectBounds(
                left = minOf(candidate.bounds.left, stackedAmount.bounds.left) - 24,
                top = candidate.bounds.top - 12,
                right = maxOf(candidate.bounds.right, stackedAmount.bounds.right) + 24,
                bottom = stackedAmount.bounds.bottom + 12
            )
        } else {
            RectBounds(
                left = candidate.bounds.left - 24,
                top = candidate.bounds.top - 12,
                right = candidate.bounds.right + 24,
                bottom = candidate.bounds.bottom + 12
            )
        }
        val fullText = if (stackedAmount != null) "${candidate.text.trim()} ${stackedAmount.text.trim()}" else candidate.text.trim()
        return Evidence(
            value = com.example.service.UiTarget(
                nodeId = "ocr_bet_button",
                bounds = combinedBounds,
                text = fullText,
                contentDescription = "OCR Bet button",
                viewId = "ocr_bet_button",
                className = "OcrButton",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            ),
            source = EvidenceSource.OCR,
            atMs = capturedAtMs,
            confidence = candidate.confidence
        )
    }

    private fun detectOcrCancelButton(
        lines: List<OcrLine>,
        betButton: com.example.service.UiTarget?,
        panelTopY: Int,
        panelBottomY: Int,
        capturedAtMs: Long
    ): Evidence<com.example.service.UiTarget>? {
        val candidate = lines.firstOrNull { line ->
            val t = line.text.trim().lowercase()
            val matchesSlot = betButton == null || betButton.bounds.overlaps(line.bounds)
            matchesSlot &&
                line.bounds.top >= panelTopY - 20 &&
                line.bounds.bottom <= panelBottomY + 40 &&
                !t.contains("auto") &&
                !t.contains("cash") &&
                (t == "cancel" || t == "cancel bet" || t.startsWith("cancel "))
        } ?: return null
        return Evidence(
            value = com.example.service.UiTarget(
                nodeId = "ocr_cancel_button",
                bounds = candidate.bounds,
                text = candidate.text.trim(),
                contentDescription = "OCR Cancel button",
                viewId = "ocr_cancel_button",
                className = "OcrButton",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            ),
            source = EvidenceSource.OCR,
            atMs = capturedAtMs,
            confidence = candidate.confidence
        )
    }

    private fun detectOcrCashOutButton(
        lines: List<OcrLine>,
        acoLabel: OcrLine?,
        betButton: com.example.service.UiTarget?,
        panelTopY: Int,
        panelBottomY: Int,
        capturedAtMs: Long
    ): Evidence<com.example.service.UiTarget>? {
        val candidate = lines.firstOrNull { line ->
            val t = line.text.trim().lowercase()
            val matchesActionText = !t.contains("auto") &&
                !t.contains("cashed") &&
                (t == "cash out" || t == "cashout" || t.startsWith("cash out ") || t.startsWith("cashout "))
            if (!matchesActionText) return@firstOrNull false
            if (line === acoLabel) return@firstOrNull false
            if (acoLabel != null && sameRow(line, acoLabel)) return@firstOrNull false
            if (line.bounds.top < panelTopY - 20 || line.bounds.bottom > panelBottomY + 40) return@firstOrNull false
            if (betButton != null && !betButton.bounds.overlaps(line.bounds)) return@firstOrNull false

            // Reject split "Auto" + "Cash Out" row labels or rows containing a switch / multiplier target
            val hasSplitAutoPrefix = lines.any { other ->
                other !== line &&
                    sameRow(other, line) &&
                    other.bounds.right <= line.bounds.left + 16 &&
                    other.text.trim().lowercase().let { it == "auto" || it.startsWith("auto ") || it.endsWith(" auto") }
            }
            val hasTargetOrToggleOnRow = lines.any { other ->
                other !== line &&
                    sameRow(other, line) &&
                    other.bounds.left >= line.bounds.right - 8 &&
                    (other.text.trim().lowercase() in setOf("on", "off") ||
                        OcrNumberParser.parseTargetValue(other.text) != null)
            }
            !hasSplitAutoPrefix && !hasTargetOrToggleOnRow
        } ?: return null
        return Evidence(
            value = com.example.service.UiTarget(
                nodeId = "ocr_cashout_button",
                bounds = candidate.bounds,
                text = candidate.text.trim(),
                contentDescription = "OCR Cash Out button",
                viewId = "ocr_cashout_button",
                className = "OcrButton",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            ),
            source = EvidenceSource.OCR,
            atMs = capturedAtMs,
            confidence = candidate.confidence
        )
    }

    private fun detectOcrStakeField(
        lines: List<OcrLine>,
        betButton: com.example.service.UiTarget?,
        rawBetTab: OcrLine?,
        acoLabel: OcrLine?,
        panelTopY: Int,
        panelBottomY: Int,
        capturedAtMs: Long
    ): Evidence<com.example.service.UiTarget>? {
        if (betButton == null) return null
        val minTop = if (rawBetTab != null) rawBetTab.bounds.bottom + 2 else panelTopY
        val candidate = lines
            .filter { line ->
                if (acoLabel != null && sameRow(line, acoLabel)) return@filter false
                if (line.bounds.top < minTop || line.bounds.bottom > panelBottomY) return@filter false
                if (line.bounds.right > betButton.bounds.left + 10) return@filter false
                if (line.bounds.overlaps(betButton.bounds)) return@filter false
                val txt = line.text.trim()
                if (txt.contains("x", ignoreCase = true) || txt.contains("×")) return@filter false
                if (txt.any { it.isLetter() }) return@filter false
                val num = OcrNumberParser.parseAmount(txt) ?: return@filter false
                num > 0.0
            }
            .sortedWith(compareBy<OcrLine> { it.bounds.top }.thenBy { kotlin.math.abs(it.centerY - betButton.bounds.centerY) })
            .firstOrNull { line ->
                // Prefer top-left stake box (row aligned with top half of Bet button, above 50/100/200/500 presets)
                line.bounds.top <= betButton.bounds.centerY.toInt() + 12
            } ?: return null

        return Evidence(
            value = com.example.service.UiTarget(
                nodeId = "ocr_stake_field",
                bounds = candidate.bounds,
                text = candidate.text.trim(),
                contentDescription = "OCR Stake input field",
                viewId = "ocr_stake_field",
                className = "OcrEditText",
                isEditable = true,
                isClickable = true,
                isEnabled = true,
                isVisible = true
            ),
            source = EvidenceSource.OCR,
            atMs = capturedAtMs,
            confidence = candidate.confidence
        )
    }

    private fun isAutoCashOutLabel(text: String): Boolean {
        val norm = text.lowercase().replace(Regex("[\\s_-]+"), "")
        return (norm.contains("autocash") || norm.contains("cashoutat")) && !norm.contains("autobet")
    }

    private fun isAutoBetLabel(text: String): Boolean {
        val norm = text.lowercase().replace(Regex("[\\s_-]+"), "")
        return norm.contains("autobet") && !norm.contains("autocash")
    }

    private fun detectTabPair(lines: List<OcrLine>): Pair<OcrLine?, OcrLine?> {
        val betTabs = lines.filter { it.text.trim().equals("bet", ignoreCase = true) }
        val autoTabs = lines.filter { it.text.trim().equals("auto", ignoreCase = true) }
        for (b in betTabs) {
            val pairedAuto = autoTabs
                .filter { a ->
                    sameRow(a, b) &&
                        a.bounds.left > b.bounds.left &&
                        (a.bounds.left - b.bounds.right) <= maxOf(b.bounds.width * 3, 280)
                }
                .minByOrNull { it.bounds.left - b.bounds.right }
            if (pairedAuto != null) {
                return b to pairedAuto
            }
        }
        return null to null
    }

    private fun findSecondPanelTabTopY(
        lines: List<OcrLine>,
        firstBetTab: OcrLine?,
        firstAutoTab: OcrLine?
    ): Int? {
        val anchorBottom = maxOf(firstBetTab?.bounds?.bottom ?: 0, firstAutoTab?.bounds?.bottom ?: 0)
        if (anchorBottom <= 0) return null
        val betTabs = lines.filter {
            it.bounds.top > anchorBottom + 40 &&
                it.text.trim().equals("bet", ignoreCase = true)
        }
        val autoTabs = lines.filter {
            it.bounds.top > anchorBottom + 40 &&
                it.text.trim().equals("auto", ignoreCase = true)
        }
        for (b in betTabs.sortedBy { it.bounds.top }) {
            val pairedAuto = autoTabs.firstOrNull { a ->
                sameRow(a, b) &&
                    a.bounds.left > b.bounds.left &&
                    (a.bounds.left - b.bounds.right) <= maxOf(b.bounds.width * 3, 280)
            }
            if (pairedAuto != null) {
                return minOf(b.bounds.top, pairedAuto.bounds.top)
            }
        }
        return null
    }

    private fun computeSwitchBounds(
        label: OcrLine,
        rightRow: List<OcrLine>,
        frameWidth: Int,
        hardRightLimit: Int? = null
    ): RectBounds {
        val nextItemLeft = hardRightLimit
            ?: rightRow.filter { it.bounds.left > label.bounds.right }.minOfOrNull { it.bounds.left }
            ?: frameWidth
        val maxSpan = maxOf(label.height * 8, 280)
        val rawRight = if (nextItemLeft > label.bounds.right + 20) {
            minOf(nextItemLeft - 4, label.bounds.right + maxSpan)
        } else {
            minOf(frameWidth, label.bounds.right + maxSpan)
        }
        val left = (label.bounds.right + 6).coerceAtMost(frameWidth - 1)
        val right = rawRight.coerceAtMost(frameWidth)
        if (right <= left + 10) return RectBounds(0, 0, 0, 0)
        return RectBounds(
            left = left,
            top = (label.bounds.top - label.height * 3 / 4).coerceAtLeast(0),
            right = right,
            bottom = label.bounds.bottom + label.height * 3 / 4
        )
    }

    private fun detectOcrExitControls(
        lines: List<OcrLine>,
        frame: OcrFrame,
        acoLabel: OcrLine? = null
    ): List<com.example.service.UiTarget> {
        val out = mutableListOf<com.example.service.UiTarget>()
        val targetValueLines = lines.filter { OcrNumberParser.parseTargetValue(it.text) != null }
        lines.forEachIndexed { idx, line ->
            val trimmed = line.text.trim()
            val lower = trimmed.lowercase()
            val isSingleClearGlyph = lower in setOf("x", "×", "✕", "✖", "✗", "✘")
            val isAcoClearGlyph = isSingleClearGlyph && (
                (acoLabel != null && sameRow(line, acoLabel) && line.bounds.left > acoLabel.bounds.right) ||
                    targetValueLines.any { num ->
                        sameRow(line, num) &&
                            line.bounds.left >= num.bounds.right - 8 &&
                            (line.bounds.left - num.bounds.right) <= maxOf(frame.width * 0.25f, 220f)
                    }
                )
            if (isAcoClearGlyph) return@forEachIndexed
            val mentionsGameTerms = lower.contains("bet") ||
                lower.contains("cash") ||
                lower.contains("auto") ||
                lower.contains("cancel") ||
                lower.contains("stake") ||
                lower.contains("tzs")
            val isExplicitExit = !mentionsGameTerms &&
                com.example.service.AccessibilityController.isExitControlText(trimmed)
            val inBottomLeft = frame.width > 0 && frame.height > 0 &&
                line.bounds.centerX <= frame.width * 0.16f &&
                line.bounds.centerY >= frame.height * 0.85f &&
                line.bounds.width <= frame.width * 0.16f &&
                line.bounds.height <= frame.height * 0.10f
            val isAmbiguousBottomLeftClose = inBottomLeft &&
                !mentionsGameTerms &&
                !Regex("^\\d+(?:[.,]\\d+)?\\s*x?$", RegexOption.IGNORE_CASE).matches(trimmed) &&
                lower in setOf("<", "<<", "<-", "←", "‹", "«")
            if (isExplicitExit || isAmbiguousBottomLeftClose) {
                out += com.example.service.UiTarget(
                    nodeId = "ocr_exit_$idx",
                    bounds = line.bounds,
                    text = trimmed,
                    contentDescription = "OCR detected exit control",
                    viewId = "ocr_exit_control",
                    className = "OcrExitControl",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            }
        }
        return out
    }

    private fun isMultiplierLabel(l: OcrLine) = OcrNumberParser.parseMultiplierLabel(l.text) != null

    private fun sameRow(a: OcrLine, b: OcrLine): Boolean =
        kotlin.math.abs(a.centerY - b.centerY) <= maxOf(a.height, b.height) * 0.8f

    /** A history ribbon = >=3 multiplier chips on (about) one row. Returns the largest such row. */
    private fun findRibbonRow(mults: List<OcrLine>): List<OcrLine> {
        val rows = mutableListOf<MutableList<OcrLine>>()
        for (m in mults.sortedBy { it.centerY }) {
            val row = rows.firstOrNull { r -> sameRow(r.first(), m) }
            if (row != null) row += m else rows += mutableListOf(m)
        }
        return rows.filter { it.size >= 3 }.maxByOrNull { it.size } ?: emptyList()
    }

    private fun readBalance(
        lines: List<OcrLine>,
        frame: OcrFrame,
        profile: OcrPlatformProfile
    ): Pair<Evidence<Double>?, String?> {
        val skip = listOf("bet", "win", "cash", "auto", "won", "bonus", "stake", "min", "max")
        fun ev(v: Double, l: OcrLine, c: Float) = Evidence(v, EvidenceSource.OCR, frame.capturedAtMs, minOf(l.confidence, c))

        // a) "Balance" label (same line or the nearest line to its right/below)
        val label = lines.firstOrNull { it.text.lowercase().contains("balance") }
        if (label != null) {
            OcrNumberParser.parseAmount(label.text.replace(Regex("(?i)balance"), " "))?.let {
                return ev(it, label, 0.95f) to OcrNumberParser.currencyOf(label.text)
            }
            val near = lines.filter { it !== label }
                .filter { (it.bounds.left >= label.bounds.left - 10 && kotlin.math.abs(it.centerY - label.centerY) <= label.height * 2.5f) }
                .filter { l -> skip.none { l.text.lowercase().contains(it) } }
                .minByOrNull { it.bounds.distanceSqTo(label.bounds) }
            if (near != null) OcrNumberParser.parseAmount(near.text)?.let {
                return ev(it, near, 0.9f) to (OcrNumberParser.currencyOf(near.text) ?: OcrNumberParser.currencyOf(label.text))
            }
        }
        // b) currency-tagged amount in the top band, outside bet/win lines
        val band = frame.height * profile.balanceBandFraction
        for (l in lines.filter { it.bounds.top < band }.sortedBy { it.bounds.top }) {
            val t = l.text.lowercase()
            if (skip.any { t.contains(it) }) continue
            val cur = OcrNumberParser.currencyOf(l.text) ?: continue
            val v = OcrNumberParser.parseAmount(l.text) ?: continue
            return ev(v, l, 0.8f) to cur
        }
        return null to null
    }
}
