package com.example.service

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

/**
 * Lightweight node representation extracted from AccessibilityNodeInfo (or built in tests)
 * so scanning and disambiguation run cleanly off the main thread.
 */
data class ScannedNode(
    val id: String,
    val target: UiTarget,
    val parentId: String? = null,
    val treeOrder: Int = 0
)

data class DetectedCashOutTarget(
    val cashOutButton: UiTarget,
    val panelIndex: Int = 1,
    val matchReason: String = "Cash Out target detected"
)

/**
 * Scanning-only controller (Section 2.4, 2.5, 3, and Rule R2).
 * Never executes clicks, typing, or limit probing.
 */
object AccessibilityController {

    private val DECIMAL_MULTIPLIER_REGEX = Regex("(\\d+\\.\\d{1,2})\\s*x", RegexOption.IGNORE_CASE)
    private val ANY_MULTIPLIER_REGEX = Regex("(\\d+(?:\\.\\d+)?)\\s*x", RegexOption.IGNORE_CASE)

    private val IGNORED_PACKAGES = setOf(
        "com.android.systemui",
        "com.samsung.android.app.cocktailbarservice", // Samsung Edge panels
        "com.samsung.android.app.aodservice",
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
        "com.google.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.swiftkey.swiftkeyconfigurator",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller"
    )

    private val IGNORED_PACKAGE_SUBSTRINGS = listOf(
        "cocktailbar",
        "edgepanel",
        "inputmethod",
        "keyboard",
        "honeyboard",
        "systemui",
        "launcher",
        "permissioncontroller",
        "packageinstaller"
    )

    private val BROWSER_PACKAGE_HINTS = listOf(
        "chrome",
        "browser",
        "sbrowser",
        "firefox",
        "mozilla",
        "opera",
        "emmx",
        "edge",
        "duckduckgo",
        "webview",
        "brave",
        "vivaldi",
        "kiwi",
        "yandex"
    )

    private val KNOWN_PLATFORM_BRANDS = listOf(
        "betpawa",
        "sportybet",
        "betway",
        "1xbet",
        "22bet",
        "melbet",
        "paripesa",
        "premierbet",
        "mozzartbet",
        "sokabet",
        "wasafibet",
        "pmbet",
        "meridianbet",
        "bangbet",
        "odibets",
        "betika",
        "gsb"
    )

    fun isBrowserPackage(packageName: String?): Boolean {
        val lower = packageName?.trim()?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return BROWSER_PACKAGE_HINTS.any { lower.contains(it) }
    }

    private val LAUNCHER_PACKAGES = setOf(
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
        "com.miui.home",
        "com.oppo.launcher",
        "com.vivo.launcher",
        "com.huawei.android.launcher",
        "com.oneplus.launcher",
        "com.transsion.hilauncher",
        "com.transsion.xoslauncher"
    )

    fun isLauncherPackage(pkg: String?): Boolean {
        val lower = pkg?.trim()?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return lower in LAUNCHER_PACKAGES || lower.contains("launcher")
    }

    fun isIgnoredSystemPackage(pkg: String?, ownPackage: String): Boolean {
        if (pkg.isNullOrBlank()) return true
        if (pkg == ownPackage) return true
        val lower = pkg.lowercase()
        if (lower in IGNORED_PACKAGES) return true
        return IGNORED_PACKAGE_SUBSTRINGS.any { lower.contains(it) }
    }

