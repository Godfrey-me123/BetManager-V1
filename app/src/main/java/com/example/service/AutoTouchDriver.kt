package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Browser
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.abs

enum class TouchActionType {
    BET_TAP,
    CASHOUT_TAP,
    FIELD_FOCUS_TAP,
    AUTO_CASHOUT_CONTROL,
    RECOVERY_NAV_TAP,
    KEYBOARD_DISMISS_BACK,
    DIRECT_COORDINATE_TAP,
    NODE_CLICK
}

enum class TouchAuditDecision {
    ACCEPTED,
    DISPATCHED,
    REJECTED_EXIT_GUARD,
    SKIPPED_DEBOUNCE,
    FAILED
}

data class TouchAuditEvent(
    val timestampMs: Long,
    val sourceFunction: String,
    val actionType: TouchActionType,
    val decision: TouchAuditDecision,
    val reason: String,
    val targetText: String = "",
    val targetContentDescription: String = "",
    val targetViewId: String = "",
    val targetBounds: RectBounds? = null,
    val tapX: Float? = null,
    val tapY: Float? = null,
    val packageName: String = "",
    val gameName: String = "",
    val sessionActive: Boolean = false
) {
    fun toLogSummary(): String =
        "TOUCH_${decision.name} [${actionType.name}] ($sourceFunction)"

    fun toLogDetails(): String =
        "ts=$timestampMs pkg=${packageName.ifBlank { "-" }} game=${gameName.ifBlank { "-" }} " +
            "session=$sessionActive tap=(${tapX?.toInt() ?: -1},${tapY?.toInt() ?: -1}) " +
            "text='${targetText}' desc='${targetContentDescription}' id='${targetViewId}' " +
            "bounds=${targetBounds ?: "none"} reason=$reason"
}

data class TouchSafetyResult(
    val allowed: Boolean,
    val reason: String
)

enum class GestureDispatchStatus {
    COMPLETED,
    CANCELLED,
    UNCERTAIN_TIMEOUT
}

enum class ClickOutcome {
    CLICKED_NODE,
    TAPPED_GESTURE,
    SKIPPED_DEBOUNCE,
    REFUSED_DISABLED,
    UNCERTAIN_TIMEOUT,
    FAILED
}

data class ClickResult(
    val outcome: ClickOutcome,
    val reason: String
) {
    val isProceedable: Boolean
        get() = outcome == ClickOutcome.CLICKED_NODE ||
            outcome == ClickOutcome.TAPPED_GESTURE ||
            outcome == ClickOutcome.SKIPPED_DEBOUNCE

    val isDispatched: Boolean
        get() = outcome == ClickOutcome.CLICKED_NODE ||
            outcome == ClickOutcome.TAPPED_GESTURE
}

data class FieldEntryResult(
    val success: Boolean,
    val readBackText: String = "",
    val readBackValue: Double? = null,
    val errorReason: String? = null,
    val usedTouchTap: Boolean = false,
    val diagnosticCode: String? = null
)

data class SwitchToggleResult(
    val success: Boolean,
    val verifiedState: SwitchState,
    val tappedCount: Int = 0,
    val uncertain: Boolean = false,
    val errorReason: String? = null,
    val diagnosticCode: String? = null
)

data class StakeSyncResult(
    val success: Boolean,
    val alreadySynced: Boolean = false,
    val readBackText: String = "",
    val readBackValue: Double? = null,
    val errorReason: String? = null,
    val usedTouchTap: Boolean = false,
    val yieldedToPriority: Boolean = false
)

data class VerifiedStakeSnapshot(
    val value: Double,
    val text: String,
    val formattedStake: String = text,
    val verifiedAtMs: Long,
    val fieldBounds: RectBounds,
    val nodeId: String,
    val viewId: String = "",
    val progressionVersion: Long = -1L,
    val gameId: String = "",
    val packageName: String = "",
    val sessionGeneration: Long = 0L,
    val preparationGeneration: Long = 0L,
    val verified: Boolean = true
)

data class PreparedStakeValidationResult(
    val valid: Boolean,
    val reason: String,
    val snapshot: VerifiedStakeSnapshot? = null,
    val liveReadBackText: String = "",
    val liveReadBackValue: Double? = null
)

data class PreTapStakeVerification(
    val verified: Boolean,
    val readBackText: String,
    val readBackValue: Double?,
    val verifiedAtMs: Long,
    val usedCachedReadBack: Boolean = false,
    val reason: String? = null
)

/**
 * Abstraction over AccessibilityService window/node/gesture operations so AutoTouchDriver
 * can run cleanly against real Android AccessibilityService AND Robolectric/unit fakes.
 */
interface DriverPlatform {
    val ownPackageName: String
    val preferRealTouchGesture: Boolean get() = false
    fun scanScreen(): ScreenMap
    fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = scanScreen()
    fun scanScreenWithPanels(
        preferredBetPanelBounds: RectBounds?,
        preferredCashOutPanelBounds: RectBounds?
    ): ScreenMap = scanScreenWithPanel(preferredBetPanelBounds)
    fun detectBetTargetAt(handBounds: RectBounds): DetectedHandTarget? = null
    fun detectCashOutTargetAt(handBounds: RectBounds): DetectedCashOutTarget? = null
    fun hasExternalWindowAt(bounds: RectBounds): Boolean = false
    fun findNode(query: String, editableOnly: Boolean): UiTarget?
    fun findFocusedInput(): UiTarget?
    fun refreshNode(
        nodeId: String,
        expectedBounds: RectBounds? = null,
        preferredViewId: String? = null
    ): UiTarget? = null
    fun hasImeWindow(): Boolean
    fun performNodeClick(nodeId: String): Boolean
    fun performFocus(nodeId: String): Boolean = false
    fun performClearFocus(nodeId: String): Boolean = false
    fun performImeEnter(nodeId: String): Boolean = false
    fun performSetText(nodeId: String, text: String): Boolean
    fun performPaste(nodeId: String, text: String): Boolean = false
    fun findImeKeyTargets(): List<UiTarget> = emptyList()
    suspend fun clickImeKey(keyTarget: UiTarget): Boolean = performNodeClick(keyTarget.nodeId)
    suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long = 75L): Boolean
    suspend fun dispatchTapGestureDetailed(x: Float, y: Float, durationMs: Long = 75L): GestureDispatchStatus =
        if (dispatchTapGesture(x, y, durationMs)) GestureDispatchStatus.COMPLETED else GestureDispatchStatus.CANCELLED
    fun performGlobalBack(): Boolean
    fun openUrlInPackage(url: String, packageName: String): Boolean = false
    fun findVisibleClickableTargets(): List<UiTarget> = emptyList()
    fun currentTimeMs(): Long = System.currentTimeMillis()
}

/**
 * Real AccessibilityService implementation of DriverPlatform using AutoTouch's exact
 * node-finding, clickable-parent walk, ACTION_SET_TEXT, and real dispatchGesture mechanics.
 */
class AndroidAccessibilityPlatform(
    private val service: AccessibilityService,
    private val onPassThroughRequested: ((Boolean) -> Unit)? = null,
    private val isPointOverOverlay: ((Float, Float) -> Boolean)? = null
) : DriverPlatform {

    override val ownPackageName: String get() = service.packageName
    override val preferRealTouchGesture: Boolean get() = true
    private val mainHandler = Handler(Looper.getMainLooper())
    private val nodeRegistry = ConcurrentHashMap<String, AccessibilityNodeInfo>()
    private val captureSeq = AtomicLong(0L)
    private val imeSeq = AtomicLong(0L)

    override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)

    override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap =
        scanScreenWithPanels(preferredBetPanelBounds, null)

    override fun scanScreenWithPanels(
        preferredBetPanelBounds: RectBounds?,
        preferredCashOutPanelBounds: RectBounds?
    ): ScreenMap {
        val (detectedPkg, captured, hasIme) = captureCurrentNodes()
        return AccessibilityController.scanNodes(
            packageName = detectedPkg,
            nodes = captured,
            hasImeWindow = hasIme,
            preferredBetPanelBounds = preferredBetPanelBounds,
            preferredCashOutPanelBounds = preferredCashOutPanelBounds
        )
    }

    override fun detectBetTargetAt(handBounds: RectBounds): DetectedHandTarget? {
        val (_, captured, _) = captureCurrentNodes()
        return AccessibilityController.detectBetTargetAtHand(handBounds, captured)
    }

    override fun detectCashOutTargetAt(handBounds: RectBounds): DetectedCashOutTarget? {
        val (_, captured, _) = captureCurrentNodes()
        return AccessibilityController.detectCashOutTargetAtHand(handBounds, captured)
    }

    private inline fun <T> safeA11y(default: T, block: () -> T): T = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        default
    }

    private fun safeRoots(): List<AccessibilityNodeInfo> {
        val windowRoots = safeA11y(emptyList()) {
            service.windows.orEmpty().mapNotNull { w -> safeA11y(null) { w.root } }
        }
        return windowRoots.ifEmpty {
            listOfNotNull(safeA11y(null) { service.rootInActiveWindow })
        }.filter { root ->
            val pkg = safeA11y(null) { root.packageName?.toString() }
            !AccessibilityController.isIgnoredSystemPackage(pkg, ownPackageName)
        }
    }

    override fun hasExternalWindowAt(bounds: RectBounds): Boolean {
        if (bounds.isEmpty) return false
        val roots = safeRoots()
        val cx = bounds.centerX.toInt()
        val cy = bounds.centerY.toInt()
        return roots.any { root ->
            safeA11y(false) {
                val r = Rect().also { root.getBoundsInScreen(it) }
                !r.isEmpty && (r.contains(cx, cy) || RectBounds.fromAndroidRect(r).overlaps(bounds))
            }
        }
    }

    private fun captureCurrentNodes(): Triple<String, List<ScannedNode>, Boolean> {
        val windows = safeA11y(emptyList()) {
            service.windows.orEmpty().sortedWith(
                compareByDescending<AccessibilityWindowInfo> { safeA11y(false) { it.isActive } }
                    .thenByDescending { safeA11y(false) { it.isFocused } }
                    .thenByDescending { safeA11y(false) { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } }
                    .thenByDescending { safeA11y(0) { it.layer } }
            )
        }
        val hasIme = windows.any { isVisibleImeWindow(it) }
        val roots = windows.mapNotNull { safeA11y(null) { it.root } }
            .ifEmpty { listOfNotNull(safeA11y(null) { service.rootInActiveWindow }) }

        val seq = captureSeq.incrementAndGet()
        val minRetainSeq = seq - 3L
        if (minRetainSeq > 0L) {
            nodeRegistry.keys.removeIf { key ->
                key.startsWith("s") && key.substring(1).substringBefore('_').toLongOrNull()?.let { it < minRetainSeq } == true
            }
        }
        val captured = mutableListOf<ScannedNode>()
        var detectedPkg = ""
        var fallbackLauncherPkg = ""
        var order = 0

        for (root in roots) {
            val pkg = safeA11y("") { root.packageName?.toString().orEmpty() }
            if (AccessibilityController.isIgnoredSystemPackage(pkg, ownPackageName)) {
                if (fallbackLauncherPkg.isBlank() && AccessibilityController.isLauncherPackage(pkg)) {
                    fallbackLauncherPkg = pkg
                }
                continue
            }
            if (detectedPkg.isBlank()) detectedPkg = pkg

            val queue = ArrayDeque<Pair<AccessibilityNodeInfo, String?>>()
            queue.add(root to null)
            while (queue.isNotEmpty()) {
                val (node, parentId) = queue.removeFirst()
                val extracted = safeA11y(null) {
                    val nodeId = "s${seq}_${order}"
                    val rect = Rect().also { node.getBoundsInScreen(it) }
                    val isCheckable = node.isCheckable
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
                        isChecked = if (isCheckable) node.isChecked else null,
                        isCheckable = isCheckable,
                        isFocused = node.isFocused
                    )
                    val childCount = node.childCount
                    val children = ArrayList<AccessibilityNodeInfo>(childCount.coerceIn(0, 64))
                    for (i in 0 until childCount) {
                        safeA11y(null) { node.getChild(i) }?.let { children.add(it) }
                    }
                    Triple(nodeId, uiTarget, children)
                } ?: continue

                val (nodeId, uiTarget, children) = extracted
                nodeRegistry[nodeId] = node
                captured += ScannedNode(nodeId, uiTarget, parentId, order)
                order++
                for (child in children) {
                    queue.add(child to nodeId)
                }
            }
        }
        return Triple(detectedPkg.ifBlank { fallbackLauncherPkg }, captured, hasIme)
    }

    override fun findNode(query: String, editableOnly: Boolean): UiTarget? {
        val q = query.trim().lowercase()
        val roots = safeRoots()

        var partial: UiTarget? = null
        var order = 0
        for (root in roots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                val children = safeA11y(emptyList()) {
                    val count = n.childCount
                    buildList(count.coerceIn(0, 64)) {
                        for (i in 0 until count) safeA11y(null) { n.getChild(i) }?.let(::add)
                    }
                }
                children.forEach(queue::add)

                val target = safeA11y(null) {
                    if (editableOnly && !n.isEditable) return@safeA11y null
                    if (!n.isVisibleToUser) return@safeA11y null

                    val id = "find_${order++}"
                    val rect = Rect().also(n::getBoundsInScreen)
                    val isCheckable = n.isCheckable
                    val built = UiTarget(
                        nodeId = id,
                        bounds = RectBounds.fromAndroidRect(rect),
                        text = n.text?.toString().orEmpty(),
                        contentDescription = n.contentDescription?.toString().orEmpty(),
                        hintText = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            n.hintText?.toString().orEmpty()
                        } else {
                            ""
                        },
                        viewId = n.viewIdResourceName?.substringAfter(":id/").orEmpty(),
                        className = n.className?.toString().orEmpty(),
                        isEditable = n.isEditable,
                        isEnabled = n.isEnabled,
                        isClickable = n.isClickable,
                        isVisible = n.isVisibleToUser,
                        isChecked = if (isCheckable) n.isChecked else null,
                        isCheckable = isCheckable,
                        isFocused = n.isFocused
                    )
                    nodeRegistry[id] = n
                    built
                } ?: continue

                val candidates = listOf(
                    target.text,
                    target.contentDescription,
                    target.hintText,
                    target.viewId
                ).filter { it.isNotBlank() }.map { it.trim().lowercase() }

                if (candidates.any { it == q }) return target
                if (partial == null && candidates.any { it.contains(q) }) partial = target
            }
        }
        return partial
    }

    override fun findFocusedInput(): UiTarget? {
        val roots = safeRoots()

        for (root in roots) {
            val foundTarget = safeA11y(null) {
                val focused = safeA11y(null) { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
                    ?: findFocusedEditableFallback(root)
                    ?: return@safeA11y null
                runCatching { focused.refresh() }
                val id = "focused_${System.nanoTime()}"
                val rect = Rect().also(focused::getBoundsInScreen)
                val target = UiTarget(
                    nodeId = id,
                    bounds = RectBounds.fromAndroidRect(rect),
                    text = focused.text?.toString().orEmpty(),
                    contentDescription = focused.contentDescription?.toString().orEmpty(),
                    hintText = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        focused.hintText?.toString().orEmpty()
                    } else {
                        ""
                    },
                    viewId = focused.viewIdResourceName?.substringAfter(":id/").orEmpty(),
                    className = focused.className?.toString().orEmpty(),
                    isEditable = focused.isEditable,
                    isEnabled = focused.isEnabled,
                    isClickable = focused.isClickable,
                    isVisible = focused.isVisibleToUser,
                    isFocused = true
                )
                nodeRegistry[id] = focused
                target
            }
            if (foundTarget != null) return foundTarget
        }
        return null
    }

    override fun refreshNode(
        nodeId: String,
        expectedBounds: RectBounds?,
        preferredViewId: String?
    ): UiTarget? {
        if (nodeId.isBlank()) return null
        val node = nodeRegistry[nodeId] ?: return null
        return safeA11y(null) {
            val refreshed = runCatching { node.refresh() }.getOrDefault(false)
            if (!refreshed || !node.isVisibleToUser) return@safeA11y null
            val rect = Rect().also(node::getBoundsInScreen)
            val rectBounds = RectBounds.fromAndroidRect(rect)
            if (rectBounds.isEmpty) return@safeA11y null
            if (expectedBounds != null && !expectedBounds.isEmpty) {
                val tol = 48
                val nearBounds = rectBounds.overlaps(expectedBounds) || (
                    abs(rectBounds.left - expectedBounds.left) <= tol &&
                        abs(rectBounds.top - expectedBounds.top) <= tol &&
                        abs(rectBounds.right - expectedBounds.right) <= tol &&
                        abs(rectBounds.bottom - expectedBounds.bottom) <= tol
                    )
                if (!nearBounds) return@safeA11y null
            }
            val viewId = node.viewIdResourceName?.substringAfter(":id/").orEmpty()
            if (!preferredViewId.isNullOrBlank() && viewId.isNotBlank() && viewId != preferredViewId) {
                return@safeA11y null
            }
            val isCheckable = node.isCheckable
            UiTarget(
                nodeId = nodeId,
                bounds = rectBounds,
                text = node.text?.toString().orEmpty(),
                contentDescription = node.contentDescription?.toString().orEmpty(),
                hintText = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    node.hintText?.toString().orEmpty()
                } else {
                    ""
                },
                viewId = viewId,
                className = node.className?.toString().orEmpty(),
                isEditable = node.isEditable,
                isEnabled = node.isEnabled,
                isClickable = node.isClickable,
                isVisible = node.isVisibleToUser,
                isChecked = if (isCheckable) node.isChecked else null,
                isCheckable = isCheckable,
                isFocused = node.isFocused
            )
        }
    }

    private fun findFocusedEditableFallback(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val matched = safeA11y(false) { n.isVisibleToUser && n.isEditable && n.isFocused }
            if (matched) return n
            safeA11y(Unit) {
                for (i in 0 until n.childCount) {
                    safeA11y(null) { n.getChild(i) }?.let(queue::add)
                }
            }
        }
        return null
    }

    override fun hasImeWindow(): Boolean = safeA11y(false) {
        service.windows.orEmpty().any { isVisibleImeWindow(it) }
    }

    private fun isVisibleImeWindow(window: AccessibilityWindowInfo): Boolean = safeA11y(false) {
        if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@safeA11y false
        val root = safeA11y(null) { window.root } ?: return@safeA11y false
        if (!root.isVisibleToUser) return@safeA11y false
        val bounds = Rect().also { window.getBoundsInScreen(it) }
        if (bounds.isEmpty) return@safeA11y false
        val displayHeight = runCatching { service.resources.displayMetrics.heightPixels }.getOrDefault(1920)
        val minHeight = maxOf(260, (displayHeight * 0.22f).toInt())
        val minBottom = (displayHeight * 0.72f).toInt()
        bounds.width() >= 200 && bounds.height() >= minHeight && bounds.bottom >= minBottom
    }

    override fun performNodeClick(nodeId: String): Boolean {
        val node = nodeRegistry[nodeId] ?: return false
        return safeA11y(false) {
            var target: AccessibilityNodeInfo? = node
            var depth = 0
            while (target != null && !target.isClickable && depth < 32) {
                target = target.parent
                depth++
            }
            target != null && target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    override fun performFocus(nodeId: String): Boolean {
        val node = nodeRegistry[nodeId] ?: return false
        return safeA11y(false) {
            runCatching { node.refresh() }
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }
    }

    override fun performClearFocus(nodeId: String): Boolean {
        val node = nodeRegistry[nodeId] ?: return false
        return safeA11y(false) {
            runCatching { node.refresh() }
            node.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
        }
    }

    override fun performImeEnter(nodeId: String): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return false
        val node = nodeRegistry[nodeId] ?: return false
        return safeA11y(false) {
            runCatching { node.refresh() }
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    }

    override fun performSetText(nodeId: String, text: String): Boolean {
        val node = nodeRegistry[nodeId] ?: return false
        return safeA11y(false) {
            runCatching { node.refresh() }
            if (!node.isFocused) {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
    }

    override fun performPaste(nodeId: String, text: String): Boolean {
        val node = nodeRegistry[nodeId] ?: return false
        return safeA11y(false) {
            runCatching { node.refresh() }
            if (!node.isFocused) {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
            val clipboard = service.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                ?: return@safeA11y false
            runCatching {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("bet_value", text))
            }.getOrElse { return@safeA11y false }
            val existingLen = node.text?.length ?: 0
            if (existingLen > 0) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
    }

    override fun findImeKeyTargets(): List<UiTarget> {
        val imeWindows = safeA11y(emptyList()) {
            service.windows.orEmpty().filter { isVisibleImeWindow(it) }
        }
        if (imeWindows.isEmpty()) return emptyList()
        val seq = imeSeq.incrementAndGet()
        val minRetainSeq = seq - 2L
        if (minRetainSeq > 0L) {
            nodeRegistry.keys.removeIf { key ->
                key.startsWith("ime_") && key.substring(4).substringBefore('_').toLongOrNull()?.let { it < minRetainSeq } == true
            }
        }
        val out = mutableListOf<UiTarget>()
        var order = 0
        for (w in imeWindows) {
            val root = safeA11y(null) { w.root } ?: continue
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            while (queue.isNotEmpty() && out.size < 96) {
                val n = queue.removeFirst()
                val children = safeA11y(emptyList()) {
                    val count = n.childCount
                    buildList(count.coerceIn(0, 64)) {
                        for (i in 0 until count) safeA11y(null) { n.getChild(i) }?.let(::add)
                    }
                }
                children.forEach(queue::add)

                val target = safeA11y(null) {
                    if (!n.isVisibleToUser || !n.isEnabled) return@safeA11y null
                    val rect = Rect().also(n::getBoundsInScreen)
                    if (rect.isEmpty) return@safeA11y null
                    val txt = n.text?.toString().orEmpty().trim()
                    val desc = n.contentDescription?.toString().orEmpty().trim()
                    val viewId = n.viewIdResourceName?.substringAfter(":id/").orEmpty()
                    if (!n.isClickable && txt.isBlank() && desc.isBlank()) return@safeA11y null
                    if (txt.length > 16 && desc.isBlank()) return@safeA11y null
                    val id = "ime_${seq}_${order++}"
                    val built = UiTarget(
                        nodeId = id,
                        bounds = RectBounds.fromAndroidRect(rect),
                        text = txt,
                        contentDescription = desc,
                        viewId = viewId,
                        className = n.className?.toString().orEmpty(),
                        isClickable = n.isClickable,
                        isEnabled = n.isEnabled,
                        isVisible = n.isVisibleToUser
                    )
                    nodeRegistry[id] = n
                    built
                }
                if (target != null) out += target
            }
        }
        return out
    }

    override suspend fun clickImeKey(keyTarget: UiTarget): Boolean {
        if (performNodeClick(keyTarget.nodeId)) return true
        if (keyTarget.bounds.isEmpty) return false
        return dispatchTapGesture(keyTarget.bounds.centerX, keyTarget.bounds.centerY, durationMs = 55L)
    }

    override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean =
        dispatchTapGestureDetailed(x, y, durationMs) == GestureDispatchStatus.COMPLETED

    override suspend fun dispatchTapGestureDetailed(
        x: Float,
        y: Float,
        durationMs: Long
    ): GestureDispatchStatus = withContext(Dispatchers.Main) {
        if (!x.isFinite() || !y.isFinite()) {
            return@withContext GestureDispatchStatus.CANCELLED
        }
        val metrics = runCatching { service.resources.displayMetrics }.getOrNull()
        val maxW = (metrics?.widthPixels ?: 0).toFloat()
        val maxH = (metrics?.heightPixels ?: 0).toFloat()
        val tapX = if (maxW > 4f) x.coerceIn(1f, maxW - 2f) else x.coerceAtLeast(1f)
        val tapY = if (maxH > 4f) y.coerceIn(1f, maxH - 2f) else y.coerceAtLeast(1f)

        val needsPassThrough = runCatching {
            onPassThroughRequested != null &&
                (isPointOverOverlay == null || isPointOverOverlay.invoke(tapX, tapY))
        }.getOrDefault(onPassThroughRequested != null)
        if (needsPassThrough) {
            runCatching { onPassThroughRequested?.invoke(true) }
            // Allow SurfaceFlinger / WindowManager enough time to commit FLAG_NOT_TOUCHABLE
            delay(45L)
        }
        try {
            val maxAllowedDuration = runCatching { GestureDescription.getMaxGestureDuration() }
                .getOrDefault(60_000L)
                .coerceAtLeast(1L)
            val minDuration = minOf(50L, maxAllowedDuration)
            val safeDuration = durationMs.coerceIn(minDuration, maxAllowedDuration)
            val callbackTimeoutMs = (safeDuration + 300L).coerceAtLeast(350L)
            withTimeoutOrNull(callbackTimeoutMs) {
                suspendCancellableCoroutine<GestureDispatchStatus> { cont ->
                    try {
                        val path = Path().apply {
                            moveTo(tapX, tapY)
                            lineTo(tapX, tapY)
                        }
                        val gesture = GestureDescription.Builder()
                            .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
                            .build()
                        val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(GestureDispatchStatus.COMPLETED)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(GestureDispatchStatus.CANCELLED)
                            }
                        }, mainHandler)
                        if (!accepted && cont.isActive) cont.resume(GestureDispatchStatus.CANCELLED)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume(GestureDispatchStatus.CANCELLED)
                    }
                }
            } ?: GestureDispatchStatus.UNCERTAIN_TIMEOUT
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            GestureDispatchStatus.CANCELLED
        } finally {
            if (needsPassThrough) {
                withContext(NonCancellable) {
                    delay(12L)
                    runCatching { onPassThroughRequested?.invoke(false) }
                }
            }
        }
    }

    override fun performGlobalBack(): Boolean {
        // Never dispatch Android Back unless an actual bottom-anchored keyboard window is still open;
        // otherwise Chrome/the game treats Back as navigating out of the game.
        if (!hasImeWindow()) return false
        return safeA11y(false) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }

    override fun openUrlInPackage(url: String, packageName: String): Boolean = false

    override fun findVisibleClickableTargets(): List<UiTarget> {
        val (_, captured, _) = captureCurrentNodes()
        return captured
            .map { it.target }
            .filter { it.isVisible && it.isEnabled && !it.bounds.isEmpty && (it.isClickable || it.primaryText().isNotBlank()) }
            .take(60)
    }
}

/**
 * The ONLY class that performs taps, clicks, focus, and text entry (Section 2).
 */
class AutoTouchDriver(
    private val platform: DriverPlatform,
    var screenContextProvider: (() -> ScreenMap?)? = null,
    var sessionContextProvider: (() -> Pair<String, Boolean>)? = null,
    var onTouchAudit: ((TouchAuditEvent) -> Unit)? = null,
    var protectedOverlayBoundsProvider: () -> List<RectBounds> = { emptyList() }
) {
    private data class TapStamp(val x: Float, val y: Float, val timeMs: Long)
    private val tapLock = Any()
    private val auditLock = Any()
    private val lastTapByGroup = mutableMapOf<String, TapStamp>()
    private val gestureMutex = kotlinx.coroutines.sync.Mutex()
    private val fieldSyncMutex = kotlinx.coroutines.sync.Mutex()
    private val keyboardDismissMutex = kotlinx.coroutines.sync.Mutex()
    private val recentAuditEvents = ArrayDeque<TouchAuditEvent>()

    /** Caller currently owning the single keyboard-dismissal operation, or null when idle. */
    @Volatile
    private var keyboardDismissOwner: String? = null

    private val keyboardDismissSequence = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var lastRecoveryBackAttemptId: String = ""

    @Volatile
    private var lastRecoveryBackAtMs: Long = Long.MIN_VALUE / 2

    @Volatile
    private var lastRecoveryBackEvidenceMs: Long = -1L

    @Volatile
    var lastScreenContext: ScreenMap? = null

    @Volatile
    var lastVerifiedStake: VerifiedStakeSnapshot? = null
        private set

    private val preparationSeq = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    var lastOperationOrder: List<String> = emptyList()

    @Volatile
    private var lastImeDismissBackAtMs: Long = Long.MIN_VALUE / 2

    @Volatile
    private var imeClosedSinceLastBack: Boolean = true

    fun invalidateVerifiedStakeCache() {
        lastVerifiedStake = null
    }

    fun recordVerifiedPreparedStake(
        value: Double,
        text: String,
        formattedStake: String,
        fieldTarget: UiTarget,
        progressionVersion: Long = -1L,
        gameId: String = "",
        packageName: String = "",
        sessionGeneration: Long = 0L
    ): VerifiedStakeSnapshot {
        val snap = VerifiedStakeSnapshot(
            value = value,
            text = text,
            formattedStake = formattedStake,
            verifiedAtMs = platform.currentTimeMs(),
            fieldBounds = fieldTarget.bounds,
            nodeId = fieldTarget.nodeId,
            viewId = fieldTarget.viewId,
            progressionVersion = progressionVersion,
            gameId = gameId,
            packageName = packageName,
            sessionGeneration = sessionGeneration,
            preparationGeneration = preparationSeq.incrementAndGet(),
            verified = true
        )
        lastVerifiedStake = snap
        return snap
    }

    fun validatePreparedStake(
        expectedValue: Double,
        tolerance: Double,
        expectedProgressionVersion: Long,
        expectedGameId: String,
        expectedPackageName: String,
        expectedSessionGeneration: Long,
        liveField: UiTarget?
    ): PreparedStakeValidationResult {
        val snap = lastVerifiedStake
            ?: return PreparedStakeValidationResult(false, "No verified prepared stake cached")
        if (!snap.verified) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(false, "Cached stake snapshot is marked unverified")
        }
        if (platform.hasImeWindow()) {
            return PreparedStakeValidationResult(false, "Keyboard/IME window open before bet execution")
        }
        if (abs(snap.value - expectedValue) > tolerance) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(
                false,
                "Prepared stake ${snap.value} differs from authoritative stake $expectedValue"
            )
        }
        if (expectedProgressionVersion >= 0L &&
            (snap.progressionVersion < 0L || snap.progressionVersion != expectedProgressionVersion)
        ) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(
                false,
                "Prepared stake progression version mismatch (${snap.progressionVersion} != $expectedProgressionVersion)"
            )
        }
        if (expectedSessionGeneration > 0L && snap.sessionGeneration != expectedSessionGeneration) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(
                false,
                "Prepared stake session generation changed (${snap.sessionGeneration} != $expectedSessionGeneration)"
            )
        }
        if (expectedPackageName.isNotBlank() &&
            snap.packageName.isNotBlank() &&
            !snap.packageName.equals(expectedPackageName, ignoreCase = true)
        ) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(
                false,
                "Prepared stake package mismatch (${snap.packageName} != $expectedPackageName)"
            )
        }
        if (expectedGameId.isNotBlank() &&
            snap.gameId.isNotBlank() &&
            !snap.gameId.equals(expectedGameId, ignoreCase = true)
        ) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(
                false,
                "Prepared stake game mismatch (${snap.gameId} != $expectedGameId)"
            )
        }
        if (liveField == null || !liveField.isVisible || !liveField.isEnabled || liveField.bounds.isEmpty) {
            return PreparedStakeValidationResult(false, "Live stake field unavailable or disabled")
        }
        if (!boundsWithinTolerance(snap.fieldBounds, liveField.bounds, 16)) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(false, "Live stake field bounds moved since pre-edit")
        }
        if (snap.viewId.isNotBlank() && liveField.viewId.isNotBlank() && snap.viewId != liveField.viewId) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(false, "Live stake field viewId changed (${snap.viewId} -> ${liveField.viewId})")
        }
        val liveText = liveField.primaryText()
        val liveVal = AccessibilityController.parseNumericValue(liveText)
        if (liveVal == null || abs(liveVal - expectedValue) > tolerance) {
            lastVerifiedStake = null
            return PreparedStakeValidationResult(
                false,
                "Live stake field shows '$liveText', expected $expectedValue",
                liveReadBackText = liveText,
                liveReadBackValue = liveVal
            )
        }
        return PreparedStakeValidationResult(
            valid = true,
            reason = "Prepared stake v${snap.progressionVersion} verified and ready",
            snapshot = snap,
            liveReadBackText = liveText,
            liveReadBackValue = liveVal
        )
    }

    fun getRecentTouchAudits(): List<TouchAuditEvent> = synchronized(auditLock) {
        recentAuditEvents.toList()
    }

    private fun resolveCurrentScreen(allowFallbackScan: Boolean): ScreenMap? {
        return screenContextProvider?.invoke()
            ?: lastScreenContext
            ?: if (allowFallbackScan) runCatching { platform.scanScreen() }.getOrNull() else null
    }

    private fun recordAuditEvent(
        sourceFunction: String,
        actionType: TouchActionType,
        decision: TouchAuditDecision,
        reason: String,
        target: UiTarget?,
        tapX: Float?,
        tapY: Float?,
        screen: ScreenMap?
    ) {
        val (sessionGame, sessionActive) = sessionContextProvider?.invoke() ?: ("" to false)
        val resolvedGame = sessionGame.ifBlank { screen?.gameName.orEmpty() }
        val event = TouchAuditEvent(
            timestampMs = platform.currentTimeMs(),
            sourceFunction = sourceFunction,
            actionType = actionType,
            decision = decision,
            reason = reason,
            targetText = target?.text.orEmpty(),
            targetContentDescription = target?.contentDescription.orEmpty(),
            targetViewId = target?.viewId.orEmpty(),
            targetBounds = target?.bounds,
            tapX = tapX,
            tapY = tapY,
            packageName = screen?.packageName.orEmpty(),
            gameName = resolvedGame,
            sessionActive = sessionActive
        )
        synchronized(auditLock) {
            if (recentAuditEvents.size >= 100) {
                recentAuditEvents.removeFirst()
            }
            recentAuditEvents.addLast(event)
        }
        onTouchAudit?.invoke(event)
    }

    private fun rectContainsWithMargin(bounds: RectBounds, x: Float, y: Float, marginPx: Int = 6): Boolean {
        if (bounds.isEmpty) return false
        return x >= (bounds.left - marginPx) &&
            x <= (bounds.right + marginPx) &&
            y >= (bounds.top - marginPx) &&
            y <= (bounds.bottom + marginPx)
    }

    private fun protectedGameControlBounds(screen: ScreenMap?): List<RectBounds> {
        if (screen == null) return emptyList()
        return listOfNotNull(
            screen.betButton,
            screen.cancelButton,
            screen.cashOutButton,
            screen.stakeField,
            screen.stakeMinusButton,
            screen.stakePlusButton,
            screen.autoCashOutSwitchTarget,
            screen.autoCashOutTargetField
        ).map { it.bounds }.filter { !it.isEmpty }
    }

    private fun collectExitZones(screen: ScreenMap?): List<UiTarget> {
        if (screen == null) return emptyList()
        val vp = screen.viewportBounds
        val gameBounds = protectedGameControlBounds(screen)
        val combined = mutableListOf<UiTarget>()
        val seen = mutableSetOf<String>()
        fun addUnique(t: UiTarget) {
            if (t.bounds.isEmpty) return
            if (vp != null && vp.width >= 200 && vp.height >= 200) {
                val oversized = t.bounds.width > (vp.width * 0.22f) || t.bounds.height > (vp.height * 0.14f)
                if (oversized) return
            }
            if (gameBounds.any { it.overlaps(t.bounds) }) return
            val key = "${t.bounds.left},${t.bounds.top},${t.bounds.right},${t.bounds.bottom}"
            if (seen.add(key)) combined += t
        }
        screen.exitControlTargets.forEach(::addUnique)
        screen.clickableTargets
            .filter { AccessibilityController.isExitControlCandidate(it, vp) }
            .forEach(::addUnique)
        return combined
    }

    /**
     * Central pre-dispatch automated-click safety guard.
     * Blocks any automated click/tap/focus targeting X/close/exit/leave/quit/back controls,
     * clickable wrappers of exit controls, taps whose coordinates hit protected exit bounds,
     * or unverified coordinates landing in the BetPawa bottom-left exit danger zone.
     * Never blocks legitimate BET/CASHOUT/stake/auto-cashout taps due to noisy bounding-box overlap.
     */
    fun evaluateTouchSafety(
        actionType: TouchActionType,
        target: UiTarget?,
        tapX: Float,
        tapY: Float,
        explicitScreen: ScreenMap? = null
    ): TouchSafetyResult {
        if (actionType == TouchActionType.KEYBOARD_DISMISS_BACK) {
            return if (platform.hasImeWindow()) {
                TouchSafetyResult(true, "IME window visible for keyboard dismiss")
            } else {
                TouchSafetyResult(false, "Blocked GLOBAL_ACTION_BACK without active IME window")
            }
        }

        val cachedScreen = explicitScreen ?: resolveCurrentScreen(allowFallbackScan = false)
        val screen = cachedScreen ?: if (target == null || !AccessibilityController.isLegitimateGameActionLabel(target)) {
            resolveCurrentScreen(allowFallbackScan = true)
        } else {
            null
        }
        val protectedOverlays = protectedOverlayBoundsProvider()
        if (protectedOverlays.isNotEmpty() && tapX >= 0f && tapY >= 0f) {
            val hitsProtectedOverlay = protectedOverlays.any { overlay ->
                !overlay.isEmpty && rectContainsWithMargin(overlay, tapX, tapY, marginPx = 4)
            }
            if (hitsProtectedOverlay) {
                return TouchSafetyResult(
                    false,
                    "Blocked automated touch hitting protected overlay control at (${tapX.toInt()},${tapY.toInt()})"
                )
            }
        }
        val vp = screen?.viewportBounds

        val isExplicitAcoClearGlyph = actionType == TouchActionType.AUTO_CASHOUT_CONTROL &&
            target != null &&
            (target.nodeId == "ocr_aco_clear_btn" ||
                target.nodeId == "ocr_aco_clear" ||
                target.nodeId == "ocr_inline_clear_glyph" ||
                target.viewId == "ocr_aco_clear" ||
                (screen?.autoCashOutClearButton != null && target.nodeId == screen.autoCashOutClearButton.nodeId)) &&
            (screen?.autoCashOutTargetField == null ||
                (target.bounds.left >= screen.autoCashOutTargetField.bounds.left &&
                    kotlin.math.abs(target.bounds.centerY - screen.autoCashOutTargetField.bounds.centerY) <=
                    maxOf(screen.autoCashOutTargetField.bounds.height, 24) * 2))

        if (target != null && !isExplicitAcoClearGlyph && AccessibilityController.isExitControlCandidate(target, vp)) {
            val label = target.primaryText().ifBlank { target.viewId }.ifBlank { "exit_control" }
            return TouchSafetyResult(false, "Blocked automated touch on exit control '$label'")
        }

        val exitZones = collectExitZones(screen)
        val isInGameActionType = actionType == TouchActionType.BET_TAP ||
            actionType == TouchActionType.CASHOUT_TAP ||
            actionType == TouchActionType.FIELD_FOCUS_TAP ||
            actionType == TouchActionType.AUTO_CASHOUT_CONTROL
        if (isInGameActionType && target != null &&
            target.nodeId != screen?.autoCashOutTargetField?.nodeId &&
            target.nodeId != screen?.stakeField?.nodeId
        ) {
            val idLower = target.viewId.lowercase()
            val isHistoryId = idLower.contains("history") || idLower.contains("ribbon") || idLower.contains("payout_list")
            val isUpperMultiplierChip = vp != null && vp.height >= 200 &&
                !target.bounds.isEmpty &&
                target.bounds.centerY <= vp.top + vp.height * 0.35f &&
                com.example.service.ocr.OcrNumberParser.parseMultiplierLabel(target.primaryText()) != null &&
                !AccessibilityController.isLegitimateGameActionLabel(target)
            if (isHistoryId || isUpperMultiplierChip) {
                val chipLabel = target.primaryText().ifBlank { target.viewId }.ifBlank { "history_multiplier" }
                return TouchSafetyResult(false, "Blocked automated touch on history multiplier chip '$chipLabel'")
            }
        }
        val matchesKnownGameControl = target != null && (isExplicitAcoClearGlyph || (screen != null && (
            (target.nodeId.isNotBlank() && (
                target.nodeId == screen.betButton?.nodeId ||
                    target.nodeId == screen.cancelButton?.nodeId ||
                    target.nodeId == screen.cashOutButton?.nodeId ||
                    target.nodeId == screen.stakeField?.nodeId ||
                    target.nodeId == screen.autoCashOutSwitchTarget?.nodeId ||
                    target.nodeId == screen.autoCashOutTargetField?.nodeId ||
                    target.nodeId == screen.autoCashOutClearButton?.nodeId ||
                    target.nodeId == screen.autoTabButton?.nodeId
                )) ||
                target.viewId.startsWith("calibrated")
            )))
        val isVerifiedInGameAction = isInGameActionType && (
            target == null ||
                target.isEditable ||
                AccessibilityController.isLegitimateGameActionLabel(target) ||
                matchesKnownGameControl
            )

        for (zone in exitZones) {
            val pointHitsZone = rectContainsWithMargin(zone.bounds, tapX, tapY, marginPx = 6)
            val boundsOverlapZone = target != null && !target.bounds.isEmpty && target.bounds.overlaps(zone.bounds)
            val block = if (isVerifiedInGameAction) {
                pointHitsZone
            } else {
                pointHitsZone || boundsOverlapZone
            }
            if (block) {
                val zoneLabel = zone.primaryText().ifBlank { zone.viewId }.ifBlank { "exit_control" }
                return TouchSafetyResult(
                    false,
                    "Blocked automated touch overlapping protected exit zone '$zoneLabel' at ${zone.bounds}"
                )
            }
        }

        // Reject uncertain or coordinate-only targets landing inside the compact bottom-left game-exit corner
        val isVerifiedControl = target != null &&
            target.nodeId.isNotBlank() &&
            !target.viewId.startsWith("calibrated") &&
            (target.isEditable || AccessibilityController.isLegitimateGameActionLabel(target) || matchesKnownGameControl)
        if (!isVerifiedControl && vp != null && vp.width >= 200 && vp.height >= 200) {
            val inBottomLeftExitCorner = tapX <= vp.left + vp.width * 0.16f &&
                tapY >= vp.top + vp.height * 0.84f
            if (inBottomLeftExitCorner) {
                return TouchSafetyResult(
                    false,
                    "Blocked uncertain touch in bottom-left game-exit corner (${tapX.toInt()},${tapY.toInt()})"
                )
            }
        }

        return TouchSafetyResult(true, "Verified non-exit target")
    }

    fun clearDebounceGroup(group: String = "bet") {
        synchronized(tapLock) {
            lastTapByGroup.remove(group)
        }
    }

    /** Detects a Bet button & paired stake box underneath the dragged BET hand. */
    suspend fun detectBetTargetAt(handBounds: RectBounds): DetectedHandTarget? =
        withContext(Dispatchers.Default) {
            platform.detectBetTargetAt(handBounds)
        }

    /** Detects a Cash Out button underneath the dragged CASHOUT hand. */
    suspend fun detectCashOutTargetAt(handBounds: RectBounds): DetectedCashOutTarget? =
        withContext(Dispatchers.Default) {
            platform.detectCashOutTargetAt(handBounds)
        }

    /** Checks whether an external interactive app/browser window exists at [bounds]. */
    suspend fun hasExternalWindowAt(bounds: RectBounds): Boolean =
        withContext(Dispatchers.Default) {
            platform.hasExternalWindowAt(bounds)
        }

    fun hasImeWindow(): Boolean = isImeVisibleAndTrack()

    private fun isImeVisibleAndTrack(): Boolean {
        val visible = platform.hasImeWindow()
        if (!visible) {
            imeClosedSinceLastBack = true
        }
        return visible
    }

    /** Guarded keyboard-close helper: dispatches GLOBAL_ACTION_BACK ONLY when an IME window is visible and not already closing. */
    fun performGlobalBack(sourceFunction: String = "AutoTouchDriver.performGlobalBack"): ClickResult {
        val screen = resolveCurrentScreen(allowFallbackScan = false)
        val imeVisible = isImeVisibleAndTrack()
        val nowMs = platform.currentTimeMs()
        if (imeVisible && !imeClosedSinceLastBack && (nowMs - lastImeDismissBackAtMs) in 0L until IME_DISMISS_BACK_COOLDOWN_MS) {
            val cooldownReason = "Keyboard dismiss already dispatched; waiting for IME close animation"
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
                decision = TouchAuditDecision.REJECTED_EXIT_GUARD,
                reason = cooldownReason,
                target = null,
                tapX = null,
                tapY = null,
                screen = screen
            )
            return ClickResult(ClickOutcome.REFUSED_DISABLED, cooldownReason)
        }
        val safety = evaluateTouchSafety(TouchActionType.KEYBOARD_DISMISS_BACK, null, -1f, -1f, screen)
        if (!safety.allowed) {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
                decision = TouchAuditDecision.REJECTED_EXIT_GUARD,
                reason = safety.reason,
                target = null,
                tapX = null,
                tapY = null,
                screen = screen
            )
            return ClickResult(ClickOutcome.REFUSED_DISABLED, safety.reason)
        }
        recordAuditEvent(
            sourceFunction = sourceFunction,
            actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
            decision = TouchAuditDecision.ACCEPTED,
            reason = safety.reason,
            target = null,
            tapX = null,
            tapY = null,
            screen = screen
        )
        val ok = platform.performGlobalBack()
        if (ok) {
            lastImeDismissBackAtMs = platform.currentTimeMs()
            imeClosedSinceLastBack = !platform.hasImeWindow()
        }
        recordAuditEvent(
            sourceFunction = sourceFunction,
            actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
            decision = if (ok) TouchAuditDecision.DISPATCHED else TouchAuditDecision.FAILED,
            reason = if (ok) "Dismissed IME via GLOBAL_ACTION_BACK" else "GLOBAL_ACTION_BACK failed",
            target = null,
            tapX = null,
            tapY = null,
            screen = screen
        )
        return if (ok) {
            ClickResult(ClickOutcome.CLICKED_NODE, "Dismissed IME via GLOBAL_ACTION_BACK")
        } else {
            ClickResult(ClickOutcome.FAILED, "GLOBAL_ACTION_BACK returned false")
        }
    }

    /**
     * Audited global back navigation used solely by GameSessionRecoveryManager reconnection.
     * This is an explicitly authorized navigation action, never keyboard cleanup: it refuses to run
     * while a keyboard dismissal is in progress or while an IME window is visible (closing the keyboard
     * is not navigation), and it refuses duplicates/stale-evidence repeats.
     */
    fun performRecoveryBack(
        sourceFunction: String = "AutoTouchDriver.performRecoveryBack",
        attemptId: String = "",
        screenIdentity: String = "",
        freshEvidenceAtMs: Long = 0L
    ): ClickResult {
        val screen = resolveCurrentScreen(allowFallbackScan = false)
        val identity = screenIdentity.ifBlank {
            "${screen?.packageName.orEmpty()}:${screen?.gameName.orEmpty()}"
        }
        fun reject(reason: String): ClickResult {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = TouchActionType.RECOVERY_NAV_TAP,
                decision = TouchAuditDecision.REJECTED_EXIT_GUARD,
                reason = "blocked attemptId=${attemptId.ifBlank { "-" }} screen=$identity: $reason",
                target = null,
                tapX = null,
                tapY = null,
                screen = screen
            )
            return ClickResult(ClickOutcome.REFUSED_DISABLED, reason)
        }
        if (isKeyboardDismissalInProgress()) {
            return reject("keyboard dismissal in progress (owner=${keyboardDismissOwner ?: "unknown"})")
        }
        if (platform.hasImeWindow()) {
            return reject("IME window visible — keyboard cleanup must handle this, not recovery navigation")
        }
        if (attemptId.isNotBlank() && attemptId == lastRecoveryBackAttemptId) {
            return reject("duplicate recovery Back attempt")
        }
        val nowMs = platform.currentTimeMs()
        if (freshEvidenceAtMs > 0L && lastRecoveryBackEvidenceMs > 0L &&
            freshEvidenceAtMs <= lastRecoveryBackEvidenceMs
        ) {
            return reject(
                "no fresh screen evidence after previous recovery Back (evidenceAt=$freshEvidenceAtMs lastEvidenceAt=$lastRecoveryBackEvidenceMs)"
            )
        }
        recordAuditEvent(
            sourceFunction = sourceFunction,
            actionType = TouchActionType.RECOVERY_NAV_TAP,
            decision = TouchAuditDecision.ACCEPTED,
            reason = "Navigate back during automatic game reconnection attemptId=${attemptId.ifBlank { "-" }} screen=$identity evidenceAt=$freshEvidenceAtMs",
            target = null,
            tapX = null,
            tapY = null,
            screen = screen
        )
        val ok = platform.performGlobalBack()
        if (ok) {
            lastRecoveryBackAttemptId = attemptId
            lastRecoveryBackAtMs = nowMs
            lastRecoveryBackEvidenceMs = freshEvidenceAtMs
        }
        recordAuditEvent(
            sourceFunction = sourceFunction,
            actionType = TouchActionType.RECOVERY_NAV_TAP,
            decision = if (ok) TouchAuditDecision.DISPATCHED else TouchAuditDecision.FAILED,
            reason = (if (ok) "Recovery GLOBAL_ACTION_BACK dispatched" else "Recovery GLOBAL_ACTION_BACK failed") +
                " attemptId=${attemptId.ifBlank { "-" }} screen=$identity — fresh screen evidence required before another Back",
            target = null,
            tapX = null,
            tapY = null,
            screen = screen
        )
        return if (ok) {
            ClickResult(ClickOutcome.CLICKED_NODE, "Recovery GLOBAL_ACTION_BACK dispatched")
        } else {
            ClickResult(ClickOutcome.FAILED, "Recovery GLOBAL_ACTION_BACK returned false")
        }
    }

    /** Automatic game URL relaunching is disabled; only passive monitoring and session persistence remain. */
    suspend fun openSavedGameUrl(url: String, packageName: String): Boolean = false

    /** Returns visible interactive targets from the foreground screen for safe game reopening. */
    suspend fun findVisibleClickableTargets(): List<UiTarget> =
        platform.findVisibleClickableTargets()

    /** Performs a real screen tap gesture directly at ([x], [y]) passing through overlays. */
    suspend fun tapCoordinates(
        x: Float,
        y: Float,
        allowDebounceSkip: Boolean = true,
        debounceMs: Long = 220L,
        debounceGroup: String = "default",
        sourceFunction: String = "AutoTouchDriver.tapCoordinates",
        actionType: TouchActionType = TouchActionType.DIRECT_COORDINATE_TAP,
        targetHint: UiTarget? = null
    ): ClickResult {
        val screen = resolveCurrentScreen(allowFallbackScan = true)
        val safety = evaluateTouchSafety(actionType, targetHint, x, y, screen)
        if (!safety.allowed) {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = actionType,
                decision = TouchAuditDecision.REJECTED_EXIT_GUARD,
                reason = safety.reason,
                target = targetHint,
                tapX = x,
                tapY = y,
                screen = screen
            )
            return ClickResult(ClickOutcome.REFUSED_DISABLED, safety.reason)
        }

        val now = platform.currentTimeMs()
        val prevTap = synchronized(tapLock) { lastTapByGroup[debounceGroup] }
        if (allowDebounceSkip &&
            prevTap != null &&
            abs(x - prevTap.x) <= 3f &&
            abs(y - prevTap.y) <= 3f &&
            (now - prevTap.timeMs) < debounceMs
        ) {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = actionType,
                decision = TouchAuditDecision.SKIPPED_DEBOUNCE,
                reason = "Skipped duplicate same-coordinate tap",
                target = targetHint,
                tapX = x,
                tapY = y,
                screen = screen
            )
            return ClickResult(ClickOutcome.SKIPPED_DEBOUNCE, "Skipped duplicate same-coordinate tap")
        }

        recordAuditEvent(
            sourceFunction = sourceFunction,
            actionType = actionType,
            decision = TouchAuditDecision.ACCEPTED,
            reason = safety.reason,
            target = targetHint,
            tapX = x,
            tapY = y,
            screen = screen
        )
        val gestureDurationMs = if (actionType == TouchActionType.BET_TAP) 50L else 75L
        val tapStatus = gestureMutex.let { m ->
            m.lock()
            try {
                platform.dispatchTapGestureDetailed(x, y, gestureDurationMs)
            } finally {
                m.unlock()
            }
        }
        return when (tapStatus) {
            GestureDispatchStatus.COMPLETED -> {
                recordTap(x, y, platform.currentTimeMs(), debounceGroup)
                recordAuditEvent(
                    sourceFunction = sourceFunction,
                    actionType = actionType,
                    decision = TouchAuditDecision.DISPATCHED,
                    reason = "Tapped coordinates (${x.toInt()},${y.toInt()})",
                    target = targetHint,
                    tapX = x,
                    tapY = y,
                    screen = screen
                )
                ClickResult(ClickOutcome.TAPPED_GESTURE, "Tapped coordinates (${x.toInt()},${y.toInt()})")
            }
            GestureDispatchStatus.UNCERTAIN_TIMEOUT -> {
                recordTap(x, y, platform.currentTimeMs(), debounceGroup)
                recordAuditEvent(
                    sourceFunction = sourceFunction,
                    actionType = actionType,
                    decision = TouchAuditDecision.FAILED,
                    reason = "Gesture callback timed out at (${x.toInt()},${y.toInt()}) — uncertain",
                    target = targetHint,
                    tapX = x,
                    tapY = y,
                    screen = screen
                )
                ClickResult(ClickOutcome.UNCERTAIN_TIMEOUT, "Gesture callback timed out at (${x.toInt()},${y.toInt()}) — uncertain")
            }
            GestureDispatchStatus.CANCELLED -> {
                recordAuditEvent(
                    sourceFunction = sourceFunction,
                    actionType = actionType,
                    decision = TouchAuditDecision.FAILED,
                    reason = "Gesture tap cancelled at (${x.toInt()},${y.toInt()})",
                    target = targetHint,
                    tapX = x,
                    tapY = y,
                    screen = screen
                )
                ClickResult(ClickOutcome.FAILED, "Gesture tap cancelled at (${x.toInt()},${y.toInt()})")
            }
        }
    }

    /** Section 2.1: Wait up to timeoutMs (default 3000ms) polling every 250ms. */
    suspend fun waitForNode(
        query: String,
        editableOnly: Boolean = false,
        timeoutMs: Long = 3000L,
        pollMs: Long = 250L
    ): UiTarget? {
        val deadline = platform.currentTimeMs() + timeoutMs
        while (true) {
            platform.findNode(query, editableOnly)?.let { return it }
            if (platform.currentTimeMs() >= deadline) return null
            delay(pollMs)
        }
    }

    /**
     * Section 2.2:
     * - Refuse ONLY when disabled (isEnabled=false) or not visible.
     * - NEVER refuse because isClickable=false.
     * - On real Android (preferRealTouchGesture = true): dispatch real touch gesture first
     *   through pass-through overlays so WebView/Chrome/Canvas buttons receive real clicks,
     *   falling back to ACTION_CLICK if gesture dispatch is rejected.
     * - Same-coordinate debounce skips duplicate tap as SKIPPED_DEBOUNCE, never FAILED.
     */
    suspend fun clickTarget(
        target: UiTarget,
        allowDebounceSkip: Boolean = true,
        debounceMs: Long = 220L,
        debounceGroup: String = "default",
        sourceFunction: String = "AutoTouchDriver.clickTarget",
        actionType: TouchActionType = TouchActionType.NODE_CLICK,
        knownScreen: ScreenMap? = null
    ): ClickResult {
        val screen = knownScreen ?: resolveCurrentScreen(allowFallbackScan = false)
        if (!target.isVisible) {
            recordAuditEvent(sourceFunction, actionType, TouchAuditDecision.FAILED, "Target not visible", target, null, null, screen)
            return ClickResult(ClickOutcome.REFUSED_DISABLED, "Target not visible")
        }
        if (!target.isEnabled) {
            recordAuditEvent(sourceFunction, actionType, TouchAuditDecision.FAILED, "Target disabled", target, null, null, screen)
            return ClickResult(ClickOutcome.REFUSED_DISABLED, "Target disabled")
        }
        if (target.bounds.isEmpty) {
            recordAuditEvent(sourceFunction, actionType, TouchAuditDecision.FAILED, "Target has empty bounds", target, null, null, screen)
            return ClickResult(ClickOutcome.FAILED, "Target has empty bounds")
        }

        val cx = target.bounds.centerX
        val cy = target.bounds.centerY
        val activeScreen = knownScreen ?: resolveCurrentScreen(allowFallbackScan = true)
        val safety = evaluateTouchSafety(actionType, target, cx, cy, activeScreen)
        if (!safety.allowed) {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = actionType,
                decision = TouchAuditDecision.REJECTED_EXIT_GUARD,
                reason = safety.reason,
                target = target,
                tapX = cx,
                tapY = cy,
                screen = activeScreen
            )
            return ClickResult(ClickOutcome.REFUSED_DISABLED, safety.reason)
        }

        val now = platform.currentTimeMs()
        val prevTap = synchronized(tapLock) { lastTapByGroup[debounceGroup] }

        if (allowDebounceSkip &&
            prevTap != null &&
            abs(cx - prevTap.x) <= 3f &&
            abs(cy - prevTap.y) <= 3f &&
            (now - prevTap.timeMs) < debounceMs
        ) {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = actionType,
                decision = TouchAuditDecision.SKIPPED_DEBOUNCE,
                reason = "Skipped duplicate same-coordinate tap",
                target = target,
                tapX = cx,
                tapY = cy,
                screen = activeScreen
            )
            return ClickResult(ClickOutcome.SKIPPED_DEBOUNCE, "Skipped duplicate same-coordinate tap")
        }

        recordAuditEvent(
            sourceFunction = sourceFunction,
            actionType = actionType,
            decision = TouchAuditDecision.ACCEPTED,
            reason = safety.reason,
            target = target,
            tapX = cx,
            tapY = cy,
            screen = activeScreen
        )

        val gestureDurationMs = if (actionType == TouchActionType.BET_TAP) 50L else 75L
        if (platform.preferRealTouchGesture) {
            gestureMutex.lock()
            val tapStatus = try {
                platform.dispatchTapGestureDetailed(cx, cy, gestureDurationMs)
            } finally {
                gestureMutex.unlock()
            }
            when (tapStatus) {
                GestureDispatchStatus.COMPLETED -> {
                    recordTap(cx, cy, platform.currentTimeMs(), debounceGroup)
                    recordAuditEvent(
                        sourceFunction, actionType, TouchAuditDecision.DISPATCHED,
                        "Tapped center via real touch (${cx.toInt()},${cy.toInt()})",
                        target, cx, cy, activeScreen
                    )
                    return ClickResult(ClickOutcome.TAPPED_GESTURE, "Tapped center via real touch (${cx.toInt()},${cy.toInt()})")
                }
                GestureDispatchStatus.UNCERTAIN_TIMEOUT -> {
                    // Gesture was accepted by Android; do NOT fall back to performNodeClick to avoid double-clicking.
                    recordTap(cx, cy, platform.currentTimeMs(), debounceGroup)
                    recordAuditEvent(
                        sourceFunction, actionType, TouchAuditDecision.FAILED,
                        "Gesture callback timed out (${cx.toInt()},${cy.toInt()}) — treating tap as uncertain",
                        target, cx, cy, activeScreen
                    )
                    return ClickResult(ClickOutcome.UNCERTAIN_TIMEOUT, "Gesture callback timed out — treating tap as uncertain")
                }
                GestureDispatchStatus.CANCELLED -> {
                    if (target.nodeId.isNotBlank() && platform.performNodeClick(target.nodeId)) {
                        recordTap(cx, cy, platform.currentTimeMs(), debounceGroup)
                        recordAuditEvent(
                            sourceFunction, actionType, TouchAuditDecision.DISPATCHED,
                            "Clicked node fallback",
                            target, cx, cy, activeScreen
                        )
                        return ClickResult(ClickOutcome.CLICKED_NODE, "Clicked node fallback")
                    }
                    recordAuditEvent(sourceFunction, actionType, TouchAuditDecision.FAILED, "Gesture tap cancelled", target, cx, cy, activeScreen)
                    return ClickResult(ClickOutcome.FAILED, "Gesture tap cancelled")
                }
            }
        }

        if (target.nodeId.isNotBlank() && platform.performNodeClick(target.nodeId)) {
            recordTap(cx, cy, now, debounceGroup)
            recordAuditEvent(sourceFunction, actionType, TouchAuditDecision.DISPATCHED, "Clicked node", target, cx, cy, activeScreen)
            return ClickResult(ClickOutcome.CLICKED_NODE, "Clicked node")
        }

        gestureMutex.lock()
        val tapStatus = try {
            platform.dispatchTapGestureDetailed(cx, cy, 50L)
        } finally {
            gestureMutex.unlock()
        }
        return when (tapStatus) {
            GestureDispatchStatus.COMPLETED -> {
                recordTap(cx, cy, platform.currentTimeMs(), debounceGroup)
                recordAuditEvent(
                    sourceFunction, actionType, TouchAuditDecision.DISPATCHED,
                    "Tapped center via gesture (${cx.toInt()},${cy.toInt()})",
                    target, cx, cy, activeScreen
                )
                ClickResult(ClickOutcome.TAPPED_GESTURE, "Tapped center via gesture (${cx.toInt()},${cy.toInt()})")
            }
            GestureDispatchStatus.UNCERTAIN_TIMEOUT -> {
                recordTap(cx, cy, platform.currentTimeMs(), debounceGroup)
                recordAuditEvent(
                    sourceFunction, actionType, TouchAuditDecision.FAILED,
                    "Gesture callback timed out (${cx.toInt()},${cy.toInt()}) — treating tap as uncertain",
                    target, cx, cy, activeScreen
                )
                ClickResult(ClickOutcome.UNCERTAIN_TIMEOUT, "Gesture callback timed out — treating tap as uncertain")
            }
            GestureDispatchStatus.CANCELLED -> {
                recordAuditEvent(sourceFunction, actionType, TouchAuditDecision.FAILED, "Gesture tap cancelled", target, cx, cy, activeScreen)
                ClickResult(ClickOutcome.FAILED, "Gesture tap cancelled")
            }
        }
    }

    /**
     * Executes a click on a verified visible, enabled, and clickable Cash Out control
     * through the same shared AutoTouchDriver touch/node infrastructure.
     * Never falls back to blind screen coordinates when a clickable target is missing.
     */
    suspend fun clickCashOutTarget(
        target: UiTarget,
        sourceFunction: String = "AutoTouchDriver.clickCashOutTarget"
    ): ClickResult {
        val screen = resolveCurrentScreen(allowFallbackScan = false)
        if (!target.isVisible) {
            recordAuditEvent(sourceFunction, TouchActionType.CASHOUT_TAP, TouchAuditDecision.FAILED, "Cash Out target not visible", target, null, null, screen)
            return ClickResult(ClickOutcome.REFUSED_DISABLED, "Cash Out target not visible")
        }
        if (!target.isEnabled) {
            recordAuditEvent(sourceFunction, TouchActionType.CASHOUT_TAP, TouchAuditDecision.FAILED, "Cash Out target disabled", target, null, null, screen)
            return ClickResult(ClickOutcome.REFUSED_DISABLED, "Cash Out target disabled")
        }
        if (target.bounds.isEmpty) {
            recordAuditEvent(sourceFunction, TouchActionType.CASHOUT_TAP, TouchAuditDecision.FAILED, "Cash Out target has empty bounds", target, null, null, screen)
            return ClickResult(ClickOutcome.FAILED, "Cash Out target has empty bounds")
        }
        if (!target.isClickable && !target.className.contains("Button", ignoreCase = true) && !target.nodeId.startsWith("ocr_")) {
            recordAuditEvent(sourceFunction, TouchActionType.CASHOUT_TAP, TouchAuditDecision.FAILED, "Cash Out target is not clickable", target, null, null, screen)
            return ClickResult(ClickOutcome.REFUSED_DISABLED, "Cash Out target is not clickable")
        }
        return clickTarget(
            target = target,
            allowDebounceSkip = false,
            debounceGroup = "cashout",
            sourceFunction = sourceFunction,
            actionType = TouchActionType.CASHOUT_TAP
        )
    }

    /**
     * Executes Cash Out via a verified accessibility Cash Out control when exposed, or falls back
     * to the calibrated CASHOUT hand screen coordinates for Canvas/WebView games.
     */
    suspend fun clickCalibratedCashOut(
        target: UiTarget?,
        fallbackBounds: RectBounds?,
        sourceFunction: String = "AutoTouchDriver.clickCalibratedCashOut"
    ): ClickResult {
        if (target != null) {
            return clickCashOutTarget(target, sourceFunction = sourceFunction)
        }
        if (fallbackBounds != null && !fallbackBounds.isEmpty) {
            val syntheticCashOutHint = UiTarget(
                nodeId = "",
                viewId = "calibrated_cashout_target",
                bounds = fallbackBounds,
                text = "Cash Out",
                contentDescription = "Calibrated Cash Out coordinate",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
            return tapCoordinates(
                x = fallbackBounds.centerX,
                y = fallbackBounds.centerY,
                allowDebounceSkip = false,
                debounceGroup = "cashout",
                sourceFunction = sourceFunction,
                actionType = TouchActionType.CASHOUT_TAP,
                targetHint = syntheticCashOutHint
            )
        }
        return ClickResult(ClickOutcome.FAILED, "No Cash Out button or calibrated Cash Out target")
    }

    /**
     * Section 2.3 (a–e):
     * a. Click the field so the page focuses it, wait 200ms.
     * b. Take FOCUS_INPUT. Use only if its bounds overlap the target field bounds;
     *    otherwise stop with "wrong field focused".
     * c. ACTION_SET_TEXT with full new text. Do NOT clear first. Never paste.
     * d. Poll read-back up to 5 times, 100ms apart. Accept when |value - expected| <= tolerance.
     * e. If still wrong after 600ms: one retry of a–d. Then stop with "stake could not be set (field shows X)".
     */
    private fun isFocusMatchingField(
        focused: UiTarget?,
        fieldBounds: RectBounds,
        referenceBounds: RectBounds,
        imeVisibleNow: Boolean
    ): Boolean {
        if (focused == null) return false
        val horizOverlap = (minOf(focused.bounds.right, referenceBounds.right) -
            maxOf(focused.bounds.left, referenceBounds.left)).coerceAtLeast(0)
        return focused.bounds.overlaps(fieldBounds) ||
            focused.bounds.overlaps(referenceBounds) || (
            focused.isEditable &&
                !focused.viewId.lowercase().contains("cash") &&
                !focused.viewId.lowercase().contains("auto") &&
                horizOverlap >= minOf(referenceBounds.width, focused.bounds.width) / 2 &&
                (abs(focused.bounds.centerY - referenceBounds.centerY) <= 450f ||
                    (imeVisibleNow && focused.bounds.bottom <= fieldBounds.bottom + 80))
            )
    }

    /**
     * Single serialized screen stake-field synchronization helper used by BOTH proactive pre-edit
     * and BetSequence so two systems can never compete to edit the stake input.
     */
    suspend fun synchronizeStakeField(
        sourceFunction: String,
        fieldTarget: UiTarget,
        expectedValue: Double,
        formattedStake: String,
        tolerance: Double = 0.05,
        preferredBetPanelBounds: RectBounds? = null,
        fastOnly: Boolean = false,
        allowAlreadySyncedWithImeOpen: Boolean = false,
        forceWriteAndVerify: Boolean = false,
        shouldYield: () -> Boolean = { false },
        progressionVersion: Long = -1L,
        gameId: String = "",
        packageName: String = "",
        sessionGeneration: Long = 0L
    ): StakeSyncResult {
        if (shouldYield()) {
            invalidateVerifiedStakeCache()
            return StakeSyncResult(
                success = false,
                alreadySynced = false,
                readBackText = fieldTarget.primaryText(),
                readBackValue = AccessibilityController.parseNumericValue(fieldTarget.primaryText()),
                errorReason = "Yielded to priority bet execution",
                usedTouchTap = false,
                yieldedToPriority = true
            )
        }
        fieldSyncMutex.lock()
        try {
            if (shouldYield()) {
                invalidateVerifiedStakeCache()
                return StakeSyncResult(
                    success = false,
                    alreadySynced = false,
                    readBackText = fieldTarget.primaryText(),
                    readBackValue = AccessibilityController.parseNumericValue(fieldTarget.primaryText()),
                    errorReason = "Yielded to priority bet execution",
                    usedTouchTap = false,
                    yieldedToPriority = true
                )
            }
            val syncStartMs = System.currentTimeMillis()
            val actualFieldText = fieldTarget.text.ifBlank { fieldTarget.contentDescription }
            val currentVal = AccessibilityController.parseNumericValue(actualFieldText)
            val valueMatches = currentVal != null && abs(currentVal - expectedValue) <= tolerance
            if (valueMatches) {
                val liveRefreshed = if ((allowAlreadySyncedWithImeOpen || !hasImeWindow()) &&
                    fieldTarget.nodeId.isNotBlank() &&
                    !fieldTarget.nodeId.startsWith("ocr_")
                ) {
                    platform.refreshNode(fieldTarget.nodeId, fieldTarget.bounds, fieldTarget.viewId.takeIf { it.isNotBlank() })
                } else null
                val liveText = liveRefreshed?.primaryText()?.takeIf { it.isNotBlank() } ?: actualFieldText
                val liveVal = AccessibilityController.parseNumericValue(liveText) ?: currentVal
                if (liveVal != null && abs(liveVal - expectedValue) <= tolerance) {
                    recordVerifiedPreparedStake(
                        value = liveVal,
                        text = liveText,
                        formattedStake = formattedStake,
                        fieldTarget = liveRefreshed ?: fieldTarget,
                        progressionVersion = progressionVersion,
                        gameId = gameId,
                        packageName = packageName,
                        sessionGeneration = sessionGeneration
                    )
                    val elapsedMs = System.currentTimeMillis() - syncStartMs
                    if (elapsedMs > 50L) {
                        android.util.Log.d("BetManagerTiming", "synchronizeStakeField reused '$liveText' in ${elapsedMs}ms ($sourceFunction)")
                    }
                    return StakeSyncResult(
                        success = true,
                        alreadySynced = true,
                        readBackText = liveText,
                        readBackValue = liveVal,
                        usedTouchTap = false
                    )
                }
            }
            val entry = setVerifiedNumericField(
                fieldBounds = fieldTarget.bounds,
                initialTarget = fieldTarget,
                expectedValue = expectedValue,
                formattedText = formattedStake,
                tolerance = tolerance,
                fieldLabel = "stake",
                preferredBetPanelBounds = preferredBetPanelBounds,
                fastOnly = fastOnly,
                sourceFunction = sourceFunction,
                shouldYield = shouldYield
            )
            val elapsedMs = System.currentTimeMillis() - syncStartMs
            if (elapsedMs > 50L) {
                android.util.Log.d(
                    "BetManagerTiming",
                    "synchronizeStakeField wrote '$formattedStake' success=${entry.success} usedTouch=${entry.usedTouchTap} in ${elapsedMs}ms ($sourceFunction)"
                )
            }
            val yielded = !entry.success && entry.errorReason?.contains("Yielded", ignoreCase = true) == true
            if (entry.success && entry.readBackValue != null && !yielded && !shouldYield()) {
                recordVerifiedPreparedStake(
                    value = entry.readBackValue,
                    text = entry.readBackText,
                    formattedStake = formattedStake,
                    fieldTarget = fieldTarget,
                    progressionVersion = progressionVersion,
                    gameId = gameId,
                    packageName = packageName,
                    sessionGeneration = sessionGeneration
                )
            } else {
                lastVerifiedStake = null
            }
            return StakeSyncResult(
                success = entry.success && !yielded,
                alreadySynced = false,
                readBackText = entry.readBackText,
                readBackValue = entry.readBackValue,
                errorReason = entry.errorReason,
                usedTouchTap = entry.usedTouchTap,
                yieldedToPriority = yielded
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            invalidateVerifiedStakeCache()
            throw e
        } finally {
            fieldSyncMutex.unlock()
        }
    }

    /**
     * Immediate pre-tap verification without triggering an extra slow layout-settle scan when
     * no keyboard was opened. When [requireLiveReadBack] is true, always reads and parses the live
     * displayed stake node (never trusting cached pre-edit or prior sync text).
     */
    fun verifyStakeImmediatelyBeforeTap(
        fieldTarget: UiTarget,
        expectedValue: Double,
        tolerance: Double,
        syncResult: StakeSyncResult,
        preferredBetPanelBounds: RectBounds? = null,
        maxCacheAgeMs: Long = 1500L,
        requireLiveReadBack: Boolean = false,
        knownLiveField: UiTarget? = null
    ): PreTapStakeVerification {
        val now = platform.currentTimeMs()
        val syncVal = syncResult.readBackValue ?: AccessibilityController.parseNumericValue(syncResult.readBackText)
        val existingSnap = lastVerifiedStake
        if (knownLiveField != null) {
            val knownText = knownLiveField.primaryText()
            val knownVal = AccessibilityController.parseNumericValue(knownText)
            if (knownText.isNotBlank() && (knownVal == null || abs(knownVal - expectedValue) > tolerance)) {
                lastVerifiedStake = null
                return PreTapStakeVerification(
                    verified = false,
                    readBackText = knownText,
                    readBackValue = knownVal,
                    verifiedAtMs = now,
                    usedCachedReadBack = false,
                    reason = "Stake mismatch before tap (field shows '$knownText')"
                )
            }
        }
        val refreshedNode = if (fieldTarget.nodeId.isNotBlank()) {
            platform.refreshNode(
                nodeId = fieldTarget.nodeId,
                expectedBounds = fieldTarget.bounds,
                preferredViewId = fieldTarget.viewId.takeIf { it.isNotBlank() }
            )
        } else {
            null
        }
        if (refreshedNode != null && refreshedNode.primaryText().isNotBlank()) {
            val refreshedText = refreshedNode.primaryText()
            val refreshedVal = AccessibilityController.parseNumericValue(refreshedText)
            val ok = refreshedVal != null && abs(refreshedVal - expectedValue) <= tolerance
            if (ok) {
                lastVerifiedStake = VerifiedStakeSnapshot(
                    value = refreshedVal!!,
                    text = refreshedText,
                    formattedStake = existingSnap?.formattedStake ?: refreshedText,
                    verifiedAtMs = now,
                    fieldBounds = refreshedNode.bounds,
                    nodeId = refreshedNode.nodeId.ifBlank { fieldTarget.nodeId },
                    viewId = refreshedNode.viewId.ifBlank { existingSnap?.viewId ?: fieldTarget.viewId },
                    progressionVersion = existingSnap?.progressionVersion ?: -1L,
                    gameId = existingSnap?.gameId.orEmpty(),
                    packageName = existingSnap?.packageName.orEmpty(),
                    sessionGeneration = existingSnap?.sessionGeneration ?: 0L,
                    preparationGeneration = existingSnap?.preparationGeneration ?: 0L,
                    verified = true
                )
                return PreTapStakeVerification(
                    verified = true,
                    readBackText = refreshedText,
                    readBackValue = refreshedVal,
                    verifiedAtMs = now,
                    usedCachedReadBack = false
                )
            }
            if (requireLiveReadBack || !syncResult.success || syncVal == null || abs(syncVal - expectedValue) > tolerance) {
                lastVerifiedStake = null
                return PreTapStakeVerification(
                    verified = false,
                    readBackText = refreshedText,
                    readBackValue = refreshedVal,
                    verifiedAtMs = now,
                    usedCachedReadBack = false,
                    reason = "Stake mismatch before tap (refreshed node shows '$refreshedText')"
                )
            }
        }
        val focused = platform.findFocusedInput()
        if (focused != null &&
            isFocusMatchingField(focused, fieldTarget.bounds, fieldTarget.bounds, platform.hasImeWindow()) &&
            focused.primaryText().isNotBlank()
        ) {
            val focusedText = focused.primaryText()
            val focusedVal = AccessibilityController.parseNumericValue(focusedText)
            val ok = focusedVal != null && abs(focusedVal - expectedValue) <= tolerance
            if (ok) {
                lastVerifiedStake = VerifiedStakeSnapshot(
                    value = focusedVal!!,
                    text = focusedText,
                    formattedStake = existingSnap?.formattedStake ?: focusedText,
                    verifiedAtMs = now,
                    fieldBounds = fieldTarget.bounds,
                    nodeId = focused.nodeId.ifBlank { fieldTarget.nodeId },
                    viewId = focused.viewId.ifBlank { existingSnap?.viewId ?: fieldTarget.viewId },
                    progressionVersion = existingSnap?.progressionVersion ?: -1L,
                    gameId = existingSnap?.gameId.orEmpty(),
                    packageName = existingSnap?.packageName.orEmpty(),
                    sessionGeneration = existingSnap?.sessionGeneration ?: 0L,
                    preparationGeneration = existingSnap?.preparationGeneration ?: 0L,
                    verified = true
                )
                return PreTapStakeVerification(
                    verified = true,
                    readBackText = focusedText,
                    readBackValue = focusedVal,
                    verifiedAtMs = now,
                    usedCachedReadBack = false
                )
            }
            if (requireLiveReadBack || focused.isFocused || !syncResult.success || syncVal == null || abs(syncVal - expectedValue) > tolerance) {
                lastVerifiedStake = null
                return PreTapStakeVerification(
                    verified = false,
                    readBackText = focusedText,
                    readBackValue = focusedVal,
                    verifiedAtMs = now,
                    usedCachedReadBack = false,
                    reason = "Stake mismatch before tap (focused shows '$focusedText')"
                )
            }
        }

        if (!requireLiveReadBack) {
            if (syncResult.success && syncVal != null && abs(syncVal - expectedValue) <= tolerance) {
                lastVerifiedStake = VerifiedStakeSnapshot(
                    value = syncVal,
                    text = syncResult.readBackText,
                    formattedStake = existingSnap?.formattedStake ?: syncResult.readBackText,
                    verifiedAtMs = now,
                    fieldBounds = fieldTarget.bounds,
                    nodeId = fieldTarget.nodeId,
                    viewId = existingSnap?.viewId ?: fieldTarget.viewId,
                    progressionVersion = existingSnap?.progressionVersion ?: -1L,
                    gameId = existingSnap?.gameId.orEmpty(),
                    packageName = existingSnap?.packageName.orEmpty(),
                    sessionGeneration = existingSnap?.sessionGeneration ?: 0L,
                    preparationGeneration = existingSnap?.preparationGeneration ?: 0L,
                    verified = true
                )
                return PreTapStakeVerification(
                    verified = true,
                    readBackText = syncResult.readBackText,
                    readBackValue = syncVal,
                    verifiedAtMs = now,
                    usedCachedReadBack = true
                )
            }

            val cached = lastVerifiedStake
            if (cached != null &&
                cached.verified &&
                (now - cached.verifiedAtMs) in 0L..maxCacheAgeMs &&
                boundsWithinTolerance(cached.fieldBounds, fieldTarget.bounds, 16) &&
                abs(cached.value - expectedValue) <= tolerance
            ) {
                return PreTapStakeVerification(
                    verified = true,
                    readBackText = cached.text,
                    readBackValue = cached.value,
                    verifiedAtMs = now,
                    usedCachedReadBack = true
                )
            }
        } else {
            val ocrLive = if (fieldTarget.nodeId.startsWith("ocr_") && knownLiveField?.nodeId?.startsWith("ocr_") == true) {
                knownLiveField
            } else {
                null
            }
            val ocrText = ocrLive?.primaryText().orEmpty()
            val ocrVal = if (ocrText.isNotBlank()) AccessibilityController.parseNumericValue(ocrText) else null
            if (ocrLive != null &&
                ocrVal != null &&
                abs(ocrVal - expectedValue) <= tolerance &&
                syncResult.success &&
                syncVal != null &&
                abs(syncVal - expectedValue) <= tolerance
            ) {
                lastVerifiedStake = VerifiedStakeSnapshot(
                    value = ocrVal,
                    text = ocrText,
                    formattedStake = existingSnap?.formattedStake ?: ocrText,
                    verifiedAtMs = now,
                    fieldBounds = ocrLive.bounds,
                    nodeId = ocrLive.nodeId,
                    viewId = existingSnap?.viewId ?: ocrLive.viewId,
                    progressionVersion = existingSnap?.progressionVersion ?: -1L,
                    gameId = existingSnap?.gameId.orEmpty(),
                    packageName = existingSnap?.packageName.orEmpty(),
                    sessionGeneration = existingSnap?.sessionGeneration ?: 0L,
                    preparationGeneration = existingSnap?.preparationGeneration ?: 0L,
                    verified = true
                )
                return PreTapStakeVerification(
                    verified = true,
                    readBackText = ocrText,
                    readBackValue = ocrVal,
                    verifiedAtMs = now,
                    usedCachedReadBack = false
                )
            }
            // When live read-back is required, fail closed without trusting stale knownLiveField or triggering a full scan.
            lastVerifiedStake = null
            return PreTapStakeVerification(
                verified = false,
                readBackText = refreshedNode?.primaryText() ?: focused?.primaryText().orEmpty(),
                readBackValue = null,
                verifiedAtMs = platform.currentTimeMs(),
                usedCachedReadBack = false,
                reason = "Live stake node unavailable before tap (no node refresh or focused match)"
            )
        }

        val liveField = knownLiveField ?: findNodeMatchingBounds(fieldTarget.bounds, preferredBetPanelBounds)
        val liveText = liveField?.primaryText().orEmpty()
        val liveVal = AccessibilityController.parseNumericValue(liveText)
        val ok = liveVal != null && abs(liveVal - expectedValue) <= tolerance
        val verifiedNow = platform.currentTimeMs()
        if (ok) {
            lastVerifiedStake = VerifiedStakeSnapshot(
                value = liveVal!!,
                text = liveText,
                formattedStake = existingSnap?.formattedStake ?: liveText,
                verifiedAtMs = verifiedNow,
                fieldBounds = liveField?.bounds ?: fieldTarget.bounds,
                nodeId = liveField?.nodeId ?: fieldTarget.nodeId,
                viewId = liveField?.viewId?.ifBlank { existingSnap?.viewId.orEmpty() } ?: existingSnap?.viewId ?: fieldTarget.viewId,
                progressionVersion = existingSnap?.progressionVersion ?: -1L,
                gameId = existingSnap?.gameId.orEmpty(),
                packageName = existingSnap?.packageName.orEmpty(),
                sessionGeneration = existingSnap?.sessionGeneration ?: 0L,
                preparationGeneration = existingSnap?.preparationGeneration ?: 0L,
                verified = true
            )
        } else {
            lastVerifiedStake = null
        }
        return PreTapStakeVerification(
            verified = ok,
            readBackText = liveText,
            readBackValue = liveVal,
            verifiedAtMs = verifiedNow,
            usedCachedReadBack = false,
            reason = if (ok) null else "Stake mismatch before tap (field shows '$liveText')"
        )
    }

    suspend fun setVerifiedNumericField(
        fieldBounds: RectBounds,
        initialTarget: UiTarget,
        expectedValue: Double,
        formattedText: String,
        tolerance: Double = 0.05,
        fieldLabel: String = "stake",
        preferredBetPanelBounds: RectBounds? = null,
        fastOnly: Boolean = false,
        sourceFunction: String = "AutoTouchDriver.setVerifiedNumericField",
        shouldYield: () -> Boolean = { false }
    ): FieldEntryResult {
        if (shouldYield()) {
            return FieldEntryResult(false, initialTarget.primaryText(), AccessibilityController.parseNumericValue(initialTarget.primaryText()), "Yielded to priority bet execution", usedTouchTap = false)
        }
        val safety = evaluateTouchSafety(
            actionType = TouchActionType.FIELD_FOCUS_TAP,
            target = initialTarget,
            tapX = initialTarget.bounds.centerX,
            tapY = initialTarget.bounds.centerY
        )
        if (!safety.allowed) {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = TouchActionType.FIELD_FOCUS_TAP,
                decision = TouchAuditDecision.REJECTED_EXIT_GUARD,
                reason = safety.reason,
                target = initialTarget,
                tapX = initialTarget.bounds.centerX,
                tapY = initialTarget.bounds.centerY,
                screen = resolveCurrentScreen(allowFallbackScan = false)
            )
            return FieldEntryResult(false, initialTarget.primaryText(), null, safety.reason, usedTouchTap = false)
        }
        var lastShownText = initialTarget.primaryText()
        val currentParsed = AccessibilityController.parseNumericValue(lastShownText)
        if (currentParsed != null && abs(currentParsed - expectedValue) <= tolerance && !platform.hasImeWindow()) {
            return FieldEntryResult(
                success = true,
                readBackText = lastShownText,
                readBackValue = currentParsed,
                usedTouchTap = false
            )
        }
        val compactWholeText = if (expectedValue % 1.0 == 0.0 && formattedText.contains('.')) {
            expectedValue.toLong().toString()
        } else {
            null
        }

        // Fast Accessibility-first path: avoid physical touch tap & soft-keyboard popup when node accepts focus/ACTION_SET_TEXT directly.
        if (initialTarget.isEditable && initialTarget.nodeId.isNotBlank()) {
            if (shouldYield()) {
                return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = false)
            }
            var focused = platform.findFocusedInput()
            if (!isFocusMatchingField(focused, fieldBounds, fieldBounds, platform.hasImeWindow())) {
                if (platform.performFocus(initialTarget.nodeId)) {
                    delay(4L)
                    if (shouldYield()) {
                        return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = false)
                    }
                    focused = platform.findFocusedInput()
                }
            }
            val fastMatches = isFocusMatchingField(focused, fieldBounds, fieldBounds, platform.hasImeWindow())
            val fastTargetId = when {
                fastMatches && focused?.nodeId?.isNotBlank() == true -> focused.nodeId
                focused == null -> initialTarget.nodeId
                else -> null
            }
            if (fastTargetId != null && !shouldYield() && platform.performSetText(fastTargetId, formattedText)) {
                for (fastWait in longArrayOf(4L, 10L, 16L)) {
                    delay(fastWait)
                    if (shouldYield()) {
                        return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = false)
                    }
                    val refreshed = platform.refreshNode(fastTargetId, fieldBounds, initialTarget.viewId.takeIf { it.isNotBlank() })
                    val curFocused = platform.findFocusedInput()?.takeIf {
                        isFocusMatchingField(it, fieldBounds, fieldBounds, platform.hasImeWindow())
                    }
                    val textNow = refreshed?.primaryText()?.takeIf { it.isNotBlank() }
                        ?: curFocused?.primaryText().orEmpty()
                    val parsed = if (textNow.isNotBlank()) AccessibilityController.parseNumericValue(textNow) else null
                    if (textNow.isNotBlank()) lastShownText = textNow
                    if (parsed != null && abs(parsed - expectedValue) <= tolerance) {
                        return FieldEntryResult(true, lastShownText, parsed, usedTouchTap = false)
                    }
                }
                if (!shouldYield() && compactWholeText != null && platform.performSetText(fastTargetId, compactWholeText)) {
                    for (compactWait in longArrayOf(8L, 14L)) {
                        delay(compactWait)
                        if (shouldYield()) {
                            return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = false)
                        }
                        val refreshed = platform.refreshNode(fastTargetId, fieldBounds, initialTarget.viewId.takeIf { it.isNotBlank() })
                        val curFocused = platform.findFocusedInput()?.takeIf {
                            isFocusMatchingField(it, fieldBounds, fieldBounds, platform.hasImeWindow())
                        }
                        val textNow = refreshed?.primaryText()?.takeIf { it.isNotBlank() }
                            ?: curFocused?.primaryText().orEmpty()
                        val parsed = if (textNow.isNotBlank()) AccessibilityController.parseNumericValue(textNow) else null
                        if (textNow.isNotBlank()) lastShownText = textNow
                        if (parsed != null && abs(parsed - expectedValue) <= tolerance) {
                            return FieldEntryResult(true, lastShownText, parsed, usedTouchTap = false)
                        }
                    }
                }
            }
        }

        if (fastOnly || shouldYield()) {
            val parsedNow = AccessibilityController.parseNumericValue(lastShownText)
            val err = if (shouldYield()) {
                "Yielded to priority bet execution"
            } else {
                "$fieldLabel fast pre-edit skipped/unverified (field shows $lastShownText)"
            }
            return FieldEntryResult(
                success = false,
                readBackText = lastShownText,
                readBackValue = parsedNow,
                errorReason = err,
                usedTouchTap = false
            )
        }

        // Touch-focused fallback path (needed when WebView requires a real touch tap to activate JS <input>)
        for (attempt in 1..2) {
            if (shouldYield()) {
                return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = attempt > 1)
            }
            val clickRes = clickTarget(
                target = initialTarget,
                allowDebounceSkip = false,
                debounceGroup = "field",
                sourceFunction = "$sourceFunction.focusTouch",
                actionType = TouchActionType.FIELD_FOCUS_TAP
            )
            if (!clickRes.isProceedable) {
                return FieldEntryResult(false, lastShownText, null, clickRes.reason, usedTouchTap = true)
            }
            delay(10L)
            if (shouldYield()) {
                return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = true)
            }

            var focused = platform.findFocusedInput()
            if (focused == null) {
                delay(12L)
                if (shouldYield()) {
                    return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = true)
                }
                focused = platform.findFocusedInput()
            }
            var freshStakeTarget: UiTarget? = null
            if (focused == null || !isFocusMatchingField(focused, fieldBounds, fieldBounds, platform.hasImeWindow())) {
                freshStakeTarget = platform.scanScreenWithPanel(preferredBetPanelBounds).stakeField
            }
            if (focused == null) {
                val fallbackNodeId = freshStakeTarget?.nodeId?.takeIf { it.isNotBlank() } ?: initialTarget.nodeId
                if (fallbackNodeId.isNotBlank()) {
                    platform.performFocus(fallbackNodeId)
                    delay(8L)
                    if (shouldYield()) {
                        return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = true)
                    }
                    focused = platform.findFocusedInput()
                }
            }
            val referenceBounds = freshStakeTarget?.bounds ?: fieldBounds
            val imeVisibleNow = platform.hasImeWindow()
            val focusMatchesField = isFocusMatchingField(focused, fieldBounds, referenceBounds, imeVisibleNow)
            val entryTarget = when {
                focusMatchesField && focused != null -> focused
                focused == null && freshStakeTarget?.isEditable == true -> freshStakeTarget
                focused == null && initialTarget.isEditable -> initialTarget
                imeVisibleNow && (initialTarget.nodeId.startsWith("ocr_") || !initialTarget.isEditable) -> freshStakeTarget ?: initialTarget
                else -> null
            }
            if (entryTarget == null) {
                if (attempt == 2) {
                    return FieldEntryResult(false, lastShownText, null, "wrong field focused", usedTouchTap = true)
                }
                delay(15L)
                continue
            }

            var activeNodeId = entryTarget.nodeId
            val textToTry = if (attempt == 2 && compactWholeText != null) compactWholeText else formattedText
            if (shouldYield()) {
                return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = true)
            }
            var wroteStake = platform.performSetText(activeNodeId, textToTry)
            if (!wroteStake) {
                if (freshStakeTarget == null) {
                    freshStakeTarget = platform.scanScreenWithPanel(preferredBetPanelBounds).stakeField
                }
                val retryNodeId = freshStakeTarget?.nodeId?.takeIf { it.isNotBlank() && it != activeNodeId }
                if (retryNodeId != null && platform.performSetText(retryNodeId, textToTry)) {
                    activeNodeId = retryNodeId
                    wroteStake = true
                }
            }
            if (!wroteStake && !activeNodeId.startsWith("ocr_")) {
                wroteStake = platform.performPaste(activeNodeId, textToTry)
            }
            if (!wroteStake && platform.hasImeWindow()) {
                wroteStake = enterTextViaImeKeypad(
                    text = textToTry,
                    clearTarget = null,
                    focusTarget = initialTarget,
                    activeTargetBounds = referenceBounds,
                    forbiddenBounds = emptyList(),
                    hasTrailingClearGlyph = false,
                    sourceFunction = sourceFunction,
                    onDiagnosticLog = { _, _, _ -> }
                )
            }
            if (!wroteStake) {
                if (attempt == 2) {
                    return FieldEntryResult(
                        false,
                        lastShownText,
                        AccessibilityController.parseNumericValue(lastShownText),
                        "$fieldLabel could not be set (field shows $lastShownText)",
                        usedTouchTap = true
                    )
                }
                delay(15L)
                continue
            }

            for (pollWait in longArrayOf(8L, 12L, 18L, 25L)) {
                delay(pollWait)
                if (shouldYield()) {
                    return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = true)
                }
                val currentFocused = platform.findFocusedInput()
                val textNow = currentFocused?.primaryText().orEmpty().ifBlank {
                    findNodeMatchingBounds(referenceBounds, preferredBetPanelBounds)?.primaryText().orEmpty()
                }
                if (textNow.isNotBlank()) {
                    lastShownText = textNow
                }
                val parsed = AccessibilityController.parseNumericValue(lastShownText)
                if (parsed != null && abs(parsed - expectedValue) <= tolerance) {
                    return FieldEntryResult(true, lastShownText, parsed, usedTouchTap = true)
                }
            }

            if (attempt == 1 && !shouldYield() && compactWholeText != null && platform.performSetText(activeNodeId, compactWholeText)) {
                for (compactWait in longArrayOf(8L, 14L)) {
                    delay(compactWait)
                    if (shouldYield()) {
                        return FieldEntryResult(false, lastShownText, AccessibilityController.parseNumericValue(lastShownText), "Yielded to priority bet execution", usedTouchTap = true)
                    }
                    val currentFocused = platform.findFocusedInput()
                    val textNow = currentFocused?.primaryText().orEmpty().ifBlank {
                        findNodeMatchingBounds(referenceBounds, preferredBetPanelBounds)?.primaryText().orEmpty()
                    }
                    if (textNow.isNotBlank()) {
                        lastShownText = textNow
                    }
                    val parsed = AccessibilityController.parseNumericValue(lastShownText)
                    if (parsed != null && abs(parsed - expectedValue) <= tolerance) {
                        return FieldEntryResult(true, lastShownText, parsed, usedTouchTap = true)
                    }
                }
            }

            if (attempt == 1) {
                delay(15L)
            }
        }

        val finalParsed = AccessibilityController.parseNumericValue(lastShownText)
        return FieldEntryResult(
            success = false,
            readBackText = lastShownText,
            readBackValue = finalParsed,
            errorReason = "$fieldLabel could not be set (field shows $lastShownText)",
            usedTouchTap = true
        )
    }

    suspend fun scanPanel(preferredBetPanelBounds: RectBounds? = null): ScreenMap =
        withContext(Dispatchers.Default) {
            platform.scanScreenWithPanel(preferredBetPanelBounds)
        }

    suspend fun selectAutoTab(
        autoTabButton: UiTarget?,
        preferredBetPanelBounds: RectBounds? = null,
        scanWithPanel: (suspend (RectBounds?) -> ScreenMap)? = null,
        sourceFunction: String = "AutoTouchDriver.selectAutoTab"
    ): ScreenMap? {
        if (autoTabButton == null || !autoTabButton.isVisible || !autoTabButton.isEnabled) return null
        val label = autoTabButton.primaryText().trim().lowercase()
        // Never accidentally tap the shared BET / CANCEL / CASHOUT button.
        if (label.contains("cash") || label.contains("cancel") || (label.contains("bet") && !label.contains("auto"))) {
            return null
        }
        val scanFn: suspend (RectBounds?) -> ScreenMap = scanWithPanel ?: { bounds ->
            platform.scanScreenWithPanel(bounds)
        }
        val clickRes = clickTarget(
            target = autoTabButton,
            allowDebounceSkip = false,
            debounceGroup = "auto_tab",
            sourceFunction = sourceFunction,
            actionType = TouchActionType.AUTO_CASHOUT_CONTROL
        )
        if (!clickRes.isProceedable) return null
        delay(100L)
        var fresh = scanFn(preferredBetPanelBounds)
        if (fresh.autoCashOutState == SwitchState.UNREADABLE) {
            delay(110L)
            fresh = scanFn(preferredBetPanelBounds)
        }
        if (fresh.autoCashOutTargetField != null && fresh.autoCashOutTarget == null) {
            delay(110L)
            fresh = scanFn(preferredBetPanelBounds)
        }
        return fresh
    }

    suspend fun setVerifiedAutoCashOutTarget(
        fieldBounds: RectBounds,
        initialTarget: UiTarget,
        expectedValue: Double,
        formattedText: String,
        preferredBetPanelBounds: RectBounds? = null,
        scanWithPanel: (suspend (RectBounds?) -> ScreenMap)? = null,
        sourceFunction: String = "AutoTouchDriver.setVerifiedAutoCashOutTarget",
        initialScan: ScreenMap? = null,
        onDiagnosticLog: suspend (com.example.data.model.LogCategory, String, String) -> Unit = { _, _, _ -> }
    ): FieldEntryResult {
        if (!expectedValue.isFinite() || expectedValue < 1.01) {
            return FieldEntryResult(
                success = false,
                readBackText = initialTarget.primaryText(),
                readBackValue = null,
                errorReason = "Invalid target multiplier: $expectedValue (must be finite and >= 1.01)"
            )
        }
        if (!initialTarget.isVisible || !initialTarget.isEnabled) {
            return FieldEntryResult(
                success = false,
                readBackText = initialTarget.primaryText(),
                readBackValue = null,
                errorReason = "Auto Cash Out target field is not visible or enabled"
            )
        }
        val scanFn: suspend (RectBounds?) -> ScreenMap = scanWithPanel ?: { bounds ->
            platform.scanScreenWithPanel(bounds)
        }
        val canonicalText = formattedText.trim().ifBlank {
            String.format(java.util.Locale.US, "%.2f", expectedValue)
        }
        val compactWholeText = if (expectedValue % 1.0 == 0.0 && canonicalText.contains('.')) {
            expectedValue.toLong().toString()
        } else {
            null
        }
        val reqLabel = "${String.format(java.util.Locale.US, "%.2f", expectedValue)}x"

        fun readNumeric(scan: ScreenMap): Pair<Double?, String> {
            val fieldText = scan.autoCashOutTargetField?.primaryText().orEmpty()
            val direct = scan.autoCashOutTarget?.takeIf { it.isFinite() && it >= 1.01 }
            val parsed = direct
                ?: com.example.service.ocr.OcrNumberParser.parseTargetValue(fieldText)
                ?: AccessibilityController.parseNumericValue(fieldText)?.takeIf { it.isFinite() && it >= 1.01 }
            val display = if (fieldText.isNotBlank()) fieldText else parsed?.let {
                String.format(java.util.Locale.US, "%.2f", it)
            } ?: "unreadable"
            return parsed to display
        }

        // Reuse provided fresh scan so we do not immediately collide with OCR's 200ms capture throttle.
        val baselineScan = initialScan ?: scanFn(preferredBetPanelBounds)
        val (initialVal, initialText) = readNumeric(baselineScan)
        if (initialVal != null && abs(initialVal - expectedValue) <= 0.01) {
            return FieldEntryResult(true, initialText, initialVal, usedTouchTap = false)
        }

        var lastShownText = initialText.ifBlank { initialTarget.primaryText() }
        var lastReadValue: Double? = initialVal
        var activeTarget = baselineScan.autoCashOutTargetField ?: initialTarget
        var setTextSucceeded = false
        var focusUnavailableForOcr = false
        var backDispatchedThisEdit = false
        var latestScan = baselineScan

        for (attempt in 1..2) {
            if (!activeTarget.isVisible || !activeTarget.isEnabled) {
                return FieldEntryResult(
                    success = false,
                    readBackText = lastShownText,
                    readBackValue = lastReadValue,
                    errorReason = "Auto Cash Out target field became unavailable"
                )
            }
            // Refuse to tap if the resolved target overlaps the stake field, bet button, or ACO switch.
            val forbiddenBounds = listOfNotNull(
                latestScan.stakeField?.bounds,
                latestScan.betButton?.bounds,
                latestScan.cancelButton?.bounds,
                latestScan.autoCashOutSwitchTarget?.bounds
            ).filter { !it.isEmpty }
            if (forbiddenBounds.any { it.overlaps(activeTarget.bounds) }) {
                return FieldEntryResult(
                    success = false,
                    readBackText = lastShownText,
                    readBackValue = lastReadValue,
                    errorReason = "Auto Cash Out target bounds overlap a protected control; refusing to tap"
                )
            }

            // If OCR text includes a trailing 'x'/'×', tap left of center so we focus digits instead of a clear '×' icon.
            val rawLbl = activeTarget.primaryText().trim()
            val hasTrailingClear = rawLbl.endsWith("×") || rawLbl.endsWith("x", ignoreCase = true)
            val focusTarget = if (activeTarget.nodeId.startsWith("ocr_") && hasTrailingClear && activeTarget.bounds.width >= 60) {
                val safeRight = activeTarget.bounds.left + (activeTarget.bounds.width * 0.65f).toInt()
                activeTarget.copy(
                    bounds = RectBounds(
                        activeTarget.bounds.left,
                        activeTarget.bounds.top,
                        safeRight.coerceAtLeast(activeTarget.bounds.left + 8),
                        activeTarget.bounds.bottom
                    )
                )
            } else {
                activeTarget
            }

            val clickRes = clickTarget(
                target = focusTarget,
                allowDebounceSkip = false,
                debounceGroup = "field",
                sourceFunction = sourceFunction,
                actionType = TouchActionType.AUTO_CASHOUT_CONTROL
            )
            if (!clickRes.isProceedable) {
                return FieldEntryResult(false, lastShownText, lastReadValue, clickRes.reason)
            }

            // Give WebView/Chrome input focus onto the tapped multiplier <input>.
            var focused = platform.findFocusedInput()
            if (focused == null) {
                delay(15L)
                focused = platform.findFocusedInput()
            }
            if (focused == null) {
                delay(25L)
                focused = platform.findFocusedInput()
            }

            // Ensure any discovered focused node is NOT the stake field.
            val stakeBounds = latestScan.stakeField?.bounds
            val focusedIsStake = focused != null && stakeBounds != null && !stakeBounds.isEmpty &&
                focused.bounds.overlaps(stakeBounds) && !focused.bounds.overlaps(activeTarget.bounds)
            if (focusedIsStake) {
                onDiagnosticLog(
                    com.example.data.model.LogCategory.ERROR,
                    "ACO_TARGET_WRONG_FOCUS",
                    "Focused node overlaps stake field (${focused?.bounds}); refusing to edit"
                )
                focused = null
            }

            // Some WebViews reveal an editable node overlapping activeTarget without Accessibility FOCUS_INPUT.
            if (focused == null) {
                focused = platform.findVisibleClickableTargets().firstOrNull { candidate ->
                    candidate.isEditable &&
                        candidate.isEnabled &&
                        candidate.isVisible &&
                        candidate.nodeId.isNotBlank() &&
                        !candidate.nodeId.startsWith("ocr_") &&
                        candidate.bounds.overlaps(activeTarget.bounds) &&
                        (stakeBounds == null || stakeBounds.isEmpty || !candidate.bounds.overlaps(stakeBounds))
                }
            }

            val isOcrNode = activeTarget.nodeId.startsWith("ocr_")
            val targetNodeId: String? = when {
                focused != null && focused.isEditable && focused.nodeId.isNotBlank() -> {
                    onDiagnosticLog(
                        com.example.data.model.LogCategory.STAKE,
                        "ACO_TARGET_FOCUSED_NODE",
                        "attempt=$attempt id=${focused.nodeId} bounds=${focused.bounds} text='${focused.primaryText()}'"
                    )
                    focused.nodeId
                }
                activeTarget.nodeId.isNotBlank() -> activeTarget.nodeId
                else -> null
            }

            val textToWrite = if (attempt == 2 && compactWholeText != null) compactWholeText else canonicalText
            var attemptWriteOk = false

            if (targetNodeId != null) {
                platform.performSetText(targetNodeId, "")
                delay(15L)
                var ok = platform.performSetText(targetNodeId, textToWrite)
                if (!ok && focused != null && !isOcrNode && activeTarget.nodeId.isNotBlank() && activeTarget.nodeId != targetNodeId) {
                    platform.performSetText(activeTarget.nodeId, "")
                    delay(15L)
                    ok = platform.performSetText(activeTarget.nodeId, textToWrite)
                }
                if (!ok && compactWholeText != null && textToWrite != compactWholeText) {
                    delay(15L)
                    ok = platform.performSetText(targetNodeId, compactWholeText)
                }
                if (!ok) {
                    delay(60L)
                    val refreshedFocused = platform.findFocusedInput()
                    val safeRefreshed = refreshedFocused?.takeIf { f ->
                        f.isEditable && f.nodeId.isNotBlank() &&
                            (stakeBounds == null || stakeBounds.isEmpty || !f.bounds.overlaps(stakeBounds) || f.bounds.overlaps(activeTarget.bounds))
                    }
                    if (safeRefreshed != null && safeRefreshed.nodeId != targetNodeId) {
                        platform.performSetText(safeRefreshed.nodeId, "")
                        delay(15L)
                        ok = platform.performSetText(safeRefreshed.nodeId, textToWrite)
                        if (ok) {
                            setTextSucceeded = true
                            attemptWriteOk = true
                            delay(20L)
                            platform.performImeEnter(safeRefreshed.nodeId)
                            platform.performClearFocus(safeRefreshed.nodeId)
                        }
                    }
                } else {
                    setTextSucceeded = true
                    attemptWriteOk = true
                    delay(20L)
                    platform.performImeEnter(targetNodeId)
                    platform.performClearFocus(targetNodeId)
                }

                // Fallback 1: Clipboard paste when an input node focused but ignored ACTION_SET_TEXT.
                if (!attemptWriteOk && focused != null && focused.nodeId.isNotBlank() &&
                    (!isOcrNode || focused.bounds.overlaps(activeTarget.bounds))
                ) {
                    val safeClearBtn = latestScan.autoCashOutClearButton
                    if (safeClearBtn != null && forbiddenBounds.none { it.overlaps(safeClearBtn.bounds) }) {
                        clickTarget(
                            target = safeClearBtn,
                            allowDebounceSkip = false,
                            debounceGroup = "field_clear",
                            sourceFunction = "$sourceFunction.clearBeforePaste",
                            actionType = TouchActionType.AUTO_CASHOUT_CONTROL
                        )
                        delay(60L)
                    }
                    if (platform.performPaste(focused.nodeId, textToWrite)) {
                        setTextSucceeded = true
                        attemptWriteOk = true
                        delay(40L)
                        platform.performImeEnter(focused.nodeId)
                        platform.performClearFocus(focused.nodeId)
                    }
                }

                // Fallback 2: Real IME numeric keypad typing + '×' clear glyph when WebView Canvas exposes no editable node.
                if (!attemptWriteOk && platform.hasImeWindow()) {
                    val typedViaIme = enterTextViaImeKeypad(
                        text = textToWrite,
                        clearTarget = latestScan.autoCashOutClearButton,
                        focusTarget = focusTarget,
                        activeTargetBounds = activeTarget.bounds,
                        forbiddenBounds = forbiddenBounds,
                        hasTrailingClearGlyph = hasTrailingClear,
                        sourceFunction = sourceFunction,
                        onDiagnosticLog = onDiagnosticLog
                    )
                    if (typedViaIme) {
                        setTextSucceeded = true
                        attemptWriteOk = true
                        focusUnavailableForOcr = false
                    }
                }

                if (!attemptWriteOk) {
                    if (isOcrNode && (focused == null || targetNodeId.startsWith("ocr_"))) {
                        focusUnavailableForOcr = true
                    }
                    onDiagnosticLog(
                        com.example.data.model.LogCategory.ERROR,
                        "ACO_TARGET_SET_TEXT_FAILED",
                        "attempt=$attempt targetNodeId=$targetNodeId text='$textToWrite'"
                    )
                }
            } else {
                if (platform.hasImeWindow() && enterTextViaImeKeypad(
                        text = textToWrite,
                        clearTarget = latestScan.autoCashOutClearButton,
                        focusTarget = focusTarget,
                        activeTargetBounds = activeTarget.bounds,
                        forbiddenBounds = forbiddenBounds,
                        hasTrailingClearGlyph = hasTrailingClear,
                        sourceFunction = sourceFunction,
                        onDiagnosticLog = onDiagnosticLog
                    )
                ) {
                    setTextSucceeded = true
                    attemptWriteOk = true
                    focusUnavailableForOcr = false
                } else {
                    focusUnavailableForOcr = true
                    onDiagnosticLog(
                        com.example.data.model.LogCategory.ERROR,
                        "ACO_TARGET_NO_FOCUSABLE_NODE",
                        "attempt=$attempt ocrNode=${activeTarget.nodeId} bounds=${activeTarget.bounds} imeOpen=${platform.hasImeWindow()}"
                    )
                }
            }

            // Dismiss keyboard AT MOST ONCE per edit if it stayed open after committing (shared
            // authoritative dismissal used for ACO target edits as well as stake edits).
            if (!backDispatchedThisEdit && isImeVisibleAndTrack() && (attemptWriteOk || focusUnavailableForOcr)) {
                delay(60L)
                if (isImeVisibleAndTrack()) {
                    backDispatchedThisEdit = true
                    dismissKeyboardOnce("AutoTouchDriver.editOcrFieldViaKeyboard")
                }
            }

            // Verification scan: check promptly for Accessibility tree or OCR updates.
            delay(25L)
            var fresh = scanFn(preferredBetPanelBounds)
            var (currentVal, currentText) = readNumeric(fresh)
            if (currentVal == null || abs(currentVal - expectedValue) > 0.01) {
                delay(60L)
                fresh = scanFn(preferredBetPanelBounds)
                val retryRead = readNumeric(fresh)
                currentVal = retryRead.first
                currentText = retryRead.second
            }
            if (currentVal == null || abs(currentVal - expectedValue) > 0.01) {
                delay(80L)
                fresh = scanFn(preferredBetPanelBounds)
                val retryRead2 = readNumeric(fresh)
                currentVal = retryRead2.first
                currentText = retryRead2.second
            }
            latestScan = fresh
            lastReadValue = currentVal
            if (currentText.isNotBlank()) lastShownText = currentText
            if (currentVal != null && abs(currentVal - expectedValue) <= 0.01) {
                return FieldEntryResult(true, currentText, currentVal, usedTouchTap = true)
            }
            fresh.autoCashOutTargetField?.let { activeTarget = it }
            // Do not keep blindly re-tapping an OCR field when Accessibility never exposed a focusable input node.
            if (focusUnavailableForOcr && !attemptWriteOk) {
                break
            }
        }

        val freshScan = latestScan
        val (readVal, readText) = lastReadValue to lastShownText
        val success = readVal != null && abs(readVal - expectedValue) <= 0.01
        val errReason = when {
            success -> null
            focusUnavailableForOcr && !setTextSucceeded ->
                "Game input did not expose an editable field after tap (read=$readText). Please set $reqLabel manually in the game."
            readVal != null -> "Requested: $reqLabel. Detected: ${String.format(java.util.Locale.US, "%.2f", readVal)}x."
            !setTextSucceeded -> "Could not edit Auto Cash Out target field (read=$readText, source=${freshScan.autoCashOutTargetSource})"
            else -> "Auto Cash Out target unverified after edit (read=$readText, source=${freshScan.autoCashOutTargetSource})"
        }
        return FieldEntryResult(
            success = success,
            readBackText = readText,
            readBackValue = readVal,
            errorReason = errReason,
            usedTouchTap = true
        )
    }

    private suspend fun enterTextViaImeKeypad(
        text: String,
        clearTarget: UiTarget?,
        focusTarget: UiTarget,
        activeTargetBounds: RectBounds,
        forbiddenBounds: List<RectBounds>,
        hasTrailingClearGlyph: Boolean,
        sourceFunction: String,
        onDiagnosticLog: suspend (com.example.data.model.LogCategory, String, String) -> Unit
    ): Boolean {
        if (!platform.hasImeWindow()) return false
        val imeKeys = platform.findImeKeyTargets()
        if (imeKeys.isEmpty()) return false

        fun normKey(s: String): String = s.trim().lowercase()
        fun matchDigitKey(ch: Char): UiTarget? {
            val wanted: List<String> = when (ch) {
                '.' -> listOf(".", "dot", "period", "decimal")
                ',' -> listOf(",", "comma", ".", "decimal")
                else -> listOf(ch.toString())
            }
            return imeKeys.firstOrNull { key ->
                val t = normKey(key.text)
                val d = normKey(key.contentDescription)
                val lbl = normKey(key.primaryText())
                wanted.any { w ->
                    t == w || d == w || lbl == w ||
                        (ch in '0'..'9' && (d == "key $ch" || t == "key $ch"))
                }
            }
        }

        val charKeys = text.mapNotNull { matchDigitKey(it) }
        if (charKeys.size != text.length) {
            onDiagnosticLog(
                com.example.data.model.LogCategory.ERROR,
                "ACO_IME_KEYPAD_INCOMPLETE",
                "text='$text' matched=${charKeys.size}/${text.length}"
            )
            return false
        }

        val safeClear = clearTarget?.takeIf { ct ->
            ct.isVisible && !ct.bounds.isEmpty && forbiddenBounds.none { it.overlaps(ct.bounds) }
        }
        var clearedExisting = false
        if (safeClear != null) {
            val clearRes = clickTarget(
                target = safeClear,
                allowDebounceSkip = false,
                debounceGroup = "field_clear",
                sourceFunction = "$sourceFunction.clearGlyph",
                actionType = TouchActionType.AUTO_CASHOUT_CONTROL
            )
            if (clearRes.isProceedable) {
                clearedExisting = true
                delay(80L)
            }
        } else if (hasTrailingClearGlyph && activeTargetBounds.width >= 60) {
            val rightGlyphTarget = UiTarget(
                nodeId = "ocr_inline_clear_glyph",
                bounds = RectBounds(
                    (activeTargetBounds.left + activeTargetBounds.width * 0.80f).toInt(),
                    activeTargetBounds.top,
                    activeTargetBounds.right,
                    activeTargetBounds.bottom
                ),
                text = "×",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
            if (forbiddenBounds.none { it.overlaps(rightGlyphTarget.bounds) }) {
                val clearRes = clickTarget(
                    target = rightGlyphTarget,
                    allowDebounceSkip = false,
                    debounceGroup = "field_clear",
                    sourceFunction = "$sourceFunction.inlineClearGlyph",
                    actionType = TouchActionType.AUTO_CASHOUT_CONTROL
                )
                if (clearRes.isProceedable) {
                    clearedExisting = true
                    delay(80L)
                }
            }
        }
        if (!clearedExisting) {
            val backspaceKey = imeKeys.firstOrNull { key ->
                val blob = "${key.text} ${key.contentDescription} ${key.viewId}".lowercase()
                blob.contains("backspace") || blob.contains("delete") || blob == "del" || blob.contains("erase") || blob.contains("⌫")
            }
            if (backspaceKey != null) {
                repeat(6) {
                    platform.clickImeKey(backspaceKey)
                    delay(35L)
                }
            }
        }

        if (!platform.hasImeWindow()) {
            val refocus = clickTarget(
                target = focusTarget,
                allowDebounceSkip = false,
                debounceGroup = "field",
                sourceFunction = "$sourceFunction.refocus",
                actionType = TouchActionType.AUTO_CASHOUT_CONTROL
            )
            if (!refocus.isProceedable) return false
            delay(120L)
            if (!platform.hasImeWindow()) return false
        }

        for (k in charKeys) {
            if (!platform.clickImeKey(k)) return false
            delay(45L)
        }

        val doneKey = imeKeys.firstOrNull { key ->
            val blob = "${key.text} ${key.contentDescription} ${key.viewId}".lowercase().trim()
            blob == "done" || blob == "enter" || blob == "go" || blob == "next" || blob == "ok" ||
                blob == "✓" || blob == "✔" || blob == "↵" ||
                blob.contains("action_done") || blob.contains("ime_done") || blob.contains("enter")
        }
        if (doneKey != null) {
            delay(40L)
            platform.clickImeKey(doneKey)
        }
        onDiagnosticLog(
            com.example.data.model.LogCategory.STAKE,
            "ACO_IME_KEYPAD_TYPED",
            "text='$text' keys=${charKeys.size} doneKey=${doneKey != null}"
        )
        return true
    }

    suspend fun setVerifiedAutoCashOutStateDetailed(
        switchTarget: UiTarget?,
        desiredState: SwitchState,
        preferredBetPanelBounds: RectBounds? = null,
        scanWithPanel: (suspend (RectBounds?) -> ScreenMap)? = null,
        sourceFunction: String = "AutoTouchDriver.setVerifiedAutoCashOutState",
        initialScan: ScreenMap? = null,
        onDiagnosticLog: suspend (com.example.data.model.LogCategory, String, String) -> Unit = { _, _, _ -> }
    ): SwitchToggleResult {
        if (switchTarget == null) {
            return SwitchToggleResult(
                success = false,
                verifiedState = SwitchState.UNREADABLE,
                tappedCount = 0,
                uncertain = true,
                errorReason = "Auto Cash Out switch control not detected",
                diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name
            )
        }
        // Hard guard: NEVER tap the Auto Bet switch by mistake.
        val targetIdentity = "${switchTarget.text} ${switchTarget.contentDescription} ${switchTarget.viewId} ${switchTarget.nodeId}"
            .lowercase()
            .replace(Regex("[\\s_-]+"), "")
        if (targetIdentity.contains("autobet") && !targetIdentity.contains("autocash")) {
            return SwitchToggleResult(
                success = false,
                verifiedState = SwitchState.UNREADABLE,
                tappedCount = 0,
                uncertain = true,
                errorReason = "Refused tap: matched Auto Bet switch instead of Auto Cash Out switch",
                diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name
            )
        }
        if (desiredState == SwitchState.UNREADABLE) {
            return SwitchToggleResult(
                success = false,
                verifiedState = SwitchState.UNREADABLE,
                tappedCount = 0,
                uncertain = true,
                errorReason = "Invalid desired switch state",
                diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_STATE_UNKNOWN.name
            )
        }
        if (!switchTarget.isVisible || !switchTarget.isEnabled) {
            return SwitchToggleResult(
                success = false,
                verifiedState = SwitchState.UNREADABLE,
                tappedCount = 0,
                uncertain = false,
                errorReason = "Auto Cash Out switch is not visible or enabled",
                diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name
            )
        }
        val scanFn: suspend (RectBounds?) -> ScreenMap = scanWithPanel ?: { bounds ->
            platform.scanScreenWithPanel(bounds)
        }
        // Use freshly supplied scan when its switch state is already readable so we do NOT
        // trigger an immediate back-to-back scan inside OcrFallbackReader's 200ms throttle window.
        var currentScan = if (initialScan != null && initialScan.autoCashOutState != SwitchState.UNREADABLE) {
            initialScan
        } else {
            scanFn(preferredBetPanelBounds)
        }
        var currentState = currentScan.autoCashOutState
        if (currentState == desiredState) {
            if (currentState == SwitchState.ON) {
                onDiagnosticLog(
                    com.example.data.model.LogCategory.STAKE,
                    "ACO_SWITCH_ON_VERIFIED",
                    "bounds=${switchTarget.bounds} tap=none before=${currentState.name} after=${currentState.name}"
                )
            }
            return SwitchToggleResult(true, currentState, tappedCount = 0)
        }
        // Never blindly tap when current state is uncertain (could invert a working switch).
        if (currentState == SwitchState.UNREADABLE) {
            return SwitchToggleResult(
                success = false,
                verifiedState = SwitchState.UNREADABLE,
                tappedCount = 0,
                uncertain = true,
                errorReason = "Auto Cash Out switch state is unreadable — refusing blind toggle",
                diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_STATE_UNKNOWN.name
            )
        }

        var taps = 0
        var activeTarget = currentScan.autoCashOutSwitchTarget ?: switchTarget
        // Re-check candidate against Auto Bet and multiplier-field overlap guards.
        val refreshedId = "${activeTarget.text} ${activeTarget.contentDescription} ${activeTarget.viewId} ${activeTarget.nodeId}"
            .lowercase()
            .replace(Regex("[\\s_-]+"), "")
        if (refreshedId.contains("autobet") && !refreshedId.contains("autocash")) {
            return SwitchToggleResult(
                success = false,
                verifiedState = currentState,
                tappedCount = 0,
                uncertain = true,
                errorReason = "Refused tap: refreshed target resolved to Auto Bet switch",
                diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name
            )
        }
        val targetFieldBounds = currentScan.autoCashOutTargetField?.bounds
        if (targetFieldBounds != null && !targetFieldBounds.isEmpty && activeTarget.bounds.overlaps(targetFieldBounds)) {
            onDiagnosticLog(
                com.example.data.model.LogCategory.ERROR,
                "ACO_SWITCH_TAP_MISSED",
                "reason=bounds_overlap_target_field switchBounds=${activeTarget.bounds} fieldBounds=$targetFieldBounds before=${currentState.name} after=${currentState.name}"
            )
            return SwitchToggleResult(
                success = false,
                verifiedState = currentState,
                tappedCount = 0,
                uncertain = true,
                errorReason = "Refused tap: switch bounds overlap multiplier target field",
                diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_NOT_FOUND.name
            )
        }

        for (attempt in 1..2) {
            val beforeState = currentState
            val tapX = activeTarget.bounds.centerX.toInt()
            val tapY = activeTarget.bounds.centerY.toInt()
            val tapBounds = activeTarget.bounds
            val clickRes = clickTarget(
                target = activeTarget,
                allowDebounceSkip = false,
                debounceGroup = "switch",
                sourceFunction = sourceFunction,
                actionType = TouchActionType.AUTO_CASHOUT_CONTROL
            )
            if (!clickRes.isProceedable) {
                onDiagnosticLog(
                    com.example.data.model.LogCategory.ERROR,
                    "ACO_SWITCH_TAP_MISSED",
                    "attempt=$attempt bounds=$tapBounds tap=($tapX,$tapY) before=${beforeState.name} after=${currentState.name} reason=${clickRes.reason}"
                )
                return SwitchToggleResult(
                    success = false,
                    verifiedState = currentState,
                    tappedCount = taps,
                    uncertain = false,
                    errorReason = clickRes.reason,
                    diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_TAP_FAILED.name
                )
            }
            taps++
            onDiagnosticLog(
                com.example.data.model.LogCategory.STAKE,
                "ACO_SWITCH_TAP_DISPATCHED",
                "attempt=$attempt bounds=$tapBounds tap=($tapX,$tapY) before=${beforeState.name} desired=${desiredState.name} method=${clickRes.outcome.name}"
            )
            // Allow game toggle animation to settle (interactive scans bypass the 200ms OCR throttle).
            delay(110L)
            var verifyScan = scanFn(preferredBetPanelBounds)
            if (verifyScan.autoCashOutState == SwitchState.UNREADABLE) {
                delay(120L)
                verifyScan = scanFn(preferredBetPanelBounds)
            }
            currentState = verifyScan.autoCashOutState
            if (currentState == desiredState) {
                if (desiredState == SwitchState.ON) {
                    onDiagnosticLog(
                        com.example.data.model.LogCategory.STAKE,
                        "ACO_SWITCH_ON_VERIFIED",
                        "attempt=$attempt bounds=$tapBounds tap=($tapX,$tapY) before=${beforeState.name} after=${currentState.name}"
                    )
                }
                return SwitchToggleResult(true, currentState, tappedCount = taps)
            }
            // Stop immediately if post-tap state is uncertain; never double-tap blindly.
            if (currentState == SwitchState.UNREADABLE) {
                onDiagnosticLog(
                    com.example.data.model.LogCategory.ERROR,
                    "ACO_SWITCH_TAP_MISSED",
                    "attempt=$attempt bounds=$tapBounds tap=($tapX,$tapY) before=${beforeState.name} after=UNREADABLE"
                )
                return SwitchToggleResult(
                    success = false,
                    verifiedState = SwitchState.UNREADABLE,
                    tappedCount = taps,
                    uncertain = true,
                    errorReason = "Switch state became unreadable after tap — stopping to avoid reversing state",
                    diagnosticCode = AutoCashOutDiagnosticCode.ACO_SWITCH_VERIFY_FAILED.name
                )
            }
            val nextTarget = verifyScan.autoCashOutSwitchTarget
            val shifted = nextTarget != null &&
                (kotlin.math.abs(nextTarget.bounds.centerX - tapBounds.centerX) > 6f ||
                    kotlin.math.abs(nextTarget.bounds.centerY - tapBounds.centerY) > 6f)
            onDiagnosticLog(
                com.example.data.model.LogCategory.ERROR,
                if (shifted) "ACO_SWITCH_TAP_MISSED" else "ACO_SWITCH_STILL_OFF",
                "attempt=$attempt bounds=$tapBounds nextBounds=${nextTarget?.bounds} tap=($tapX,$tapY) before=${beforeState.name} after=${currentState.name}"
            )
            // Only retry once when fresh detection explicitly confirms the opposite state.
            activeTarget = nextTarget ?: activeTarget
            currentScan = verifyScan
        }

        return SwitchToggleResult(
            success = currentState == desiredState,
            verifiedState = currentState,
            tappedCount = taps,
            uncertain = currentState == SwitchState.UNREADABLE,
            errorReason = if (currentState != desiredState) {
                "Auto Cash Out switch stayed $currentState after $taps tap(s)"
            } else {
                null
            },
            diagnosticCode = if (currentState != desiredState) {
                AutoCashOutDiagnosticCode.ACO_SWITCH_VERIFY_FAILED.name
            } else {
                null
            }
        )
    }

    suspend fun setVerifiedAutoCashOutState(
        switchTarget: UiTarget?,
        desiredState: SwitchState,
        preferredBetPanelBounds: RectBounds? = null,
        scanWithPanel: (suspend (RectBounds?) -> ScreenMap)? = null,
        sourceFunction: String = "AutoTouchDriver.setVerifiedAutoCashOutState"
    ): Boolean = setVerifiedAutoCashOutStateDetailed(
        switchTarget = switchTarget,
        desiredState = desiredState,
        preferredBetPanelBounds = preferredBetPanelBounds,
        scanWithPanel = scanWithPanel,
        sourceFunction = sourceFunction
    ).success

    data class LayoutSettleResult(
        val scan: ScreenMap?,
        val failureReason: String? = null
    )

    /** Outcome of the single authoritative keyboard-dismissal operation. */
    data class KeyboardDismissResult(
        val imeWasVisible: Boolean,
        val backDispatched: Boolean,
        val closed: Boolean,
        val elapsedMs: Long,
        val coalescedWith: String? = null,
        val blockedReason: String? = null
    ) {
        val ok: Boolean get() = closed
    }

    /**
     * Section 2.3 (f):
     * Close keyboard (GLOBAL_ACTION_BACK only if an input-method window exists),
     * verify that IME has actually closed, wait until Bet button bounds settle within 16px tolerance
     * on two scans 120ms apart (timeout 1500ms), then return the fresh post-dismissal ScreenMap.
     */
    suspend fun closeKeyboardAndWaitLayoutSettle(
        settleIntervalMs: Long = 120L,
        timeoutMs: Long = 1500L,
        preferredBetPanelBounds: RectBounds? = null,
        preKeyboardBetBounds: RectBounds? = null
    ): ScreenMap? = closeKeyboardAndWaitLayoutSettleDetailed(
        settleIntervalMs = settleIntervalMs,
        timeoutMs = timeoutMs,
        preferredBetPanelBounds = preferredBetPanelBounds,
        preKeyboardBetBounds = preKeyboardBetBounds
    ).scan

    /**
     * The ONE authoritative, idempotent keyboard-dismissal operation. Every keyboard cleanup in the
     * app routes through here.
     *
     * Guarantees:
     *  - dispatches GLOBAL_ACTION_BACK only when an actual IME window is visible, so keyboard cleanup
     *    can never navigate out of the game;
     *  - at most one Back per keyboard-open/editing event (the guarded Back cooldown is authoritative);
     *  - no two callers dispatch Back simultaneously: concurrent requests coalesce onto the in-flight
     *    owner and then re-observe live IME state;
     *  - verifies the IME actually closed and reports elapsed time; a dismissal that does not close the
     *    keyboard is reported as such instead of bursting repeated Back actions.
     */
    suspend fun dismissKeyboardOnce(
        sourceFunction: String,
        timeoutMs: Long = 500L,
        isEditInProgress: () -> Boolean = { false }
    ): KeyboardDismissResult {
        val startedMs = platform.currentTimeMs()
        if (!isImeVisibleAndTrack()) {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
                decision = TouchAuditDecision.SKIPPED_DEBOUNCE,
                reason = "Back NOT dispatched: no IME window visible (caller=$sourceFunction)",
                target = null,
                tapX = null,
                tapY = null,
                screen = resolveCurrentScreen(allowFallbackScan = false)
            )
            return KeyboardDismissResult(
                imeWasVisible = false,
                backDispatched = false,
                closed = true,
                elapsedMs = 0L,
                blockedReason = "IME absent"
            )
        }
        val activeOwner = keyboardDismissOwner
        if (!keyboardDismissMutex.tryLock()) {
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
                decision = TouchAuditDecision.SKIPPED_DEBOUNCE,
                reason = "Back NOT dispatched: keyboard dismissal already in progress by ${activeOwner ?: "unknown"} (caller=$sourceFunction)",
                target = null,
                tapX = null,
                tapY = null,
                screen = resolveCurrentScreen(allowFallbackScan = false)
            )
            val waitMs = timeoutMs.coerceAtLeast(100L) + 300L
            withTimeoutOrNull(waitMs) {
                keyboardDismissMutex.lock()
                keyboardDismissMutex.unlock()
            }
            val closed = !isImeVisibleAndTrack()
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
                decision = if (closed) TouchAuditDecision.ACCEPTED else TouchAuditDecision.FAILED,
                reason = "Coalesced onto owner=${activeOwner ?: "unknown"} closed=$closed elapsedMs=${platform.currentTimeMs() - startedMs}",
                target = null,
                tapX = null,
                tapY = null,
                screen = resolveCurrentScreen(allowFallbackScan = false)
            )
            return KeyboardDismissResult(
                imeWasVisible = true,
                backDispatched = false,
                closed = closed,
                elapsedMs = platform.currentTimeMs() - startedMs,
                coalescedWith = activeOwner,
                blockedReason = if (closed) null else "coalesced"
            )
        }
        keyboardDismissOwner = sourceFunction
        val operationId = "kbd-${keyboardDismissSequence.incrementAndGet()}"
        try {
            // Another dismissal may have finished while this caller waited for ownership.
            if (!isImeVisibleAndTrack()) {
                recordAuditEvent(
                    sourceFunction = sourceFunction,
                    actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
                    decision = TouchAuditDecision.SKIPPED_DEBOUNCE,
                    reason = "op=$operationId Back NOT dispatched: IME already closed (caller=$sourceFunction)",
                    target = null,
                    tapX = null,
                    tapY = null,
                    screen = resolveCurrentScreen(allowFallbackScan = false)
                )
                return KeyboardDismissResult(true, false, true, platform.currentTimeMs() - startedMs, null, "IME absent")
            }
            if (isEditInProgress()) {
                recordAuditEvent(
                    sourceFunction = sourceFunction,
                    actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
                    decision = TouchAuditDecision.SKIPPED_DEBOUNCE,
                    reason = "op=$operationId Back NOT dispatched: text entry still in progress (caller=$sourceFunction)",
                    target = null,
                    tapX = null,
                    tapY = null,
                    screen = resolveCurrentScreen(allowFallbackScan = false)
                )
                return KeyboardDismissResult(
                    imeWasVisible = true,
                    backDispatched = false,
                    closed = false,
                    elapsedMs = platform.currentTimeMs() - startedMs,
                    blockedReason = "text entry in progress"
                )
            }
            val back = performGlobalBack("$sourceFunction[$operationId]")
            val backDispatched = back.outcome == ClickOutcome.CLICKED_NODE
            val effectiveTimeoutMs = timeoutMs.coerceAtLeast(120L)
            val deadline = platform.currentTimeMs() + effectiveTimeoutMs
            var pollsLeft = (effectiveTimeoutMs / 20L).toInt() + 4
            while (pollsLeft > 0 && isImeVisibleAndTrack() && platform.currentTimeMs() < deadline) {
                pollsLeft--
                delay(20L)
            }
            val closed = !isImeVisibleAndTrack()
            val elapsedMs = platform.currentTimeMs() - startedMs
            recordAuditEvent(
                sourceFunction = sourceFunction,
                actionType = TouchActionType.KEYBOARD_DISMISS_BACK,
                decision = if (closed) TouchAuditDecision.ACCEPTED else TouchAuditDecision.FAILED,
                reason = "op=$operationId caller=$sourceFunction backDispatched=$backDispatched closed=$closed elapsedMs=$elapsedMs detail=${back.reason}",
                target = null,
                tapX = null,
                tapY = null,
                screen = resolveCurrentScreen(allowFallbackScan = false)
            )
            return KeyboardDismissResult(
                imeWasVisible = true,
                backDispatched = backDispatched,
                closed = closed,
                elapsedMs = elapsedMs,
                blockedReason = if (backDispatched) null else back.reason
            )
        } finally {
            keyboardDismissOwner = null
            keyboardDismissMutex.unlock()
        }
    }

    /** True while a keyboard dismissal is mid-flight; recovery navigation must never overlap it. */
    fun isKeyboardDismissalInProgress(): Boolean =
        keyboardDismissOwner != null || keyboardDismissMutex.isLocked

    suspend fun ensureImeDismissed(
        timeoutMs: Long = 500L,
        maxAttempts: Int = 1
    ): Boolean {
        // maxAttempts is retained for source compatibility: the guarded Back policy itself allows at
        // most one Back per keyboard-open event, so repeated attempts can never burst.
        return dismissKeyboardOnce(
            sourceFunction = "AutoTouchDriver.ensureImeDismissed",
            timeoutMs = timeoutMs
        ).closed
    }

    suspend fun closeKeyboardAndWaitLayoutSettleDetailed(
        settleIntervalMs: Long = 10L,
        timeoutMs: Long = 300L,
        preferredBetPanelBounds: RectBounds? = null,
        preKeyboardBetBounds: RectBounds? = null,
        shouldYield: () -> Boolean = { false }
    ): LayoutSettleResult {
        if (shouldYield()) {
            return LayoutSettleResult(scan = null, failureReason = "Yielded to priority bet execution")
        }
        var backDispatchedForSettle = false
        if (isImeVisibleAndTrack()) {
            val dismiss = dismissKeyboardOnce(
                sourceFunction = "AutoTouchDriver.closeKeyboardAndWaitLayoutSettleDetailed",
                timeoutMs = minOf(timeoutMs, 400L).coerceAtLeast(120L)
            )
            backDispatchedForSettle = dismiss.backDispatched
        }
        val effectivePollDelayMs = minOf(settleIntervalMs.coerceAtLeast(8L), 15L)
        val deadline = platform.currentTimeMs() + timeoutMs
        var lastSettlingBounds: RectBounds? = null

        while (true) {
            if (shouldYield()) {
                return LayoutSettleResult(scan = null, failureReason = "Yielded to priority bet execution")
            }
            val scan = platform.scanScreenWithPanel(preferredBetPanelBounds)
            val sessionCtx = sessionContextProvider?.invoke()
            val sessionGamePackage = sessionCtx?.first.orEmpty()
            if (sessionGamePackage.isNotBlank() && scan.gameWindowFound && scan.packageName.isNotBlank()) {
                if (!scan.packageName.equals(sessionGamePackage, ignoreCase = true) &&
                    !scan.gameName.contains(sessionGamePackage, ignoreCase = true) &&
                    !sessionGamePackage.contains(scan.packageName, ignoreCase = true)
                ) {
                    return LayoutSettleResult(
                        scan = null,
                        failureReason = "Game identity changed after keyboard close (${scan.packageName} vs session $sessionGamePackage)"
                    )
                }
            }

            // Always consult live IME window state rather than potentially stale scan.hasImeWindow.
            val imeStillOpen = isImeVisibleAndTrack()
            if (imeStillOpen) {
                // One Back per keyboard event: only retry after the IME has been observed closed since
                // the previous Back (fresh evidence), never merely because this scan loop is running.
                if (!backDispatchedForSettle && imeClosedSinceLastBack) {
                    val retry = dismissKeyboardOnce(
                        sourceFunction = "AutoTouchDriver.closeKeyboardAndWaitLayoutSettleDetailed.retry",
                        timeoutMs = 200L
                    )
                    backDispatchedForSettle = retry.backDispatched
                }
                if (platform.currentTimeMs() >= deadline) {
                    return LayoutSettleResult(
                        scan = null,
                        failureReason = "Keyboard did not close before layout settle timeout"
                    )
                }
                delay(effectivePollDelayMs)
                continue
            }

            val liveBetBounds = scan.betButton?.bounds
            val currentBetOrCalibrated = liveBetBounds
                ?: if (preferredBetPanelBounds != null && !preferredBetPanelBounds.isEmpty && scan.stakeField != null) {
                    preferredBetPanelBounds
                } else {
                    null
                }

            if (currentBetOrCalibrated != null) {
                if (preKeyboardBetBounds != null && liveBetBounds != null &&
                    !boundsWithinTolerance(liveBetBounds, preKeyboardBetBounds, 16)
                ) {
                    // Keyboard dismissal animation may momentarily shift the layout >16px before settling.
                    // Accept once two consecutive post-IME scans agree within 16px, or fail only at deadline.
                    val settledBetweenScans = lastSettlingBounds?.let { prev ->
                        boundsWithinTolerance(liveBetBounds, prev, 16)
                    } == true
                    if (!settledBetweenScans) {
                        lastSettlingBounds = liveBetBounds
                        if (platform.currentTimeMs() >= deadline) {
                            return LayoutSettleResult(
                                scan = null,
                                failureReason = "Bet button moved >16px after keyboard close"
                            )
                        }
                        delay(effectivePollDelayMs)
                        continue
                    }
                }
                return LayoutSettleResult(scan = scan)
            }

            if (platform.currentTimeMs() >= deadline) {
                return LayoutSettleResult(
                    scan = null,
                    failureReason = "Bet button not found after keyboard close"
                )
            }
            delay(effectivePollDelayMs)
        }
    }

    private fun boundsWithinTolerance(a: RectBounds, b: RectBounds, tolerancePx: Int): Boolean {
        return a == b || (
            abs(a.left - b.left) <= tolerancePx &&
                abs(a.top - b.top) <= tolerancePx &&
                abs(a.right - b.right) <= tolerancePx &&
                abs(a.bottom - b.bottom) <= tolerancePx
            )
    }

    private fun findNodeMatchingBounds(
        bounds: RectBounds,
        preferredBetPanelBounds: RectBounds? = null
    ): UiTarget? {
        val scan = platform.scanScreenWithPanel(preferredBetPanelBounds)
        val candidate = scan.stakeField ?: return null
        if (candidate.bounds.overlaps(bounds)) return candidate
        val horizOverlap = (minOf(candidate.bounds.right, bounds.right) -
            maxOf(candidate.bounds.left, bounds.left)).coerceAtLeast(0)
        return if (horizOverlap >= minOf(candidate.bounds.width, bounds.width) / 2 &&
            !candidate.viewId.lowercase().contains("cash")
        ) {
            candidate
        } else {
            null
        }
    }

    private fun recordTap(x: Float, y: Float, timeMs: Long, group: String = "default") {
        synchronized(tapLock) {
            lastTapByGroup[group] = TapStamp(x, y, timeMs)
        }
    }

    companion object {
        private const val IME_DISMISS_BACK_COOLDOWN_MS = 900L

        /**
         * Pure helper based on AutoTouch MacroParser/AutoService exact vs partial match priority.
         */
        fun findBestMatchingTarget(
            targets: List<UiTarget>,
            query: String,
            editableOnly: Boolean = false
        ): UiTarget? {
            val q = query.trim().lowercase()
            var partial: UiTarget? = null
            for (target in targets) {
                if (editableOnly && !target.isEditable) continue
                if (!target.isVisible) continue
                val candidates = listOf(
                    target.text,
                    target.contentDescription,
                    target.hintText,
                    target.viewId
                ).filter { it.isNotBlank() }.map { it.trim().lowercase() }
                if (candidates.any { it == q }) return target
                if (partial == null && candidates.any { it.contains(q) }) partial = target
            }
            return partial
        }
    }
}