    fun captureNodesFromRoots(
        roots: List<AccessibilityNodeInfo>,
        ownPackage: String
    ): Pair<String, List<ScannedNode>> {
        val result = mutableListOf<ScannedNode>()
        var detectedPackage = ""
        var order = 0

        for (root in roots) {
            val pkg = runCatching { root.packageName?.toString().orEmpty() }.getOrDefault("")
            if (isIgnoredSystemPackage(pkg, ownPackage)) continue
            if (detectedPackage.isBlank()) detectedPackage = pkg

            val queue = ArrayDeque<Pair<AccessibilityNodeInfo, String?>>()
            queue.add(root to null)
            while (queue.isNotEmpty()) {
                val (node, parentId) = queue.removeFirst()
                val extracted = runCatching {
                    val nodeId = "n_${order}"
                    val rect = Rect().also { node.getBoundsInScreen(it) }
                    val checkable = node.isCheckable
                    val uiTarget = UiTarget(
                        nodeId = nodeId,
                        bounds = RectBounds.fromAndroidRect(rect),
                        text = node.text?.toString().orEmpty(),
                        contentDescription = node.contentDescription?.toString().orEmpty(),
                        hintText = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            node.hintText?.toString().orEmpty()
                        } else {
                            ""
                        },
                        viewId = node.viewIdResourceName?.substringAfter(":id/").orEmpty(),
                        className = node.className?.toString().orEmpty(),
                        isEditable = node.isEditable,
                        isEnabled = node.isEnabled,
                        isClickable = node.isClickable,
                        isVisible = node.isVisibleToUser,
                        isChecked = if (checkable) node.isChecked else null,
                        isCheckable = checkable,
                        isFocused = node.isFocused
                    )
                    val childCount = node.childCount
                    val children = ArrayList<AccessibilityNodeInfo>(childCount.coerceIn(0, 64))
                    for (i in 0 until childCount) {
                        runCatching { node.getChild(i) }.getOrNull()?.let { children.add(it) }
                    }
                    Triple(nodeId, uiTarget, children)
                }.getOrNull() ?: continue

                val (nodeId, uiTarget, children) = extracted
                result += ScannedNode(
                    id = nodeId,
                    target = uiTarget,
                    parentId = parentId,
                    treeOrder = order
                )
                order++
                for (child in children) {
                    queue.add(child to nodeId)
                }
            }
        }
        return detectedPackage to result
    }

    fun scanNodes(
        packageName: String,
        nodes: List<ScannedNode>,
        hasImeWindow: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        preferredBetPanelBounds: RectBounds? = null,
        preferredCashOutPanelBounds: RectBounds? = null
    ): ScreenMap {
        val visibleNodes = nodes.filter { it.target.isVisible && !it.target.bounds.isEmpty }
        if (visibleNodes.isEmpty()) {
            return ScreenMap(
                timestampMs = nowMs,
                packageName = packageName,
                hasImeWindow = hasImeWindow,
                conflictReason = "No visible game controls found"
            )
        }

        val viewportBounds = computeViewportBounds(visibleNodes)

        // Detect Bet buttons (exclude "Bet" tab headers by checking action wording or size/context).
        val betButtons = findBetActionButtons(visibleNodes)
            .sortedWith(compareBy<ScannedNode> { it.target.bounds.top }.thenBy { it.treeOrder })
        val allCancelButtons = findCancelActionButtons(visibleNodes, visibleNodes)
            .sortedWith(compareBy<ScannedNode> { it.target.bounds.top }.thenBy { it.treeOrder })
        val cashOutButtons = findCashOutActionButtons(visibleNodes)
            .sortedWith(compareBy<ScannedNode> { it.target.bounds.top }.thenBy { it.treeOrder })

        fun boundsMatchPanelSlot(a: RectBounds, b: RectBounds): Boolean =
            !a.isEmpty && !b.isEmpty && (
                a.overlaps(b) ||
                    b.containsPoint(a.centerX, a.centerY) ||
                    a.containsPoint(b.centerX, b.centerY)
                )

        // Combined list of all panel primary action buttons so a second panel showing CANCEL or CASH OUT
        // still establishes a panel boundary between Panel 1 and Panel 2.
        val allPanelAnchors = (betButtons + allCancelButtons + cashOutButtons)
            .distinctBy { it.id }

        val overlappingPreferredCancel = if (preferredBetPanelBounds != null) {
            allCancelButtons.firstOrNull { boundsMatchPanelSlot(it.target.bounds, preferredBetPanelBounds) }
        } else {
            null
        }
        val overlappingPreferredBet = if (preferredBetPanelBounds != null) {
            betButtons.firstOrNull { boundsMatchPanelSlot(it.target.bounds, preferredBetPanelBounds) }
        } else {
            null
        }
        val overlappingPreferredCashOut = if (preferredBetPanelBounds != null && preferredCashOutPanelBounds == null) {
            cashOutButtons.firstOrNull { boundsMatchPanelSlot(it.target.bounds, preferredBetPanelBounds) }
        } else {
            null
        }

        val matchedPreferred = when {
            preferredBetPanelBounds == null || betButtons.isEmpty() -> null
            overlappingPreferredBet != null -> overlappingPreferredBet
            overlappingPreferredCancel != null || overlappingPreferredCashOut != null -> null
            else -> betButtons.minByOrNull { it.target.bounds.distanceSqTo(preferredBetPanelBounds) }
        }

        val selectedBetButton = if (preferredBetPanelBounds != null && (overlappingPreferredCancel != null || overlappingPreferredCashOut != null) && overlappingPreferredBet == null) {
            null
        } else {
            matchedPreferred ?: betButtons.firstOrNull()
        }
        val selectedPanelAnchor = selectedBetButton
            ?: overlappingPreferredCancel
            ?: overlappingPreferredCashOut
            ?: allCancelButtons.firstOrNull()
            ?: cashOutButtons.firstOrNull()

        val distinctPanelsBySlot = mutableListOf<ScannedNode>()
        for (anchor in allPanelAnchors.sortedWith(compareBy<ScannedNode> { it.target.bounds.top }.thenBy { it.target.bounds.left })) {
            if (distinctPanelsBySlot.none { boundsMatchPanelSlot(it.target.bounds, anchor.target.bounds) }) {
                distinctPanelsBySlot += anchor
            }
        }
        val selectedIndex = if (selectedPanelAnchor != null) {
            (distinctPanelsBySlot.indexOfFirst { boundsMatchPanelSlot(it.target.bounds, selectedPanelAnchor.target.bounds) }
                .takeIf { it >= 0 } ?: 0) + 1
        } else {
            1
        }

        val panelCount = maxOf(
            betButtons.size,
            distinctPanelsBySlot.size,
            if (visibleNodes.any { isStakeStepperMinus(it.target) }) 1 else 0
        )

        // Isolate the horizontal and vertical band for the chosen panel across ALL panel action slots
        val otherPanelAnchors = allPanelAnchors.filter { anchor ->
            selectedPanelAnchor == null || (
                anchor.id != selectedPanelAnchor.id &&
                    !boundsMatchPanelSlot(anchor.target.bounds, selectedPanelAnchor.target.bounds)
                )
        }
        val aboveBetBottom = otherPanelAnchors
            .filter { selectedPanelAnchor != null && it.target.bounds.bottom <= selectedPanelAnchor.target.bounds.top }
            .maxOfOrNull { it.target.bounds.bottom }
        val belowBetTop = otherPanelAnchors
            .filter { selectedPanelAnchor != null && it.target.bounds.top >= selectedPanelAnchor.target.bounds.bottom }
            .minOfOrNull { it.target.bounds.top }

        val panelMinY = if (selectedPanelAnchor != null && aboveBetBottom != null) {
            (aboveBetBottom + selectedPanelAnchor.target.bounds.top) / 2
        } else {
            Int.MIN_VALUE
        }
        val panelMaxY = if (selectedPanelAnchor != null && belowBetTop != null) {
            (selectedPanelAnchor.target.bounds.bottom + belowBetTop) / 2
        } else {
            Int.MAX_VALUE
        }

        val leftOfBetRight = otherPanelAnchors
            .filter {
                selectedPanelAnchor != null &&
                    it.target.bounds.verticalOverlap(selectedPanelAnchor.target.bounds) > 0 &&
                    it.target.bounds.right <= selectedPanelAnchor.target.bounds.left
            }
            .maxOfOrNull { it.target.bounds.right }
        val rightOfBetLeft = otherPanelAnchors
            .filter {
                selectedPanelAnchor != null &&
                    it.target.bounds.verticalOverlap(selectedPanelAnchor.target.bounds) > 0 &&
                    it.target.bounds.left >= selectedPanelAnchor.target.bounds.right
            }
            .minOfOrNull { it.target.bounds.left }

        val panelMinX = if (selectedPanelAnchor != null && leftOfBetRight != null) {
            leftOfBetRight + 1
        } else {
            Int.MIN_VALUE
        }
        val panelMaxX = if (selectedPanelAnchor != null && rightOfBetLeft != null) {
            minOf(
                selectedPanelAnchor.target.bounds.right + 24,
                (selectedPanelAnchor.target.bounds.right + rightOfBetLeft) / 2
            )
        } else {
            Int.MAX_VALUE
        }

        val panelNodes = visibleNodes.filter {
            it.target.bounds.top in panelMinY until panelMaxY &&
                it.target.bounds.centerX.toInt() in panelMinX..panelMaxX
        }
        val panelNodeIds = panelNodes.mapTo(HashSet()) { it.id }

        val cancelButtons = findCancelActionButtons(panelNodes, visibleNodes)
            .sortedWith(compareBy<ScannedNode> { it.target.bounds.top }.thenBy { it.treeOrder })
        val cancelButton = when {
            overlappingPreferredCancel != null -> overlappingPreferredCancel.target
            selectedBetButton != null && selectedBetButton.target.isEnabled -> {
                // Only match Cancel if it shares the same slot as selectedBetButton (never leak another panel's Cancel)
                cancelButtons.firstOrNull { boundsMatchPanelSlot(it.target.bounds, selectedBetButton.target.bounds) }?.target
            }
            preferredBetPanelBounds != null && cancelButtons.isNotEmpty() -> {
                (cancelButtons.firstOrNull { boundsMatchPanelSlot(it.target.bounds, preferredBetPanelBounds) }
                    ?: if (otherPanelAnchors.isEmpty()) cancelButtons.minByOrNull { it.target.bounds.distanceSqTo(preferredBetPanelBounds) } else null)
                    ?.target
            }
            else -> cancelButtons.firstOrNull()?.target
        }

        val cashOutFocusBounds = preferredCashOutPanelBounds
        val matchedCashOutButton = if (cashOutButtons.isNotEmpty()) {
            when {
                cashOutFocusBounds != null -> {
                    cashOutButtons.firstOrNull {
                        boundsMatchPanelSlot(it.target.bounds, cashOutFocusBounds)
                    } ?: cashOutButtons.minByOrNull { it.target.bounds.distanceSqTo(cashOutFocusBounds) }
                }
                overlappingPreferredCashOut != null -> overlappingPreferredCashOut
                selectedBetButton != null && selectedBetButton.target.isEnabled -> {
                    cashOutButtons.firstOrNull {
                        it.id in panelNodeIds &&
                            boundsMatchPanelSlot(it.target.bounds, selectedBetButton.target.bounds)
                    }
                }
                preferredBetPanelBounds != null -> {
                    cashOutButtons.firstOrNull {
                        it.id in panelNodeIds && boundsMatchPanelSlot(it.target.bounds, preferredBetPanelBounds)
                    } ?: cashOutButtons.firstOrNull { it.id in panelNodeIds }
                }
                else -> cashOutButtons.firstOrNull { it.id in panelNodeIds }
            }?.target
        } else {
            null
        }
        val nodeByIdForTabs = visibleNodes.associateBy { it.id }
        val rawAutoTab = panelNodes.firstOrNull { isTabButton(it.target, "auto", panelNodes, it.parentId) }
        val autoTabButton = rawAutoTab?.let { node ->
            val parent = node.parentId?.let { nodeByIdForTabs[it] }
            if (!node.target.isClickable && parent != null && parent.target.isClickable &&
                parent.target.bounds.height in 24..180
            ) {
                parent.target.copy(text = parent.target.text.ifBlank { node.target.primaryText() })
            } else {
                node.target
            }
        }
        val betTabButton = panelNodes.firstOrNull { isTabButton(it.target, "bet", panelNodes, it.parentId) }?.target

        val minusStepper = panelNodes.firstOrNull { isStakeStepperMinus(it.target) }?.target
        val plusStepper = panelNodes.firstOrNull { isStakeStepperPlus(it.target) }?.target

        val autoCashLabelBounds = panelNodes.firstOrNull { node ->
            val t = node.target.primaryText().lowercase()
            val id = node.target.viewId.lowercase()
            (t.contains("auto cash") || t.contains("autocash") ||
                id.contains("auto_cash") || id.contains("autocash")) &&
                !t.contains("auto bet")
        }?.target?.bounds

        val editableFields = panelNodes
            .map { it.target }
            .filter { candidate ->
                val onAutoCashRow = autoCashLabelBounds != null &&
                    abs(candidate.bounds.centerY - autoCashLabelBounds.centerY) <= 60f &&
                    (minusStepper == null || candidate.bounds.verticalOverlap(minusStepper.bounds) == 0)
                !onAutoCashRow && isNumericFieldCandidate(candidate, minusStepper, plusStepper)
            }

        val rawStakeField = selectStakeField(
            editableFields = editableFields,
            betButton = selectedBetButton?.target,
            minusStepper = minusStepper,
            plusStepper = plusStepper
        )

        val fullUrl = extractFullUrl(visibleNodes, isBrowser = isBrowserPackage(packageName))
        val platformHost = extractPlatformHost(fullUrl, visibleNodes, packageName)
        val siteUrl = detectSiteUrl(visibleNodes, fullUrl, platformHost)
        val gameName = detectGameName(visibleNodes, fullUrl)
        val (balance, currency) = detectBalanceAndCurrency(visibleNodes, selectedBetButton?.target)
        val panelTopY = betButtons.firstOrNull()?.target?.bounds?.top
            ?: matchedCashOutButton?.bounds?.top
            ?: rawStakeField?.bounds?.top
        val phaseAnalysis = detectPhaseAndMultipliers(
            visibleNodes = visibleNodes,
            betButton = selectedBetButton?.target,
            cancelButton = cancelButton,
            panelButtonsTopY = panelTopY,
            cashOutButton = matchedCashOutButton ?: if (selectedBetButton == null && preferredBetPanelBounds == null && otherPanelAnchors.isEmpty()) {
                cashOutButtons.firstOrNull()?.target
            } else {
                null
            }
        )
        val hasCrashGameEvidence = selectedBetButton != null ||
            cancelButton != null ||
            matchedCashOutButton != null ||
            minusStepper != null ||
            plusStepper != null ||
            phaseAnalysis.liveMultiplier != null ||
            phaseAnalysis.ribbonMultipliers.isNotEmpty() ||
            phaseAnalysis.phase != GamePhase.UNKNOWN
        val stakeField = if (hasCrashGameEvidence) rawStakeField else null
        val settlementEvidence = detectAutoCashOutAndOutcome(
            visibleNodes = visibleNodes,
            panelNodes = panelNodes,
            stakeField = stakeField,
            stageFloorY = panelTopY ?: Int.MAX_VALUE
        )
        val excludedExitBounds = (
            betButtons.map { it.target.bounds } +
                cancelButtons.map { it.target.bounds } +
                cashOutButtons.map { it.target.bounds } +
                visibleNodes
                    .filter { isStakeStepperMinus(it.target) || isStakeStepperPlus(it.target) }
                    .map { it.target.bounds } +
                listOfNotNull(
                    stakeField,
                    minusStepper,
                    plusStepper,
                    autoTabButton,
                    betTabButton,
                    settlementEvidence.autoCashOutSwitchTarget,
                    settlementEvidence.autoCashOutTargetField
                ).map { it.bounds }
            ).filter { !it.isEmpty }
        val exitControlTargets = findExitControlTargets(visibleNodes, viewportBounds, excludedExitBounds)

        val hasGameControls = packageName.isNotBlank() && (
            selectedBetButton != null ||
                cancelButton != null ||
                matchedCashOutButton != null ||
                stakeField != null ||
                phaseAnalysis.liveMultiplier != null ||
                phaseAnalysis.ribbonMultipliers.isNotEmpty() ||
                phaseAnalysis.phase != GamePhase.UNKNOWN
            )
        val detectedGameId = detectGameId(visibleNodes, fullUrl, gameName, hasGameControls)
        val screenType = classifyPlatformScreen(
            packageName = packageName,
            visibleNodes = visibleNodes,
            hasGameWindow = hasGameControls,
            fullUrl = fullUrl,
            platformHost = platformHost
        )
        val visibleTexts = visibleNodes
            .mapNotNull { it.target.primaryText().trim().takeIf { txt -> txt.isNotBlank() } }
            .distinct()
            .take(80)
        val clickableTargets = collectClickableTargets(visibleNodes)

        return ScreenMap(
            timestampMs = nowMs,
            packageName = packageName,
            gameName = gameName,
            siteUrl = siteUrl,
            balance = balance,
            currency = currency,
            phase = phaseAnalysis.phase,
            liveMultiplier = phaseAnalysis.liveMultiplier,
            lastCrashMultiplier = phaseAnalysis.lastCrashMultiplier,
            ribbonMultipliers = phaseAnalysis.ribbonMultipliers,
            betButton = selectedBetButton?.target,
            cancelButton = cancelButton,
            cashOutButton = matchedCashOutButton,
            stakeField = stakeField,
            stakeMinusButton = minusStepper,
            stakePlusButton = plusStepper,
            autoTabButton = autoTabButton,
            betTabButton = betTabButton,
            panelCount = panelCount,
            usingHandIndex = selectedIndex,
            hasImeWindow = hasImeWindow,
            autoCashOutState = settlementEvidence.autoCashOutState,
            autoCashOutTarget = settlementEvidence.autoCashOutTarget,
            autoCashOutSwitchTarget = settlementEvidence.autoCashOutSwitchTarget,
            autoCashOutTargetField = settlementEvidence.autoCashOutTargetField,
            cashedOutMultiplier = settlementEvidence.cashedOutMultiplier,
            winBannerAmount = settlementEvidence.winBannerAmount,
            conflictReason = null,
            fullUrl = fullUrl,
            platformHost = platformHost,
            platformScreenType = screenType,
            detectedGameId = detectedGameId,
            visibleTexts = visibleTexts,
            clickableTargets = clickableTargets,
            exitControlTargets = exitControlTargets,
            viewportBounds = viewportBounds
        )
    }

    /**
     * Detects the game Bet button lying under or overlapping the user's dragged BET hand.
     * Never returns inert text containers, EditTexts, tabs, "2x" buttons, or oversized layout wrappers.
     */
    fun detectBetTargetAtHand(
        handBounds: RectBounds,
        nodes: List<ScannedNode>
    ): DetectedHandTarget? {
        if (handBounds.isEmpty) return null
        val visibleNodes = nodes.filter { it.target.isVisible && !it.target.bounds.isEmpty }
        if (visibleNodes.isEmpty()) return null

        val maxScreenWidth = visibleNodes.maxOfOrNull { it.target.bounds.right } ?: 1080
        val maxScreenHeight = visibleNodes.maxOfOrNull { it.target.bounds.bottom } ?: 1920
        val maxRootArea = maxScreenWidth.toLong() * maxScreenHeight.toLong()

        val sortedExplicitBetButtons = findBetActionButtons(visibleNodes)
            .sortedWith(compareBy<ScannedNode> { it.target.bounds.top }.thenBy { it.treeOrder })

        val handCenterX = handBounds.centerX
        val handCenterY = handBounds.centerY

        // 1) Explicit Bet action button containing the hand center or overlapping the hand bounds
        val explicitHit = sortedExplicitBetButtons
            .filter {
                it.target.bounds.containsPoint(handCenterX, handCenterY) ||
                    it.target.bounds.overlaps(handBounds)
            }
            .maxWithOrNull(
                compareBy<ScannedNode>(
                    { if (it.target.bounds.containsPoint(handCenterX, handCenterY)) 1 else 0 },
                    { it.target.bounds.overlapArea(handBounds) },
                    { -it.target.bounds.area }
                )
            )

        if (explicitHit != null) {
            val idx = (sortedExplicitBetButtons.indexOfFirst { it.id == explicitHit.id }.takeIf { it >= 0 } ?: 0) + 1
            val stakeField = resolveStakeFieldForBetButton(explicitHit.target, visibleNodes, sortedExplicitBetButtons)
            return DetectedHandTarget(
                betButton = explicitHit.target,
                stakeField = stakeField,
                panelIndex = idx,
                matchReason = "Bet button detected (${explicitHit.target.primaryText().replace('\n', ' ')})"
            )
        }

        // 2) Fallback: valid enabled game action button directly under the hand center (excluding EditTexts, tabs, cancel, cash, auto)
        val candidatesUnderHand = visibleNodes.filter { node ->
            val t = node.target
            val lower = t.primaryText().trim().lowercase()
            val idLower = t.viewId.lowercase()
            val oversized = t.bounds.width > (maxScreenWidth * 0.85f) ||
                (maxRootArea > 0 && t.bounds.area > (maxRootArea * 0.35f))
            val excludedText = lower == "2x" || lower == "x2" || lower == "×2" ||
                lower.contains("cancel") || lower.contains("cash") ||
                lower.contains("auto") || lower.contains("history") ||
                lower == "-" || lower == "+" || lower == "−"
            val isUrl = idLower.contains("url_bar") || idLower.contains("omnibox")
            val isButtonLike = t.isClickable ||
                t.className.contains("Button", ignoreCase = true) ||
                idLower.contains("bet") ||
                lower.contains("bet")

            !oversized &&
                !t.isEditable &&
                !t.className.contains("EditText", ignoreCase = true) &&
                !isTabButton(t, "bet", visibleNodes) &&
                !isTabButton(t, "auto", visibleNodes) &&
                !excludedText &&
                !isUrl &&
                !isExitControlCandidate(t, viewport = computeViewportBounds(visibleNodes)) &&
                isButtonLike &&
                t.bounds.height >= 36 &&
                t.bounds.width >= 48 &&
                (t.bounds.containsPoint(handCenterX, handCenterY) || t.bounds.overlapArea(handBounds) > (handBounds.area / 5))
        }

        val fallbackHit = candidatesUnderHand.minWithOrNull(
            compareBy<ScannedNode>(
                { if (it.target.bounds.containsPoint(handCenterX, handCenterY)) 0 else 1 },
                { it.target.bounds.area }
            )
        ) ?: return null

        val stakeField = resolveStakeFieldForBetButton(fallbackHit.target, visibleNodes, sortedExplicitBetButtons)
        return DetectedHandTarget(
            betButton = fallbackHit.target,
            stakeField = stakeField,
            panelIndex = 1,
            matchReason = "Target control detected under hand"
        )
    }

    /**
     * Detects the live clickable game Cash Out button lying under or overlapping the user's dragged CASHOUT hand.
     * Strictly rejects Bet buttons, Auto Cash Out switches/inputs, EditTexts, tabs, and confirmation banners.
     */
    fun detectCashOutTargetAtHand(
        handBounds: RectBounds,
        nodes: List<ScannedNode>
    ): DetectedCashOutTarget? {
        if (handBounds.isEmpty) return null
        val visibleNodes = nodes.filter { it.target.isVisible && !it.target.bounds.isEmpty }
        if (visibleNodes.isEmpty()) return null

        val maxScreenWidth = visibleNodes.maxOfOrNull { it.target.bounds.right } ?: 1080
        val maxScreenHeight = visibleNodes.maxOfOrNull { it.target.bounds.bottom } ?: 1920
        val maxRootArea = maxScreenWidth.toLong() * maxScreenHeight.toLong()

        val sortedCashOutButtons = findCashOutActionButtons(visibleNodes)
            .sortedWith(compareBy<ScannedNode> { it.target.bounds.top }.thenBy { it.treeOrder })

        val handCenterX = handBounds.centerX
        val handCenterY = handBounds.centerY

        val explicitHit = sortedCashOutButtons
            .filter {
                it.target.bounds.containsPoint(handCenterX, handCenterY) ||
                    it.target.bounds.overlaps(handBounds)
            }
            .maxWithOrNull(
                compareBy<ScannedNode>(
                    { if (it.target.bounds.containsPoint(handCenterX, handCenterY)) 1 else 0 },
                    { it.target.bounds.overlapArea(handBounds) },
                    { -it.target.bounds.area }
                )
            )

        if (explicitHit != null) {
            val idx = (sortedCashOutButtons.indexOfFirst { it.id == explicitHit.id }.takeIf { it >= 0 } ?: 0) + 1
            return DetectedCashOutTarget(
                cashOutButton = explicitHit.target,
                panelIndex = idx,
                matchReason = "Cash Out button detected (${explicitHit.target.primaryText().replace('\n', ' ')})"
            )
        }

        val candidatesUnderHand = visibleNodes.filter { node ->
            val t = node.target
            val lower = t.primaryText().trim().lowercase()
            val idLower = t.viewId.lowercase()
            val oversized = t.bounds.width > (maxScreenWidth * 0.85f) ||
                (maxRootArea > 0 && t.bounds.area > (maxRootArea * 0.35f))
            val excludedText = lower == "bet" || lower.startsWith("bet ") || lower.startsWith("bet\n") ||
                lower == "2x" || lower == "x2" || lower == "×2" ||
                lower.contains("auto") || lower.contains("cashed") || lower.contains("you won") ||
                lower.contains("cancel") || lower.contains("history") ||
                lower == "-" || lower == "+" || lower == "−"
            val isUrl = idLower.contains("url_bar") || idLower.contains("omnibox")
            val isButtonLike = t.isClickable ||
                t.className.contains("Button", ignoreCase = true) ||
                idLower.contains("cash") ||
                lower.contains("cash")

            !oversized &&
                !t.isEditable &&
                !t.isCheckable &&
                !t.className.contains("EditText", ignoreCase = true) &&
                !isTabButton(t, "bet", visibleNodes) &&
                !isTabButton(t, "auto", visibleNodes) &&
                !excludedText &&
                !isUrl &&
                !isExitControlCandidate(t, viewport = computeViewportBounds(visibleNodes)) &&
                isButtonLike &&
                t.bounds.height >= 32 &&
                t.bounds.width >= 48 &&
                (t.bounds.containsPoint(handCenterX, handCenterY) || t.bounds.overlapArea(handBounds) > (handBounds.area / 5))
        }

        val fallbackHit = candidatesUnderHand.minWithOrNull(
            compareBy<ScannedNode>(
                { if (it.target.bounds.containsPoint(handCenterX, handCenterY)) 0 else 1 },
                { it.target.bounds.area }
            )
        ) ?: return null

        return DetectedCashOutTarget(
            cashOutButton = fallbackHit.target,
            panelIndex = 1,
            matchReason = "Cash Out control detected under hand"
        )
    }

    private fun resolveStakeFieldForBetButton(
        betButton: UiTarget,
        visibleNodes: List<ScannedNode>,
        allBetButtons: List<ScannedNode>
    ): UiTarget? {
        val aboveBottom = allBetButtons
            .filter { it.target.bounds.bottom <= betButton.bounds.top }
            .maxOfOrNull { it.target.bounds.bottom }
        val belowTop = allBetButtons
            .filter { it.target.bounds.top >= betButton.bounds.bottom }
            .minOfOrNull { it.target.bounds.top }

        val minY = aboveBottom?.let { (it + betButton.bounds.top) / 2 } ?: (betButton.bounds.top - 220)
        val maxY = belowTop?.let { (betButton.bounds.bottom + it) / 2 } ?: (betButton.bounds.bottom + 140)

        val panelNodes = visibleNodes.filter { it.target.bounds.top in minY until maxY }
        val minusStepper = panelNodes.firstOrNull { isStakeStepperMinus(it.target) }?.target
        val plusStepper = panelNodes.firstOrNull { isStakeStepperPlus(it.target) }?.target
        val editableFields = panelNodes
            .map { it.target }
            .filter { isNumericFieldCandidate(it, minusStepper, plusStepper) }

        return selectStakeField(editableFields, betButton, minusStepper, plusStepper)
            ?: selectStakeField(
                visibleNodes.map { it.target }.filter { isNumericFieldCandidate(it, minusStepper, plusStepper) },
                betButton,
                minusStepper,
                plusStepper
            )
    }

    /**
     * Section 2.4 (Rule R2):
     * Stake box = editable field in same row as "-" / "+" steppers, or closest editable field
     * to the left of the Bet button.
     */
    fun selectStakeField(
        editableFields: List<UiTarget>,
        betButton: UiTarget?,
        minusStepper: UiTarget?,
        plusStepper: UiTarget?
    ): UiTarget? {
        if (editableFields.isEmpty()) return null

        // 1) Same row as "-" / "+" steppers
        val stepperCandidates = editableFields.filter { field ->
            val alignedMinus = minusStepper != null && field.bounds.verticalOverlap(minusStepper.bounds) > 0
            val alignedPlus = plusStepper != null && field.bounds.verticalOverlap(plusStepper.bounds) > 0
            alignedMinus || alignedPlus
        }
        val bySteppers = stepperCandidates.firstOrNull()

        // 2) Closest editable field to the left of the Bet button
        val byBetLeft = if (betButton != null) {
            editableFields
                .filter { it.bounds.centerX <= betButton.bounds.centerX }
                .minByOrNull { it.bounds.distanceSqTo(betButton.bounds) }
                ?: editableFields.minByOrNull { it.bounds.distanceSqTo(betButton.bounds) }
        } else {
            null
        }

        return bySteppers ?: byBetLeft ?: editableFields.firstOrNull()
    }

    private fun findBetActionButtons(nodes: List<ScannedNode>): List<ScannedNode> {
        val nodeById = nodes.associateBy { it.id }
        val childrenByParent = nodes.filter { it.parentId != null }.groupBy { it.parentId!! }
        val maxScreenWidth = nodes.maxOfOrNull { it.target.bounds.right } ?: 1080
        val matchedIds = linkedSetOf<String>()
        val results = mutableListOf<ScannedNode>()

        fun isActionBetText(lower: String): Boolean {
            if (lower.contains("auto bet") || lower.contains("cancel") || lower.contains("cash")) return false
            return lower == "bet" ||
                lower == "place bet" ||
                lower == "bet now" ||
                ((lower.startsWith("bet\n") || lower.startsWith("bet ")) &&
                    (lower.contains("tzs") || lower.contains("usd") || lower.contains("kes") ||
                        lower.contains("ugx") || lower.contains("ngn") || lower.contains("ghs") ||
                        lower.contains("zmw") || lower.contains("zar") || lower.contains("bwp") ||
                        Regex("\\d").containsMatchIn(lower)))
        }

        fun collectDescendantTexts(rootId: String): List<String> {
            val texts = mutableListOf<String>()
            val queue = ArrayDeque<String>()
            childrenByParent[rootId].orEmpty().forEach { queue.add(it.id) }
            var steps = 0
            while (queue.isNotEmpty() && steps < 16) {
                val cid = queue.removeFirst()
                steps++
                val c = nodeById[cid] ?: continue
                if (c.target.isEditable || c.target.className.contains("EditText", ignoreCase = true)) {
                    return emptyList()
                }
                val t = c.target.primaryText().trim()
                if (t.isNotBlank()) texts += t
                childrenByParent[cid].orEmpty().forEach { queue.add(it.id) }
            }
            return texts
        }

        // 1) Direct Bet button nodes (and promote clickable button parent when child is non-clickable "BET" label)
        for (node in nodes) {
            val target = node.target
            val txt = target.primaryText().trim()
            val lower = txt.lowercase()
            val viewLower = target.viewId.lowercase()
            val isExplicitTab = isTabButton(target, "bet", nodes) || isTabButton(target, "auto", nodes)
            if (isExplicitTab) continue

            val looksLikeBetText = (lower == "bet" && (
                target.bounds.height >= 44 ||
                    viewLower.contains("bet") ||
                    target.isClickable ||
                    target.className.contains("Button", ignoreCase = true)
                )) || isActionBetText(lower)

            val looksLikeBetId = viewLower.contains("bet_button") || viewLower == "btn_bet"
            val descLowerForId = if (looksLikeBetId && lower.isBlank()) {
                collectDescendantTexts(node.id).joinToString(" ").trim().lowercase()
            } else {
                ""
            }
            val effectiveLower = if (lower.isNotBlank()) lower else descLowerForId
            val excludedBetCandidate = effectiveLower.contains("auto bet") ||
                effectiveLower.contains("auto_bet") ||
                effectiveLower.contains("auto cash") ||
                effectiveLower.contains("autocash") ||
                effectiveLower.contains("cancel") ||
                effectiveLower.contains("cash") ||
                viewLower.contains("cancel") ||
                viewLower.contains("cash") ||
                isExitControlCandidate(target)
            if ((looksLikeBetText || looksLikeBetId) && !excludedBetCandidate) {
                val parent = node.parentId?.let { nodeById[it] }
                val parentLower = parent?.target?.primaryText()?.trim()?.lowercase().orEmpty()
                val promoteParent = !target.isClickable &&
                    parent != null &&
                    (parent.target.isClickable || parent.target.className.contains("Button", ignoreCase = true)) &&
                    parent.target.bounds.height in 40..360 &&
                    parent.target.bounds.width in 80..(maxScreenWidth * 0.78f).toInt() &&
                    !parentLower.contains("auto") &&
                    !parentLower.contains("cancel") &&
                    !parentLower.contains("cash")
                val chosen = if (promoteParent && parent != null) {
                    parent.copy(
                        target = parent.target.copy(
                            text = parent.target.text.ifBlank { txt }
                        )
                    )
                } else {
                    node
                }
                if (matchedIds.add(chosen.id)) {
                    results += chosen
                }
            }
        }

        // 2) Compound WebView <button clickable=true text=""> with child texts like "BET" + "20.00 TZS"
        for (node in nodes) {
            if (node.id in matchedIds) continue
            val t = node.target
            if (!(t.isClickable || t.className.contains("Button", ignoreCase = true))) continue
            if (t.isEditable || t.primaryText().isNotBlank()) continue
            if (t.bounds.width < 80 || t.bounds.width > (maxScreenWidth * 0.78f).toInt()) continue
            if (t.bounds.height !in 40..360) continue
            val childTexts = collectDescendantTexts(node.id)
            if (childTexts.isEmpty()) continue
            val combinedLower = childTexts.joinToString(" ").trim().lowercase()
            val hasExplicitBetChild = childTexts.any { it.trim().equals("bet", ignoreCase = true) } ||
                isActionBetText(combinedLower)
            val excluded = combinedLower.contains("auto") ||
                combinedLower.contains("cancel") ||
                combinedLower.contains("cash")
            if (hasExplicitBetChild && !excluded && matchedIds.add(node.id)) {
                results += node.copy(
                    target = t.copy(text = childTexts.joinToString("\n"))
                )
            }
        }

        return results
    }

    /**
     * Separate, strict detector for the live clickable CASH OUT action button.
     * Excludes Auto Cash Out labels/switches/inputs, confirmed "cashed out" banners,
     * Bet/Cancel buttons, and non-clickable text nodes.
     */
    private fun findCashOutActionButtons(nodes: List<ScannedNode>): List<ScannedNode> {
        val nodeById = nodes.associateBy { it.id }
        val childrenByParent = nodes.filter { it.parentId != null }.groupBy { it.parentId!! }
        val maxScreenWidth = nodes.maxOfOrNull { it.target.bounds.right } ?: 1080
        val matchedIds = linkedSetOf<String>()
        val results = mutableListOf<ScannedNode>()

        fun isDisqualifiedCashOutNode(target: UiTarget): Boolean {
            if (!target.isVisible || !target.isEnabled || target.bounds.isEmpty) return true
            if (target.isEditable || target.isCheckable) return true
            val clsLower = target.className.lowercase()
            if (clsLower.contains("edittext") || clsLower.contains("switch") || clsLower.contains("checkbox")) {
                return true
            }
            val lower = target.primaryText().trim().lowercase()
            val viewLower = target.viewId.lowercase()
            return lower.contains("auto") ||
                viewLower.contains("auto") ||
                lower.contains("cashed") ||
                viewLower.contains("cashed") ||
                lower.contains("you won") ||
                viewLower.contains("win_banner") ||
                viewLower.contains("my_cashout") ||
                lower.contains("cancel") ||
                lower == "bet" ||
                lower.contains("history") ||
                lower.contains("all bets") ||
                lower.contains("my bets") ||
                isExitControlCandidate(target)
        }

        fun isActionCashOutText(lower: String): Boolean {
            if (lower.isBlank()) return false
            if (lower.contains("auto") || lower.contains("cashed") || lower.contains("cancel")) return false
            return lower == "cash out" ||
                lower == "cashout" ||
                lower.startsWith("cash out\n") ||
                lower.startsWith("cash out ") ||
                lower.startsWith("cashout\n") ||
                lower.startsWith("cashout ")
        }

        fun isValidClickableControl(target: UiTarget): Boolean {
            val isClickableButton = target.isClickable || target.className.contains("Button", ignoreCase = true)
            val reasonableSize = target.bounds.width in 48..(maxScreenWidth * 0.85f).toInt() &&
                target.bounds.height in 32..360
            return isClickableButton && reasonableSize && !isDisqualifiedCashOutNode(target)
        }

        fun collectDescendantTexts(rootId: String): List<String> {
            val texts = mutableListOf<String>()
            val queue = ArrayDeque<String>()
            childrenByParent[rootId].orEmpty().forEach { queue.add(it.id) }
            var steps = 0
            while (queue.isNotEmpty() && steps < 16) {
                val cid = queue.removeFirst()
                steps++
                val c = nodeById[cid] ?: continue
                if (c.target.isEditable || c.target.className.contains("EditText", ignoreCase = true)) {
                    return emptyList()
                }
                val t = c.target.primaryText().trim()
                if (t.isNotBlank()) texts += t
                childrenByParent[cid].orEmpty().forEach { queue.add(it.id) }
            }
            return texts
        }

        // 1) Direct Cash Out nodes (and promote clickable parent when label is a child TextView)
        for (node in nodes) {
            val target = node.target
            if (isDisqualifiedCashOutNode(target)) continue
            val txt = target.primaryText().trim()
            val lower = txt.lowercase()
            val viewLower = target.viewId.lowercase()
            val looksLikeCashOutText = isActionCashOutText(lower)
            val looksLikeCashOutId = (viewLower.contains("cash_out") || viewLower.contains("cashout")) &&
                !viewLower.contains("auto") &&
                !viewLower.contains("cashed") &&
                !viewLower.contains("banner")

            if (!looksLikeCashOutText && !looksLikeCashOutId) continue

            val parent = node.parentId?.let { nodeById[it] }
            val chosen = if (!target.isClickable && parent != null && isValidClickableControl(parent.target)) {
                parent.copy(
                    target = parent.target.copy(
                        text = parent.target.text.ifBlank { txt }
                    )
                )
            } else {
                node
            }

            if (isValidClickableControl(chosen.target) && matchedIds.add(chosen.id)) {
                results += chosen
            }
        }

        // 2) Compound WebView <button clickable=true text=""> with child texts like "Cash Out" + "250.00 TZS"
        for (node in nodes) {
            if (node.id in matchedIds) continue
            val t = node.target
            if (!isValidClickableControl(t) || t.primaryText().isNotBlank()) continue
            val childTexts = collectDescendantTexts(node.id)
            if (childTexts.isEmpty()) continue
            val combinedLower = childTexts.joinToString(" ").trim().lowercase()
            val hasExplicitCashOutChild = childTexts.any { isActionCashOutText(it.trim().lowercase()) } ||
                isActionCashOutText(combinedLower)
            if (hasExplicitCashOutChild && matchedIds.add(node.id)) {
                results += node.copy(
                    target = t.copy(text = childTexts.joinToString("\n"))
                )
            }
        }

        return results
    }

    private fun isTabButton(
        target: UiTarget,
        label: String,
        allNodes: List<ScannedNode> = emptyList(),
        parentId: String? = null
    ): Boolean {
        val txt = target.primaryText().trim().lowercase()
        val id = target.viewId.lowercase()
        if (txt != label) return false
        if (id.contains("tab")) return true
        // Only treat small "bet"/"auto" labels as tabs when an "auto" / "bet" tab neighbor sits on the same row/parent
        val peerLabel = if (label == "bet") "auto" else "bet"
        return allNodes.any { other ->
            other.target.nodeId != target.nodeId &&
                other.target.primaryText().trim().lowercase() == peerLabel &&
                ((parentId != null && other.parentId == parentId) ||
                    abs(other.target.bounds.centerY - target.bounds.centerY) <= 80f)
        }
    }

    private fun findCancelActionButtons(
        panelNodes: List<ScannedNode>,
        allNodes: List<ScannedNode>
    ): List<ScannedNode> {
        val nodeById = allNodes.associateBy { it.id }
        val childrenByParent = allNodes.filter { it.parentId != null }.groupBy { it.parentId!! }
        val maxScreenWidth = allNodes.maxOfOrNull { it.target.bounds.right } ?: 1080
        val matchedIds = linkedSetOf<String>()
        val results = mutableListOf<ScannedNode>()

        fun collectDescendantTexts(rootId: String): List<String> {
            val texts = mutableListOf<String>()
            val queue = ArrayDeque<String>()
            childrenByParent[rootId].orEmpty().forEach { queue.add(it.id) }
            var steps = 0
            while (queue.isNotEmpty() && steps < 16) {
                val cid = queue.removeFirst()
                steps++
                val c = nodeById[cid] ?: continue
                if (c.target.isEditable || c.target.className.contains("EditText", ignoreCase = true)) {
                    return emptyList()
                }
                val t = c.target.primaryText().trim()
                if (t.isNotBlank()) texts += t
                childrenByParent[cid].orEmpty().forEach { queue.add(it.id) }
            }
            return texts
        }

        val maxAllowedWidth = (maxScreenWidth * 0.85f).toInt()
        for (node in panelNodes) {
            if (!isCancelButton(node.target)) continue
            val parent = node.parentId?.let { nodeById[it] }
            val parentLower = parent?.target?.primaryText()?.trim()?.lowercase().orEmpty()
            val promoteParent = !node.target.isClickable &&
                parent != null &&
                parent.target.isVisible &&
                parent.target.isEnabled &&
                !parent.target.isEditable &&
                !parent.target.isCheckable &&
                (parent.target.isClickable || parent.target.className.contains("Button", ignoreCase = true)) &&
                parent.target.bounds.height in 36..360 &&
                parent.target.bounds.width in 48..maxAllowedWidth &&
                !parentLower.contains("auto") &&
                !parentLower.contains("cash") &&
                !isExitControlCandidate(parent.target)
            val chosen = if (promoteParent && parent != null) {
                parent.copy(
                    target = parent.target.copy(
                        text = parent.target.text.ifBlank { node.target.primaryText() }
                    )
                )
            } else {
                node
            }
            val c = chosen.target
            val validSize = c.bounds.width in 48..maxAllowedWidth && c.bounds.height in 32..360
            val validControl = c.isClickable || c.className.contains("Button", ignoreCase = true)
            if (c.isVisible && c.isEnabled && !c.isEditable && !c.isCheckable && validSize && validControl && matchedIds.add(chosen.id)) {
                results += chosen
            }
        }

        // Compound WebView <button clickable=true text=""> with child texts like "Cancel" + "20.00 TZS"
        for (node in panelNodes) {
            if (node.id in matchedIds) continue
            val t = node.target
            if (!t.isVisible || !t.isEnabled || t.isCheckable) continue
            if (!(t.isClickable || t.className.contains("Button", ignoreCase = true))) continue
            if (t.isEditable || t.primaryText().isNotBlank()) continue
            if (t.bounds.width < 48 || t.bounds.width > maxAllowedWidth) continue
            if (t.bounds.height !in 36..360) continue
            val childTexts = collectDescendantTexts(node.id)
            if (childTexts.isEmpty()) continue
            val combinedLower = childTexts.joinToString(" ").trim().lowercase()
            val hasExplicitCancelChild = childTexts.any {
                val c = it.trim().lowercase()
                c == "cancel" || c == "cancel bet" || c.startsWith("cancel ") || c.startsWith("cancel\n") || c.startsWith("cancel\r")
            } || combinedLower == "cancel" || combinedLower == "cancel bet" || combinedLower.startsWith("cancel ")
            val excluded = combinedLower.contains("auto") || combinedLower.contains("cash") || combinedLower.contains("alarm")
            if (hasExplicitCancelChild && !excluded && !isExitControlCandidate(t) && matchedIds.add(node.id)) {
                results += node.copy(
                    target = t.copy(text = childTexts.joinToString("\n"))
                )
            }
        }

        return results
    }

    private fun isCancelButton(target: UiTarget): Boolean {
        if (!target.isVisible || !target.isEnabled || target.bounds.isEmpty) return false
        if (target.isEditable || target.isCheckable) return false
        if (isExitControlCandidate(target)) return false
        val txt = target.primaryText().trim().lowercase()
        val id = target.viewId.lowercase()
        if (txt.contains("alarm") || id.contains("alarm") ||
            txt.contains("auto") || txt.contains("cash") ||
            txt.contains("close") || txt.contains("dismiss")
        ) {
            return false
        }
        val explicitCancelText = txt == "cancel" ||
            txt == "cancel bet" ||
            txt.startsWith("cancel\n") ||
            txt.startsWith("cancel\r") ||
            txt.startsWith("cancel ")
        val explicitCancelId = id.contains("cancel") &&
            !id.contains("search") &&
            !id.contains("dialog") &&
            !id.contains("close") &&
            (target.isClickable || target.className.contains("Button", ignoreCase = true))
        return explicitCancelText || explicitCancelId
    }

    private fun isStakeStepperMinus(target: UiTarget): Boolean {
        val txt = target.primaryText().trim()
        val id = target.viewId.lowercase()
        return txt == "-" || txt == "−" || id.contains("minus") || id.contains("decrease")
    }

    private fun isStakeStepperPlus(target: UiTarget): Boolean {
        val txt = target.primaryText().trim()
        val id = target.viewId.lowercase()
        return txt == "+" || id.contains("plus") || id.contains("increase")
    }

    private fun isNumericFieldCandidate(
        target: UiTarget,
        minusStepper: UiTarget?,
        plusStepper: UiTarget?
    ): Boolean {
        val txt = target.primaryText().trim()
        val idLower = target.viewId.lowercase()
        val hintLower = target.hintText.lowercase()
        val descLower = target.contentDescription.lowercase()
        val txtLower = txt.lowercase()
        if (idLower.contains("cashout") || idLower.contains("autocash") || idLower.contains("auto_cash")) {
            return false
        }
        val nonStakeTokens = listOf(
            "password", "passcode", "pin", "otp", "email", "phone", "mobile",
            "username", "user_name", "login", "signin", "search",
            "url_bar", "omnibox", "address_bar", "location_bar"
        )
        if (nonStakeTokens.any { token ->
                idLower.contains(token) || hintLower.contains(token) ||
                    descLower.contains(token) || txtLower.contains(token)
            }
        ) {
            return false
        }
        if (ANY_MULTIPLIER_REGEX.containsMatchIn(txt)) {
            return false
        }
        if (target.isEditable) return true
        if (isNumericInputLike(target)) return true
        if (txt.contains("bet", ignoreCase = true)) return false
        val hasNumeric = parseNumericValue(txt) != null
        if (hasNumeric && (idLower.contains("stake") || idLower.contains("amount_input") || idLower.contains("bet_input"))) {
            return true
        }
        if (hasNumeric && minusStepper != null && plusStepper != null) {
            val alignedWithRow = target.bounds.verticalOverlap(minusStepper.bounds) > 0 &&
                target.bounds.verticalOverlap(plusStepper.bounds) > 0
            val strictlyBetween = target.bounds.centerX > minusStepper.bounds.centerX &&
                target.bounds.centerX < plusStepper.bounds.centerX
            if (alignedWithRow && strictlyBetween) return true
        }
        return false
    }

    private fun isNumericInputLike(target: UiTarget): Boolean {
        if (!target.className.contains("EditText", ignoreCase = true)) return false
        return parseNumericValue(target.primaryText()) != null || target.hintText.isNotBlank()
    }

    private fun extractFullUrl(nodes: List<ScannedNode>, isBrowser: Boolean = false): String? {
        val addressBarNode = nodes.firstOrNull { node ->
            val id = node.target.viewId.lowercase()
            (id.contains("url_bar") ||
                id.contains("omnibox") ||
                id.contains("address_bar") ||
                id.contains("url_field") ||
                id.contains("location_bar")) &&
                node.target.primaryText().trim().isNotBlank()
        }
        val addressText = addressBarNode?.target?.primaryText()?.trim().orEmpty()
        normalizeObservedUrl(addressText)?.let { return it }

        val providerOrAssetHostHints = listOf(
            "spribe", "smartsoft", "pragmatic", "evolution", "bgaming",
            "endorphina", "cdn.", "assets.", "static."
        )
        val explicitHttpNode = nodes.firstOrNull { node ->
            val raw = node.target.primaryText().trim()
            if (raw.contains(' ')) return@firstOrNull false
            if (!raw.startsWith("https://", ignoreCase = true) && !raw.startsWith("http://", ignoreCase = true)) {
                return@firstOrNull false
            }
            if (!isBrowser) return@firstOrNull true
            val host = raw.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
            val matchesKnownBrand = KNOWN_PLATFORM_BRANDS.any { host.contains(it) }
            matchesKnownBrand || providerOrAssetHostHints.none { host.contains(it) }
        }
        return explicitHttpNode?.target?.primaryText()?.trim()?.let { normalizeObservedUrl(it) }
    }

    private fun normalizeObservedUrl(rawText: String): String? {
        val trimmed = rawText.trim()
        if (trimmed.isBlank() || trimmed.contains(' ')) return null
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        if (trimmed.contains('.') && !trimmed.endsWith('.')) {
            val hostPart = trimmed.substringBefore('/')
            if (hostPart.contains('.') && hostPart.length in 4..120) {
                return "https://$trimmed"
            }
        }
        return null
    }

    private fun extractPlatformHost(
        fullUrl: String?,
        nodes: List<ScannedNode>,
        packageName: String
    ): String? {
        if (!fullUrl.isNullOrBlank()) {
            val host = fullUrl
                .substringAfter("://", fullUrl)
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore(':')
                .trim()
                .lowercase()
                .removePrefix("www.")
            if (host.contains('.') && !host.contains(' ')) {
                return host
            }
        }

        val combinedText = nodes.joinToString(" ") {
            "${it.target.primaryText()} ${it.target.viewId}"
        }.lowercase()
        val matchedBrand = KNOWN_PLATFORM_BRANDS.firstOrNull { brand ->
            combinedText.contains(brand) || packageName.lowercase().contains(brand)
        }
        if (matchedBrand != null) return matchedBrand

        if (!isBrowserPackage(packageName) && packageName.isNotBlank()) {
            return packageName.lowercase()
        }
        return null
    }

    private fun detectSiteUrl(
        nodes: List<ScannedNode>,
        fullUrl: String? = null,
        platformHost: String? = null
    ): String {
        val urlNode = nodes.firstOrNull {
            val t = it.target.primaryText().lowercase()
            t.contains("betpawa") || t.contains("sportybet") || t.contains("betway") || it.target.viewId.contains("url_bar")
        }
        val text = fullUrl ?: urlNode?.target?.primaryText().orEmpty()
        return when {
            text.contains("betpawa", ignoreCase = true) || platformHost?.contains("betpawa") == true -> "BetPawa"
            text.contains("sportybet", ignoreCase = true) || platformHost?.contains("sportybet") == true -> "SportyBet"
            text.contains("betway", ignoreCase = true) || platformHost?.contains("betway") == true -> "Betway"
            !platformHost.isNullOrBlank() -> platformHost.take(28)
            text.isNotBlank() && text.contains(".") -> text.substringAfter("://", text).substringBefore("/").take(28)
            else -> "BetPawa"
        }
    }

    private fun detectGameName(nodes: List<ScannedNode>, fullUrl: String? = null): String {
        val urlLower = fullUrl?.lowercase().orEmpty()
        if (urlLower.contains("jetx")) return "JetX"
        if (urlLower.contains("spaceman")) return "Spaceman"
        if (urlLower.contains("aviator")) return "Aviator"
        val hasAviator = nodes.any {
            it.target.primaryText().contains("aviator", ignoreCase = true)
        }
        val hasJetX = nodes.any {
            it.target.primaryText().contains("jetx", ignoreCase = true)
        }
        val hasSpaceman = nodes.any {
            it.target.primaryText().contains("spaceman", ignoreCase = true)
        }
        return when {
            hasAviator -> "Aviator"
            hasJetX -> "JetX"
            hasSpaceman -> "Spaceman"
            else -> "Crash Game"
        }
    }

    private fun detectGameId(
        nodes: List<ScannedNode>,
        fullUrl: String?,
        gameName: String,
        hasGameControls: Boolean
    ): String? {
        val urlLower = fullUrl?.lowercase().orEmpty()
        if (urlLower.contains("jetx")) return "jetx"
        if (urlLower.contains("spaceman")) return "spaceman"
        if (urlLower.contains("aviator")) return "aviator"
        if (!hasGameControls) return null
        val joined = nodes.joinToString(" ") { it.target.primaryText() }.lowercase()
        return when {
            joined.contains("jetx") || joined.contains("smartsoft") -> "jetx"
            joined.contains("spaceman") || joined.contains("pragmatic") -> "spaceman"
            joined.contains("aviator") || joined.contains("spribe") || joined.contains("flew away") -> "aviator"
            gameName.equals("Aviator", ignoreCase = true) -> "aviator"
            else -> null
        }
    }

    private fun classifyPlatformScreen(
        packageName: String,
        visibleNodes: List<ScannedNode>,
        hasGameWindow: Boolean,
        fullUrl: String?,
        platformHost: String?
    ): PlatformScreenType {
        if (hasGameWindow) return PlatformScreenType.GAME_ACTIVE

        val urlLower = fullUrl?.lowercase().orEmpty()
        val texts = visibleNodes.map { it.target.primaryText().trim().lowercase() }.filter { it.isNotBlank() }
        val viewIds = visibleNodes.map { it.target.viewId.lowercase() }
        val joined = texts.joinToString(" ")

        val hasPasswordInput = visibleNodes.any { node ->
            val id = node.target.viewId.lowercase()
            val hint = node.target.hintText.lowercase()
            val txt = node.target.primaryText().lowercase()
            node.target.isEditable && (
                id.contains("password") || hint.contains("password") || txt.contains("password") ||
                    id.contains("pin") || hint.contains("enter pin")
                )
        }
        val isLoginUrl = urlLower.contains("/login") || urlLower.contains("/signin") || urlLower.contains("/sign-in") || urlLower.contains("/auth")
        val hasLoginCopy = joined.contains("session expired") ||
            joined.contains("please log in") ||
            joined.contains("please login") ||
            joined.contains("log in to continue") ||
            joined.contains("sign in to continue") ||
            joined.contains("forgot password") ||
            joined.contains("enter your password") ||
            joined.contains("enter password") ||
            joined.contains("verification code") ||
            joined.contains("enter otp")
        val hasLoginButton = texts.any { it == "login" || it == "log in" || it == "sign in" }
        val hasCredentialPrompt = visibleNodes.any { node ->
            val t = node.target.primaryText().lowercase()
            val h = node.target.hintText.lowercase()
            t.contains("phone number") || h.contains("phone") || t.contains("username") || h.contains("username") || t.contains("password")
        }

        val isExplicitGameUrl = (urlLower.contains("aviator") ||
            urlLower.contains("jetx") ||
            urlLower.contains("spaceman")) &&
            !urlLower.contains("/casino") &&
            !urlLower.contains("/games") &&
            !urlLower.contains("/crash") &&
            !urlLower.contains("/lobby") &&
            !isLoginUrl
        val hasLobbyCards = !isExplicitGameUrl && (
            texts.count {
                it == "aviator" || it == "jetx" || it == "spaceman" || it == "plinko" || it == "mines" ||
                    it.contains("crash games") || it.contains("casino")
            } >= 2 || urlLower.contains("/casino") || urlLower.contains("/games") || urlLower.contains("/crash")
            )

        if (isLoginUrl || hasPasswordInput || hasLoginCopy || (hasLoginButton && hasCredentialPrompt) || (hasLoginButton && !hasLobbyCards)) {
            return PlatformScreenType.LOGIN_SCREEN
        }

        val hasHardError = joined.contains("no internet") ||
            joined.contains("offline") ||
            joined.contains("connection lost") ||
            joined.contains("timed out") ||
            joined.contains("network error") ||
            joined.contains("maintenance") ||
            joined.contains("unavailable") ||
            joined.contains("something went wrong") ||
            joined.contains("502") ||
            joined.contains("503") ||
            joined.contains("504")
        if (hasHardError) {
            return PlatformScreenType.LOADING_OR_ERROR
        }

        if (hasLobbyCards || (!isExplicitGameUrl && (joined.contains("popular games") || joined.contains("all games") || joined.contains("virtuals")))) {
            return PlatformScreenType.GAME_LOBBY
        }

        val hasSoftLoading = joined.contains("loading") ||
            joined.contains("please wait") ||
            joined.contains("connecting") ||
            joined.contains("reconnecting") ||
            viewIds.any { it.contains("progress") || it.contains("spinner") || it.contains("loading") }
        if (hasSoftLoading) {
            return PlatformScreenType.LOADING_OR_ERROR
        }

        val urlPath = fullUrl?.substringAfter("://", "")?.substringAfter('/', "")?.substringBefore('?').orEmpty()
        val isHomeUrl = !fullUrl.isNullOrBlank() && (urlPath.isBlank() || urlPath == "home" || urlPath == "en" || urlPath == "sports")
        if (isHomeUrl || (!isExplicitGameUrl && texts.any { it == "home" || it == "sports" || it == "deposit" || it == "promotions" })) {
            return PlatformScreenType.PLATFORM_HOME
        }

        return if (platformHost != null || !isBrowserPackage(packageName)) {
            PlatformScreenType.OTHER_PLATFORM_PAGE
        } else {
            PlatformScreenType.UNKNOWN
        }
    }

    private fun collectClickableTargets(visibleNodes: List<ScannedNode>): List<UiTarget> {
        val seenKeys = mutableSetOf<String>()
        val priorityResults = mutableListOf<UiTarget>()
        val generalResults = mutableListOf<UiTarget>()
        val priorityKeywords = listOf(
            "aviator", "jetx", "spaceman", "crash", "balloon", "zeppelin",
            "flyx", "mines", "plinko", "casino", "games", "lobby"
        )
        for (node in visibleNodes) {
            val t = node.target
            if (!t.isVisible || !t.isEnabled || t.bounds.isEmpty) continue
            val label = t.primaryText().trim()
            if (!t.isClickable && label.isBlank()) continue
            if (label.isBlank() && t.viewId.isBlank()) continue
            if (t.bounds.width < 32 || t.bounds.height < 24) continue
            val key = "${label.lowercase()}|${t.bounds.left},${t.bounds.top},${t.bounds.right},${t.bounds.bottom}"
            if (!seenKeys.add(key)) continue
            val haystack = "${label.lowercase()} ${t.viewId.lowercase()}"
            if (priorityKeywords.any { haystack.contains(it) }) {
                priorityResults += t
            } else if (generalResults.size < 300) {
                generalResults += t
            }
        }
        return (priorityResults + generalResults).take(300)
    }

    private fun detectBalanceAndCurrency(
        nodes: List<ScannedNode>,
        betButton: UiTarget?
    ): Pair<Double?, String> {
        val currencies = listOf("TZS", "KES", "UGX", "GHS", "ZMW", "NGN", "ZAR", "BWP", "USD", "EUR")
        var detectedCurrency = "TZS"
        if (betButton != null) {
            val betText = betButton.primaryText().uppercase()
            currencies.firstOrNull { betText.contains(it) }?.let { detectedCurrency = it }
        }

        val headerNodes = nodes.filter {
            it.target.bounds.top < (betButton?.bounds?.top ?: 500)
        }
        for (node in headerNodes) {
            val text = node.target.primaryText().trim()
            val upper = text.uppercase()
            val matchedCurrency = currencies.firstOrNull { upper.contains(it) }
            if (matchedCurrency != null && !upper.contains("BET")) {
                detectedCurrency = matchedCurrency
                val parsed = com.example.service.ocr.OcrNumberParser.parseAmount(text) ?: parseNumericValue(text)
                if (parsed != null) return parsed to detectedCurrency
            }
            if (node.target.viewId.contains("balance", ignoreCase = true)) {
                val parsed = com.example.service.ocr.OcrNumberParser.parseAmount(text) ?: parseNumericValue(text)
                if (parsed != null) return parsed to detectedCurrency
            }
        }
        // Additive fallback (only reached when legacy rules found nothing): separated currency/amount nodes and
        // European/space-separated formats such as "1.234,50" or "1 234,50".
        val lowered = { n: ScannedNode -> n.target.primaryText().lowercase() }
        val skipWords = listOf("bet", "win", "cash", "auto", "stake", "bonus")
        val labelled = headerNodes.firstOrNull { lowered(it).contains("balance") }
        val pool = if (labelled != null) {
            headerNodes.filter { abs(it.target.bounds.centerY - labelled.target.bounds.centerY) <= 60f || it === labelled }
        } else headerNodes.filter { com.example.service.ocr.OcrNumberParser.currencyOf(it.target.primaryText()) != null }
        for (node in pool.filter { n -> skipWords.none { lowered(n).contains(it) } }) {
            val parsed = com.example.service.ocr.OcrNumberParser.parseAmount(
                node.target.primaryText().replace(Regex("(?i)balance"), " ")
            ) ?: continue
            val cur = com.example.service.ocr.OcrNumberParser.currencyOf(node.target.primaryText())
                ?: pool.firstNotNullOfOrNull { com.example.service.ocr.OcrNumberParser.currencyOf(it.target.primaryText()) }
            return parsed to (cur ?: detectedCurrency)
        }
        return null to detectedCurrency
    }

    private data class PhaseMultiplierAnalysis(
        val liveMultiplier: Double?,
        val lastCrashMultiplier: Double?,
        val phase: GamePhase,
        val ribbonMultipliers: List<Double>
    )

    private data class MultNodeCandidate(
        val value: Double,
        val bounds: RectBounds,
        val orderIndex: Int,
        val isHistoryHinted: Boolean
    )

    private fun detectPhaseAndMultipliers(
        visibleNodes: List<ScannedNode>,
        betButton: UiTarget?,
        cancelButton: UiTarget?,
        panelButtonsTopY: Int?,
        cashOutButton: UiTarget? = null
    ): PhaseMultiplierAnalysis {
        var flewAway = false
        var waitingForNext = false
        var liveMultiplier: Double? = null
        var lastCrash: Double? = null

        val stageFloorY = panelButtonsTopY ?: betButton?.bounds?.top ?: Int.MAX_VALUE
        val multCandidates = mutableListOf<MultNodeCandidate>()

        for (node in visibleNodes) {
            val txt = node.target.primaryText().trim()
            val lower = txt.lowercase()
            val viewId = node.target.viewId.lowercase()

            if (lower.contains("flew away") || lower.contains("crashed")) {
                flewAway = true
                ANY_MULTIPLIER_REGEX.find(txt)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
                    lastCrash = it
                }
            }
            if (lower.contains("waiting for next round") || lower.contains("place your bet") ||
                lower.contains("betting open")
            ) {
                waitingForNext = true
            }

            if (node.target.isEditable || lower.contains("auto") || lower == "2x" || lower == "x2") {
                continue
            }

            // Explicit live multiplier node (keeps T10 & center live multiplier detection accurate)
            if (viewId.contains("live_mult") || viewId.contains("live_multiplier")) {
                val m = ANY_MULTIPLIER_REGEX.find(txt)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (m != null && m >= 1.0) {
                    if (flewAway) lastCrash = lastCrash ?: m else liveMultiplier = m
                }
                continue
            }

            // Skip multipliers below the betting controls (e.g., player bet table)
            if (node.target.bounds.centerY >= stageFloorY) continue

            val cleanTxt = txt.replace(",", "")
            val exactOrCompact = cleanTxt.length <= 16
            val match = if (exactOrCompact) DECIMAL_MULTIPLIER_REGEX.find(cleanTxt) else null
            val parsedVal = match?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                ?: if (viewId.contains("multiplier") || viewId.contains("history")) {
                    ANY_MULTIPLIER_REGEX.find(cleanTxt)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                } else {
                    null
                }

            if (parsedVal != null && parsedVal >= 1.0) {
                val historyHint = viewId.contains("history") || viewId.contains("ribbon") || viewId.contains("payout")
                multCandidates += MultNodeCandidate(
                    value = parsedVal,
                    bounds = node.target.bounds,
                    orderIndex = node.treeOrder,
                    isHistoryHinted = historyHint
                )
            }
        }

        // Group horizontal ribbon rows (>=2 chips on the same Y band in upper area)
        val ribbonMaxY = if (stageFloorY < Int.MAX_VALUE) (stageFloorY * 0.58f).toInt() else Int.MAX_VALUE
        val horizontalRibbonNodes = mutableSetOf<Int>()
        for (anchor in multCandidates) {
            val anchorCy = anchor.bounds.centerY
            if (!anchor.isHistoryHinted && anchorCy > ribbonMaxY) continue
            val rowMatches = multCandidates.filter { other ->
                abs(other.bounds.centerY - anchorCy) <= 45f &&
                    other.bounds.height <= 140 &&
                    (other.isHistoryHinted || other.bounds.centerY <= ribbonMaxY)
            }
            if (rowMatches.size >= 2 || anchor.isHistoryHinted) {
                horizontalRibbonNodes.addAll(rowMatches.map { it.orderIndex })
                if (anchor.isHistoryHinted) horizontalRibbonNodes.add(anchor.orderIndex)
            }
        }

        // Cluster horizontal rows by <=45px Y tolerance (never integer-division buckets) and sort strictly left-to-right
        val rawRibbonNodes = multCandidates
            .filter { it.orderIndex in horizontalRibbonNodes }
            .sortedBy { it.bounds.centerY }
        val clusteredRows = mutableListOf<MutableList<MultNodeCandidate>>()
        for (cand in rawRibbonNodes) {
            val matchingRow = clusteredRows.firstOrNull { row ->
                abs(row.first().bounds.centerY - cand.bounds.centerY) <= 45f
            }
            if (matchingRow != null) {
                matchingRow += cand
            } else {
                clusteredRows += mutableListOf(cand)
            }
        }
        val ribbonSorted = clusteredRows.flatMap { row ->
            val sortedRow = row.sortedWith(compareBy<MultNodeCandidate>({ it.bounds.left }, { it.orderIndex }))
            val dedupedRow = mutableListOf<MultNodeCandidate>()
            for (cand in sortedRow) {
                val isDuplicateNode = dedupedRow.any { prev ->
                    abs(prev.value - cand.value) < 0.001 &&
                        (prev.bounds.overlaps(cand.bounds) ||
                            (abs(prev.bounds.centerX - cand.bounds.centerX) <= 18f &&
                                abs(prev.bounds.centerY - cand.bounds.centerY) <= 18f))
                }
                if (!isDuplicateNode) {
                    dedupedRow += cand
                }
            }
            dedupedRow
        }

        val ribbonMultipliers = ribbonSorted.map { it.value }
        val ribbonBottomY = ribbonSorted.maxOfOrNull { it.bounds.bottom } ?: Int.MIN_VALUE

        // Central live multiplier: non-ribbon candidate below ribbon (or largest height)
        if (liveMultiplier == null && !flewAway) {
            val centerPool = multCandidates
                .filter { it.orderIndex !in horizontalRibbonNodes }
                .filter { ribbonBottomY == Int.MIN_VALUE || it.bounds.centerY > ribbonBottomY }
            liveMultiplier = centerPool.maxWithOrNull(
                compareBy<MultNodeCandidate>({ it.bounds.height }, { it.bounds.area })
            )?.value
        } else if (flewAway && lastCrash == null) {
            val centerPool = multCandidates
                .filter { it.orderIndex !in horizontalRibbonNodes }
                .filter { ribbonBottomY == Int.MIN_VALUE || it.bounds.centerY > ribbonBottomY }
            lastCrash = centerPool.maxWithOrNull(
                compareBy<MultNodeCandidate>({ it.bounds.height }, { it.bounds.area })
            )?.value
        }

        val phase = when {
            flewAway -> GamePhase.CRASHED
            (liveMultiplier != null || cashOutButton != null) && !waitingForNext -> GamePhase.IN_FLIGHT
            waitingForNext || betButton != null || cancelButton != null -> GamePhase.BETTING_OPEN
            else -> GamePhase.UNKNOWN
        }

        return PhaseMultiplierAnalysis(
            liveMultiplier = liveMultiplier,
            lastCrashMultiplier = lastCrash,
            phase = phase,
            ribbonMultipliers = ribbonMultipliers
        )
    }

    private data class AutoCashOutAndOutcome(
        val autoCashOutState: SwitchState = SwitchState.UNREADABLE,
        val autoCashOutTarget: Double? = null,
        val autoCashOutSwitchTarget: UiTarget? = null,
        val autoCashOutTargetField: UiTarget? = null,
        val cashedOutMultiplier: Double? = null,
        val winBannerAmount: Double? = null
    )

    private fun detectAutoCashOutAndOutcome(
        visibleNodes: List<ScannedNode>,
        panelNodes: List<ScannedNode>,
        stakeField: UiTarget?,
        stageFloorY: Int
    ): AutoCashOutAndOutcome {
        val autoCashLabel = panelNodes.firstOrNull { node ->
            val t = node.target.text.lowercase().replace("-", " ").replace("_", " ")
            val d = node.target.contentDescription.lowercase().replace("-", " ").replace("_", " ")
            val id = node.target.viewId.lowercase()
            val combined = "$t $d"
            (combined.contains("auto cash") || combined.contains("autocash") ||
                id.contains("auto_cash") || id.contains("autocash") || id.contains("cashout_switch")) &&
                !combined.contains("auto bet") && !combined.contains("autobet")
        }

        var autoState = SwitchState.UNREADABLE
        var autoTarget: Double? = null
        var autoSwitchTarget: UiTarget? = null
        var autoTargetField: UiTarget? = null

        if (autoCashLabel != null) {
            val rowTolerance = maxOf(autoCashLabel.target.bounds.height * 2, 80)
            val rowNodes = panelNodes.filter { n ->
                val dy = abs(n.target.bounds.centerY - autoCashLabel.target.bounds.centerY)
                val sameParent = autoCashLabel.parentId != null && n.parentId == autoCashLabel.parentId && dy <= 120
                val sameRow = dy <= rowTolerance
                sameParent || sameRow
            }
            val switchNode = if (autoCashLabel.target.isCheckable && autoCashLabel.target.isChecked != null) {
                autoCashLabel
            } else {
                rowNodes.firstOrNull { n ->
                    n.target.isCheckable && n.target.isChecked != null &&
                        !n.target.primaryText().lowercase().contains("auto bet")
                }
            }
            autoSwitchTarget = switchNode?.target
            if (switchNode?.target?.isChecked != null) {
                autoState = if (switchNode.target.isChecked) SwitchState.ON else SwitchState.OFF
            } else {
                val explicitTextSwitch = rowNodes.firstOrNull { n ->
                    val t = n.target.primaryText().trim().lowercase()
                    t == "on" || t == "off" || t == "enabled" || t == "disabled"
                }
                if (explicitTextSwitch != null) {
                    autoSwitchTarget = explicitTextSwitch.target
                    val t = explicitTextSwitch.target.primaryText().trim().lowercase()
                    if (t == "on" || t == "enabled") autoState = SwitchState.ON
                    else if (t == "off" || t == "disabled") autoState = SwitchState.OFF
                }
            }

            val targetCandidate = rowNodes.firstOrNull { n ->
                val t = n.target
                val lower = t.primaryText().trim().lowercase()
                val idLower = t.viewId.lowercase()
                val clsLower = t.className.lowercase()
                val isActualInputControl = t.isEditable ||
                    clsLower.contains("edittext") ||
                    clsLower.contains("textinput") ||
                    idLower.contains("cashout") ||
                    idLower.contains("autocash") ||
                    idLower.contains("auto_cash") ||
                    idLower.contains("target") ||
                    (t.isClickable &&
                        abs(t.bounds.centerY - autoCashLabel.target.bounds.centerY) <= rowTolerance &&
                        t.bounds.centerX >= autoCashLabel.target.bounds.left &&
                        (ANY_MULTIPLIER_REGEX.containsMatchIn(lower) ||
                            com.example.service.ocr.OcrNumberParser.parseTargetValue(lower) != null))
                t.nodeId != stakeField?.nodeId &&
                    t.nodeId != autoCashLabel.id &&
                    t.nodeId != switchNode?.id &&
                    t.nodeId != autoSwitchTarget?.nodeId &&
                    t.isEnabled &&
                    t.isVisible &&
                    !t.isCheckable &&
                    !lower.contains("auto") &&
                    !lower.contains("cancel") &&
                    !lower.contains("bet") &&
                    !lower.contains("cash out") &&
                    !lower.contains("cashout") &&
                    !lower.contains("balance") &&
                    !lower.contains("won") &&
                    lower != "-" && lower != "+" && lower != "−" &&
                    isActualInputControl
            }
            autoTargetField = targetCandidate?.target
            autoTarget = targetCandidate?.let {
                com.example.service.ocr.OcrNumberParser.parseTargetValue(it.target.primaryText())
                    ?: parseNumericValue(it.target.primaryText())
            }?.takeIf { it.isFinite() && it >= 1.01 }
        }

        val bannerPool = visibleNodes.filter { node ->
            node.target.bounds.centerY < stageFloorY || panelNodes.any { it.id == node.id }
        }
        var cashedOutMult: Double? = null
        var winAmount: Double? = null
        for (node in bannerPool) {
            val txt = node.target.primaryText().trim()
            val lower = txt.lowercase()
            val idLower = node.target.viewId.lowercase()
            val isCashOutOfferButton = lower.startsWith("cash out") || lower.startsWith("cashout")
            if (isCashOutOfferButton) continue

            val isConfirmedOutcome = lower.contains("cashed out") ||
                lower.contains("you won") ||
                idLower.contains("win_banner") ||
                idLower.contains("cashed_out") ||
                idLower.contains("my_cashout")
            if (isConfirmedOutcome) {
                if (cashedOutMult == null) {
                    cashedOutMult = ANY_MULTIPLIER_REGEX.find(txt)?.groupValues?.getOrNull(1)
                        ?.toDoubleOrNull()?.takeIf { it >= 1.01 }
                }
                if (winAmount == null) {
                    val withoutMult = ANY_MULTIPLIER_REGEX.replace(txt, " ")
                    winAmount = parseNumericValue(withoutMult)?.takeIf { it > 0.0 }
                }
            }
        }

        return AutoCashOutAndOutcome(
            autoCashOutState = autoState,
            autoCashOutTarget = autoTarget,
            autoCashOutSwitchTarget = autoSwitchTarget,
            autoCashOutTargetField = autoTargetField,
            cashedOutMultiplier = cashedOutMult,
            winBannerAmount = winAmount
        )
    }

    fun parseNumericValue(raw: String): Double? {
        val cleaned = raw.replace(",", "")
            .replace(Regex("(?<=\\d)[\\s\\u00A0\\u202F]+(?=\\d{3}(?:\\D|$))"), "")
        val match = Regex("(\\d+(?:\\.\\d+)?)").find(cleaned) ?: return null
        return match.groupValues[1].toDoubleOrNull()
    }

    private val EXIT_SINGLE_GLYPHS = setOf("x", "×", "✕", "✖", "✗", "✘", "[x]", "(x)")
    private val EXIT_WORD_REGEX = Regex("""\b(close|exit|leave|quit|back|leave\s+game|exit\s+game|close\s+game|quit\s+game)\b""", RegexOption.IGNORE_CASE)
    private val EXIT_VIEW_ID_REGEX = Regex("""(^|[_\-./:])(close|exit|leave|quit|back|ic_close|btn_close|icon_close|close_btn|exit_btn|btn_exit|btn_back|back_btn|exit_game|leave_game|quit_game|game_exit)([_\-./:]|$)""", RegexOption.IGNORE_CASE)

    fun isExitControlText(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return false
        val lower = trimmed.lowercase()
        if (ANY_MULTIPLIER_REGEX.matches(lower) || lower == "2x" || lower == "x2" || lower == "×2") {
            return false
        }
        val lines = lower.split('\n', '\r').map { it.trim() }.filter { it.isNotBlank() }
        if (lines.any { it in EXIT_SINGLE_GLYPHS }) return true
        if (trimmed.length <= 48 && EXIT_WORD_REGEX.containsMatchIn(lower)) {
            val isExplicitGameExit = lower.contains("exit") || lower.contains("leave") || lower.contains("quit") || lower.contains("close")
            val isSafeAction = (lower.contains("bet") || lower.contains("cash out") || lower.contains("cashout")) && !isExplicitGameExit
            if (!isSafeAction) return true
        }
        return false
    }

    fun isExitControlViewId(rawViewId: String): Boolean {
        val id = rawViewId.trim().lowercase()
        if (id.isBlank()) return false
        if (id.contains("url_bar") || id.contains("omnibox") || id.contains("address_bar")) return false
        return EXIT_VIEW_ID_REGEX.containsMatchIn(id)
    }

    fun isLegitimateGameActionLabel(target: UiTarget): Boolean {
        val lower = target.primaryText().trim().lowercase()
        val idLower = target.viewId.trim().lowercase()
        val hasExitSignal = isExitControlText(target.text) ||
            isExitControlText(target.contentDescription) ||
            isExitControlText(target.hintText) ||
            isExitControlViewId(target.viewId)
        if (hasExitSignal) return false
        return lower == "bet" ||
            lower == "place bet" ||
            lower.startsWith("bet\n") ||
            lower.startsWith("bet ") ||
            lower.startsWith("cancel") ||
            lower.startsWith("cash out") ||
            lower.startsWith("cashout") ||
            lower == "-" || lower == "+" || lower == "−" ||
            idLower.contains("bet_button") ||
            idLower == "btn_bet" ||
            idLower.contains("cash_out") ||
            idLower.contains("cashout") ||
            idLower.contains("stake")
    }

    fun isExitControlCandidate(
        target: UiTarget,
        viewport: RectBounds? = null,
        extraChildTexts: List<String> = emptyList()
    ): Boolean {
        val idLower = target.viewId.trim().lowercase()
        if (idLower.contains("url_bar") || idLower.contains("omnibox") || idLower.contains("address_bar")) {
            return false
        }
        if (target.isEditable || isLegitimateGameActionLabel(target)) {
            return false
        }
        if (isExitControlViewId(target.viewId)) return true
        if (isExitControlText(target.text) ||
            isExitControlText(target.contentDescription) ||
            isExitControlText(target.hintText) ||
            extraChildTexts.any { isExitControlText(it) }
        ) {
            return true
        }
        if (viewport != null &&
            viewport.width >= 200 &&
            viewport.height >= 200 &&
            !target.bounds.isEmpty
        ) {
            val childHasGameOrNumericText = extraChildTexts.any { raw ->
                val c = raw.trim().lowercase()
                c.isNotBlank() && (
                    parseNumericValue(c) != null ||
                        c.contains("bet") ||
                        c.contains("cash") ||
                        c.contains("auto") ||
                        c.contains("stake") ||
                        c == "-" || c == "+" || c == "−"
                    )
            }
            if (childHasGameOrNumericText) return false

            val inBottomLeft = target.bounds.centerX <= viewport.left + viewport.width * 0.16f &&
                target.bounds.centerY >= viewport.top + viewport.height * 0.85f
            val compactSize = target.bounds.width in 16..(viewport.width * 0.16f).toInt() &&
                target.bounds.height in 16..(viewport.height * 0.10f).toInt()
            val iconOrButton = target.isClickable ||
                target.className.contains("Button", ignoreCase = true) ||
                target.className.contains("Image", ignoreCase = true)
            val txt = target.primaryText().trim()
            val ambiguousCornerIcon = txt.isEmpty() ||
                txt.lowercase() in setOf("<", "<<", "<-", "←", "‹", "«")
            if (inBottomLeft && compactSize && iconOrButton && ambiguousCornerIcon) {
                return true
            }
        }
        return false
    }

    private fun computeViewportBounds(visibleNodes: List<ScannedNode>): RectBounds? {
        if (visibleNodes.isEmpty()) return null
        val left = visibleNodes.minOf { it.target.bounds.left }.coerceAtLeast(0)
        val top = visibleNodes.minOf { it.target.bounds.top }.coerceAtLeast(0)
        val right = visibleNodes.maxOf { it.target.bounds.right }
        val bottom = visibleNodes.maxOf { it.target.bounds.bottom }
        return RectBounds(left, top, right, bottom).takeIf { !it.isEmpty }
    }

    private fun findExitControlTargets(
        visibleNodes: List<ScannedNode>,
        viewport: RectBounds?,
        excludedGameBounds: List<RectBounds> = emptyList()
    ): List<UiTarget> {
        if (visibleNodes.isEmpty()) return emptyList()
        val nodeById = visibleNodes.associateBy { it.id }
        val childrenByParent = visibleNodes.filter { it.parentId != null }.groupBy { it.parentId!! }
        val vpWidth = viewport?.width?.takeIf { it > 0 } ?: 1080
        val vpHeight = viewport?.height?.takeIf { it > 0 } ?: 1920
        val seenKeys = mutableSetOf<String>()
        val results = mutableListOf<UiTarget>()

        fun collectChildTexts(nodeId: String): List<String> {
            return childrenByParent[nodeId].orEmpty()
                .mapNotNull { it.target.primaryText().trim().takeIf { txt -> txt.isNotBlank() } }
        }

        fun overlapsProtectedGameControl(bounds: RectBounds): Boolean =
            excludedGameBounds.any { it.overlaps(bounds) }

        fun addTargetIfUnique(t: UiTarget) {
            if (t.bounds.isEmpty) return
            if (overlapsProtectedGameControl(t.bounds)) return
            val key = "${t.nodeId}|${t.bounds.left},${t.bounds.top},${t.bounds.right},${t.bounds.bottom}"
            if (seenKeys.add(key)) {
                results += t
            }
        }

        for (node in visibleNodes) {
            val childTexts = collectChildTexts(node.id)
            if (!isExitControlCandidate(node.target, viewport, childTexts)) continue
            if (overlapsProtectedGameControl(node.target.bounds)) continue
            addTargetIfUnique(node.target)
            // Promote direct clickable parent container (e.g. compact wrapper ViewGroup around an "X" TextView/ImageView)
            var parentId = node.parentId
            var depth = 0
            while (parentId != null && depth < 2) {
                val parentNode = nodeById[parentId] ?: break
                val pt = parentNode.target
                val reasonableParentSize = pt.bounds.width <= (vpWidth * 0.18f).toInt() &&
                    pt.bounds.height <= (vpHeight * 0.12f).toInt()
                val parentChildTexts = collectChildTexts(parentNode.id)
                val parentWrapsGameControls = parentChildTexts.size > 3 || parentChildTexts.any { c ->
                    val lc = c.lowercase()
                    parseNumericValue(c) != null ||
                        lc.contains("bet") ||
                        lc.contains("cash") ||
                        lc.contains("auto") ||
                        lc.contains("stake")
                }
                if (pt.isClickable &&
                    reasonableParentSize &&
                    !parentWrapsGameControls &&
                    !isLegitimateGameActionLabel(pt) &&
                    !overlapsProtectedGameControl(pt.bounds)
                ) {
                    addTargetIfUnique(
                        pt.copy(
                            text = pt.text.ifBlank { node.target.primaryText() },
                            contentDescription = pt.contentDescription.ifBlank { node.target.contentDescription },
                            viewId = pt.viewId.ifBlank { node.target.viewId }
                        )
                    )
                    break
                }
                parentId = parentNode.parentId
                depth++
            }
        }
        return results
    }
}
