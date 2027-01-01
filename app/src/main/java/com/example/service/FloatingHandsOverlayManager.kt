package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.data.engine.AcoChipState
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutoCashOutEnforcer
import com.example.data.engine.BetLifecycleState
import com.example.data.engine.FloatingHandState
import com.example.data.engine.StakeCalculator
import com.example.data.engine.UiPresentationMapper
import com.example.data.engine.UiSystemState
import com.example.data.engine.UiSystemStateStabilizer
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.CashOutMode
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.GameRecoveryState
import kotlin.math.abs

enum class OverlayTab {
    LIVE,
    STRATEGY,
    SETTINGS
}

/** Everything the floating panel & BET hand show. Built by the accessibility service from engine + settings state. */
data class OverlayInfo(
    val isRunning: Boolean = false,
    val statusLine: String = "Ready",
    val gameLine: String = "",
    val balanceText: String = "--",
    val stakeText: String = "--",
    val baseStakeText: String = "",
    val lossStreak: Int = 0,
    val phaseText: String = "",
    val multiplierText: String = "",
    val latestCrashText: String = "--",
    val monitoredCrashes: Int = 0,
    /** Last results, oldest first: true = win, false = loss. */
    val lastResults: List<Boolean> = emptyList(),
    val handState: FloatingHandState = FloatingHandState.WAITING,
    val betTargetDetected: Boolean = false,
    val handAutoBetEnabled: Boolean = false,
    val keepScreenAwake: Boolean = false,
    /** Stake can be changed only while stopped. */
    val canEditStake: Boolean = true,
    val recordedMultipliers: List<Double> = emptyList(),
    val patternSummary: String = "",
    val isPatternMatched: Boolean = false,
    val isAlarmActive: Boolean = false,
    val activeAlarmTitle: String? = null,
    val afterLossMode: AfterLossMode = AfterLossMode.DOUBLE,
    val bettingMode: BettingMode = BettingMode.USE_STRATEGY_RULES,
    val cashOutTarget: Double = 2.0,
    val customStrategies: List<CustomPatternStrategy> = emptyList(),
    val alarmHighSignalEnabled: Boolean = true,
    val preSignalEnabled: Boolean = true,
    val alertSoundEnabled: Boolean = true,
    val alertVibrationEnabled: Boolean = true,
    val continuousRecoveryPinkAbove10x: Boolean = false,
    val isContinuousRecoveryActive: Boolean = false,
    val continuousRecoveryStrategyName: String? = null,
    val cashOutHandState: FloatingHandState = FloatingHandState.WAITING,
    val cashOutHandStatusText: String = "",
    val cashOutTargetDetected: Boolean = false,
    val cashOutTargetSummary: String = "",
    val timedAutoCashOutEnabled: Boolean = false,
    val timedAutoCashOutSeconds: Double = 6.0,
    val gameAutoCashOutEnabled: Boolean = false,
    val gameAutoCashOutState: SwitchState = SwitchState.UNREADABLE,
    val gameAutoCashOutStatus: AutoCashOutConfigStatus = AutoCashOutConfigStatus.NOT_DETECTED,
    val gameAutoCashOutRequestedTarget: Double? = null,
    val gameAutoCashOutVerifiedTarget: Double? = null,
    val gameAutoCashOutSource: String = "NONE",
    val gameAutoCashOutConfidence: Float = 0f,
    val gameAutoCashOutMessage: String? = null,
    val gameAutoCashOutWarning: String? = null,
    val gameExitAlarmEnabled: Boolean = true,
    val recoveryState: GameRecoveryState = GameRecoveryState.IDLE,
    val serviceConnected: Boolean = true,
    val isScanStale: Boolean = false,
    val lastScanAgeMs: Long = 0L,
    val recoveryDeficitText: String = "",
    val phase: GamePhase = GamePhase.UNKNOWN,
    val betLifecycleState: BetLifecycleState = BetLifecycleState.WAITING_FOR_SIGNAL,
    val monitorStatusLabel: String = "",
    val currentStakeValue: Double = 0.0,
    val baseStakeValue: Double = 0.0,
    val recoveryDeficitValue: Double = 0.0,
    val currency: String = "",
    val debtClearedAtMs: Long = 0L,
    val isHeartbeatActive: Boolean = true,
    val isPausedReconnecting: Boolean = false,
    val isSafetyStopped: Boolean = false
) {
    fun resolvedCashOutMode(): CashOutMode =
        UiPresentationMapper.resolvedMode(gameAutoCashOutEnabled, timedAutoCashOutEnabled)
}

/**
 * The BetManager floating overlay system (TYPE_ACCESSIBILITY_OVERLAY, needs no extra permission):
 *  1) Draggable Floating BET Hand: user drags it over the game's Bet button to detect the target
 *     and run the verified edit-stake + real Bet click flow (or taps it / enables Auto Bet).
 *  2) Draggable Floating CASHOUT Hand: user drags it over the game's Cash Out button to detect/calibrate
 *     cashout coordinates, run Timed Auto Cashout, or tap manually to Cash Out.
 *  3) Compact "BM" Bubble (turns into 1-tap "STOP ALARM" when ringing) / Tabbed Expanded Panel
 *     (Live / Strategy / Settings) so the user never has to leave the game to change Martingale,
 *     strategy rules, alarms, or silence active alarms. Full Screen opens only on explicit tap.
 */
class FloatingHandsOverlayManager(
    private val context: Context,
    private val repository: BetManagerRepository,
    private val onBetHandTapped: () -> Unit,
    private val onBetHandDraggedTo: (RectBounds) -> Unit,
    private val onToggleHandAutoBet: () -> Unit,
    private val onToggleStartStop: () -> Unit,
    private val onStakeStep: (Int) -> Unit,
    private val onOpenApp: () -> Unit,
    private val onExitApp: () -> Unit,
    private val onToggleKeepScreenAwake: () -> Unit = {},
    private val onCancelAlarm: () -> Unit = {},
    private val onSelectAfterLossMode: (AfterLossMode) -> Unit = {},
    private val onSelectBettingMode: (BettingMode) -> Unit = {},
    private val onToggleCustomStrategy: (CustomPatternStrategy, Boolean) -> Unit = { _, _ -> },
    private val onToggleAlarmHighSignal: () -> Unit = {},
    private val onTogglePreSignal: () -> Unit = {},
    private val onToggleAlertSound: () -> Unit = {},
    private val onToggleAlertVibration: () -> Unit = {},
    private val onToggleGameExitAlarm: () -> Unit = {},
    private val onToggleContinuousRecovery: () -> Unit = {},
    private val onToggleGameAutoCashOut: () -> Unit = {},
    private val onSelectCashOutMode: (CashOutMode) -> Unit = {},
    private val onVerifyGameAutoCashOutNow: () -> Unit = {},
    private val onCashOutHandTapped: () -> Unit = {},
    private val onCashOutHandDraggedTo: (RectBounds) -> Unit = {}
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    @Volatile
    private var bubbleView: TextView? = null
    @Volatile
    private var panelView: LinearLayout? = null
    @Volatile
    private var betHandView: TextView? = null
    @Volatile
    private var cashOutHandView: TextView? = null
    @Volatile
    private var cachedOverlayBounds: List<RectBounds> = emptyList()
    private var expanded = false
    private var activeTab = OverlayTab.LIVE
    private var lastInfo = OverlayInfo()
    @Volatile
    private var hasReceivedInfo = false
    /**
     * Authoritative user-controlled visibility state.
     * Only explicit user actions ([hideByUser] / [showByUser] / [hide]) may modify this flag.
     * Service disconnects/rebinds, config changes, OCR, ACO, timers, and errors must NEVER change it.
     */
    @Volatile
    private var userHidden = false
    /** True strictly between [destroyForServiceTeardown] and the next [show] / [showByUser]. */
    @Volatile
    private var serviceTornDown = false
    private var watchdogScheduled = false
    private var attachRetryScheduled = false
    private var attachRetryAttempt = 0
    private val layoutFailureCounts = HashMap<String, Int>()
    private val pendingLayoutRetryRunnables = HashMap<String, Runnable>()
    private var lastTapAtMs = 0L
    private var lastCashOutTapAtMs = 0L
    @Volatile
    var isKeyboardVisibleProvider: () -> Boolean = { false }
    @Volatile
    private var gesturePassThrough = false
    @Volatile
    private var interactionPassThroughMenu = false
    @Volatile
    private var interactionPassThroughBet = false
    @Volatile
    private var interactionPassThroughCashOut = false
    private var bubbleEverAttached = false
    private var panelEverAttached = false
    private var betHandEverAttached = false
    private var cashOutHandEverAttached = false
    @Volatile
    private var isBetHandDragging = false
    private var hideConfirmPending = false
    private var hideConfirmResetRunnable: Runnable? = null
    private val bubbleColorStabilizer = BubbleColorStabilizer()
    private val systemStateColorStabilizer = BubbleSystemColorStabilizer()

    // panel widgets
    private var stopAlarmBannerBtn: TextView? = null
    private var tabLiveBtn: TextView? = null
    private var tabStrategyBtn: TextView? = null
    private var tabSettingsBtn: TextView? = null
    private var liveContainer: LinearLayout? = null
    private var strategyContainer: LinearLayout? = null
    private var settingsContainer: LinearLayout? = null

    // Live tab widgets
    private var primaryStatusBadge: TextView? = null
    private var statusText: TextView? = null
    private var recoveryStripRow: LinearLayout? = null
    private var recoveryStripText: TextView? = null
    private var recoverySideChip: TextView? = null
    private var patternText: TextView? = null
    private var multipliersContainer: LinearLayout? = null
    private var gameText: TextView? = null
    private var crashText: TextView? = null
    private var balanceText: TextView? = null
    private var liveText: TextView? = null
    private var autoCashOutBox: LinearLayout? = null
    private var autoCashOutHeaderText: TextView? = null
    private var autoCashOutDetailText: TextView? = null
    private var timedCashOutStatusText: TextView? = null
    private var resultsText: TextView? = null
    private var betButton: TextView? = null
    private var autoBetButton: TextView? = null
    private var keepAwakeButton: TextView? = null
    private var startStopButton: TextView? = null
    private var stakeMinus: TextView? = null
    private var stakePlus: TextView? = null

    // Strategy tab widgets
    private var modeRulesBtn: TextView? = null
    private var modeEveryRoundBtn: TextView? = null
    private var rulesListLayout: LinearLayout? = null
    private var lastRenderedRulesKey: String = ""

    // Settings tab widgets
    private var lossDoubleBtn: TextView? = null
    private var lossAddBtn: TextView? = null
    private var lossKeepBtn: TextView? = null
    private var settingsStakeSummary: TextView? = null
    private var settingsStakeMinus: TextView? = null
    private var settingsStakePlus: TextView? = null
    private var alarmHighSignalBtn: TextView? = null
    private var preSignalBtn: TextView? = null
    private var alertSoundBtn: TextView? = null
    private var alertVibrateBtn: TextView? = null
    private var exitAlarmBtn: TextView? = null
    private var continuousRecoveryBtn: TextView? = null
    private var cashOutGameAcoBtn: TextView? = null
    private var cashOutTimedBtn: TextView? = null
    private var cashOutManualBtn: TextView? = null
    private var settingsAcoChipText: TextView? = null

    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        val saved = repository.getOverlayPosition(dp(16), dp(140))
        x = saved.first
        y = saved.second
    }

    private val betHandSizePx = dp(60)
    private val betHandLayoutParams = WindowManager.LayoutParams(
        betHandSizePx,
        betHandSizePx,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        val dm = context.resources.displayMetrics
        val defaultX = (dm.widthPixels * 0.72f).toInt()
        val defaultY = (dm.heightPixels * 0.62f).toInt()
        val saved = repository.getBetHandPosition(defaultX, defaultY)
        x = saved.first
        y = saved.second
    }

    private val cashOutHandLayoutParams = WindowManager.LayoutParams(
        betHandSizePx,
        betHandSizePx,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        val dm = context.resources.displayMetrics
        val defaultX = (dm.widthPixels * 0.72f).toInt()
        val defaultY = (dm.heightPixels * 0.44f).toInt()
        val saved = repository.getCashOutHandPosition(defaultX, defaultY)
        x = saved.first
        y = saved.second
    }

    val isVisible: Boolean
        get() = bubbleView != null || panelView != null || betHandView != null || cashOutHandView != null

    val isUserHidden: Boolean
        get() = userHidden

    // ------------------------------------------------------------------ public

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    private fun displaySizePx(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = runCatching { wm.currentWindowMetrics.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun clampMenuPosition(x: Int, y: Int): Pair<Int, Int> {
        val (width, height) = displaySizePx()
        if (width <= 0 || height <= 0) return x to y
        val minVisible = dp(56)
        val maxX = (width - minVisible).coerceAtLeast(0)
        val maxY = (height - minVisible).coerceAtLeast(0)
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    private fun clampHandPosition(x: Int, y: Int): Pair<Int, Int> {
        val (width, height) = displaySizePx()
        if (width <= 0 || height <= 0) return x to y
        val maxX = (width - betHandSizePx).coerceAtLeast(0)
        val maxY = (height - betHandSizePx).coerceAtLeast(0)
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    private fun clampAllPositionsToDisplay() {
        val (mx, my) = clampMenuPosition(layoutParams.x, layoutParams.y)
        layoutParams.x = mx
        layoutParams.y = my

        val (bx, by) = clampHandPosition(betHandLayoutParams.x, betHandLayoutParams.y)
        betHandLayoutParams.x = bx
        betHandLayoutParams.y = by

        val (cx, cy) = clampHandPosition(cashOutHandLayoutParams.x, cashOutHandLayoutParams.y)
        cashOutHandLayoutParams.x = cx
        cashOutHandLayoutParams.y = cy
    }

    private fun wantCashOutHandNow(): Boolean =
        hasReceivedInfo && lastInfo.resolvedCashOutMode() == CashOutMode.TIMED

    private fun isViewMissingOrDetached(view: View?, everAttached: Boolean): Boolean =
        view == null || (everAttached && !view.isAttachedToWindow)

    private fun isViewCorrupted(view: View?): Boolean =
        view != null && (view.visibility != View.VISIBLE || view.alpha < 0.99f)

    private fun hasMissingOrDetachedOverlay(): Boolean {
        val currentMenuView = if (expanded) panelView else bubbleView
        val currentMenuEver = if (expanded) panelEverAttached else bubbleEverAttached
        if (isViewMissingOrDetached(currentMenuView, currentMenuEver) || isViewCorrupted(currentMenuView)) {
            return true
        }
        if (isViewMissingOrDetached(betHandView, betHandEverAttached) || isViewCorrupted(betHandView)) {
            return true
        }
        if (wantCashOutHandNow() &&
            (isViewMissingOrDetached(cashOutHandView, cashOutHandEverAttached) || isViewCorrupted(cashOutHandView))
        ) {
            return true
        }
        return false
    }

    private fun ensureViewVisibleAndOpaque(view: View?) {
        view ?: return
        if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
        if (view.alpha != 1.0f) view.alpha = 1.0f
        if (view === betHandView || view === cashOutHandView) {
            if (view.scaleX != 1.0f) view.scaleX = 1.0f
            if (view.scaleY != 1.0f) view.scaleY = 1.0f
        }
    }

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            watchdogScheduled = false
            if (userHidden || serviceTornDown) return
            if (hasMissingOrDetachedOverlay()) {
                Log.w(TAG, "Watchdog detected missing/detached overlay; reattaching")
                ensureOverlaysAttachedOnMain()
            } else {
                // Heal stale opposite menu view if somehow both remained attached.
                if (expanded && bubbleView != null) {
                    val staleBubble = bubbleView
                    bubbleView = null
                    bubbleEverAttached = false
                    removeViewSafely(staleBubble)
                } else if (!expanded && panelView != null) {
                    removePanelWidgetsAndView(panelView)
                }
            }
            scheduleNextWatchdogTick()
        }
    }

    private val attachRetryRunnable = object : Runnable {
        override fun run() {
            attachRetryScheduled = false
            if (userHidden || serviceTornDown) {
                attachRetryAttempt = 0
                return
            }
            ensureOverlaysAttachedOnMain()
        }
    }

    private fun scheduleNextWatchdogTick() {
        if (userHidden || serviceTornDown || watchdogScheduled) return
        watchdogScheduled = true
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)
    }

    private fun startWatchdog() {
        if (userHidden || serviceTornDown) return
        scheduleNextWatchdogTick()
    }

    private fun stopWatchdogAndRetry() {
        mainHandler.removeCallbacks(watchdogRunnable)
        watchdogScheduled = false
        mainHandler.removeCallbacks(attachRetryRunnable)
        attachRetryScheduled = false
        attachRetryAttempt = 0
        pendingLayoutRetryRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        pendingLayoutRetryRunnables.clear()
        layoutFailureCounts.clear()
    }

    private fun scheduleAttachRecovery(reason: String, immediate: Boolean = false) {
        runOnMain {
            if (userHidden || serviceTornDown) return@runOnMain
            if (immediate) {
                mainHandler.removeCallbacks(attachRetryRunnable)
                attachRetryScheduled = false
                attachRetryAttempt = 0
                attachRetryScheduled = true
                Log.w(TAG, "Scheduling immediate overlay recovery: $reason")
                mainHandler.post(attachRetryRunnable)
                return@runOnMain
            }
            if (attachRetryScheduled) return@runOnMain
            val delayMs = RETRY_BACKOFF_MS[attachRetryAttempt.coerceAtMost(RETRY_BACKOFF_MS.lastIndex)]
            attachRetryAttempt = (attachRetryAttempt + 1).coerceAtMost(RETRY_BACKOFF_MS.lastIndex)
            attachRetryScheduled = true
            Log.w(TAG, "Scheduling overlay attach retry in ${delayMs}ms: $reason")
            mainHandler.postDelayed(attachRetryRunnable, delayMs)
        }
    }

    // Prevent flicker: do NOT remove/reattach overlay views on a single wm.updateViewLayout failure.
    // Retry layout-only on the main thread (up to 2 retries); only tear down and schedule reattach
    // if the view is actually detached or after MAX_CONSECUTIVE_LAYOUT_FAILURES consecutive failures.
    private fun updateViewLayoutSafely(
        view: View?,
        params: WindowManager.LayoutParams,
        label: String
    ): Boolean {
        view ?: return false
        val slotKey = when {
            view === bubbleView -> "bubble"
            view === panelView -> "panel"
            view === betHandView -> "betHand"
            view === cashOutHandView -> "cashOutHand"
            else -> label
        }
        if (!view.isAttachedToWindow) {
            pendingLayoutRetryRunnables.remove(slotKey)?.let { mainHandler.removeCallbacks(it) }
            layoutFailureCounts.remove(slotKey)
            if (!userHidden && !serviceTornDown) {
                scheduleAttachRecovery("detached_before_layout_$label", immediate = true)
            }
            return false
        }
        val result = runCatching { wm.updateViewLayout(view, params) }
        if (result.isSuccess) {
            pendingLayoutRetryRunnables.remove(slotKey)?.let { mainHandler.removeCallbacks(it) }
            layoutFailureCounts.remove(slotKey)
            return true
        }
        val err = result.exceptionOrNull()
        val failures = (layoutFailureCounts[slotKey] ?: 0) + 1
        layoutFailureCounts[slotKey] = failures
        val isActiveView = view === bubbleView || view === panelView || view === betHandView || view === cashOutHandView
        if (!userHidden && !serviceTornDown && isActiveView) {
            val isDetached = !view.isAttachedToWindow
            if (isDetached || failures >= MAX_CONSECUTIVE_LAYOUT_FAILURES) {
                pendingLayoutRetryRunnables.remove(slotKey)?.let { mainHandler.removeCallbacks(it) }
                layoutFailureCounts.remove(slotKey)
                Log.w(TAG, "wm.updateViewLayout failed for $label ($failures/$MAX_CONSECUTIVE_LAYOUT_FAILURES, detached=$isDetached); scheduling recovery", err)
                runOnMain {
                    when {
                        view === bubbleView -> {
                            val stale = bubbleView
                            bubbleView = null
                            bubbleEverAttached = false
                            removeViewSafely(stale)
                        }
                        view === panelView -> removePanelWidgetsAndView(panelView)
                        view === betHandView -> removeBetHand()
                        view === cashOutHandView -> removeCashOutHand()
                    }
                    scheduleAttachRecovery("update_layout_failed_$label", immediate = true)
                }
            } else {
                Log.w(TAG, "wm.updateViewLayout transient failure for $label ($failures/$MAX_CONSECUTIVE_LAYOUT_FAILURES); retrying layout only", err)
                pendingLayoutRetryRunnables.remove(slotKey)?.let { mainHandler.removeCallbacks(it) }
                val retryRunnable = Runnable {
                    pendingLayoutRetryRunnables.remove(slotKey)
                    if (userHidden || serviceTornDown) return@Runnable
                    val stillCurrent = view === bubbleView || view === panelView || view === betHandView || view === cashOutHandView
                    if (stillCurrent) {
                        updateViewLayoutSafely(view, params, label)
                    }
                }
                pendingLayoutRetryRunnables[slotKey] = retryRunnable
                mainHandler.postDelayed(retryRunnable, LAYOUT_RETRY_DELAY_MS)
            }
        }
        return false
    }

    private fun attachStateTracker(
        view: View,
        name: String,
        isCurrentView: () -> Boolean,
        onAttached: () -> Unit
    ) {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (isCurrentView()) {
                    onAttached()
                }
            }

            override fun onViewDetachedFromWindow(v: View) {
                // Only unexpected detachments still match the active slot reference;
                // intentional removals clear the reference BEFORE calling wm.removeView().
                if (isCurrentView() && !userHidden && !serviceTornDown) {
                    Log.w(TAG, "Overlay '$name' unexpectedly detached from WindowManager; reattaching")
                    scheduleAttachRecovery("unexpected_detach_$name", immediate = true)
                }
            }
        })
    }

    private fun isUnexpectedlyDetached(view: View?, everAttached: Boolean): Boolean =
        view != null && everAttached && !view.isAttachedToWindow

    private fun ensureOverlaysAttachedOnMain() {
        if (userHidden || serviceTornDown) return
        clampAllPositionsToDisplay()
        var changed = false
        var anyAttachFailed = false

        val currentMenuView = if (expanded) panelView else bubbleView
        val currentMenuEverAttached = if (expanded) panelEverAttached else bubbleEverAttached
        if (currentMenuView == null || isUnexpectedlyDetached(currentMenuView, currentMenuEverAttached)) {
            if (currentMenuView != null) {
                removeMenuOverlay()
            } else {
                // Clear stale opposite menu view if present without matching state.
                if (expanded && bubbleView != null) {
                    val staleBubble = bubbleView
                    bubbleView = null
                    bubbleEverAttached = false
                    removeViewSafely(staleBubble)
                }
                if (!expanded && panelView != null) {
                    removeMenuOverlay()
                }
            }
            val menuAttached = if (expanded) {
                if (addPanel()) {
                    true
                } else {
                    anyAttachFailed = true
                    addBubble()
                }
            } else {
                addBubble()
            }
            if (!menuAttached) {
                anyAttachFailed = true
            } else {
                changed = true
            }
        } else {
            // Ensure stale opposite menu view cannot coexist.
            if (expanded && bubbleView != null) {
                val staleBubble = bubbleView
                bubbleView = null
                bubbleEverAttached = false
                removeViewSafely(staleBubble)
            } else if (!expanded && panelView != null) {
                removePanelWidgetsAndView(panelView)
            }
            ensureViewVisibleAndOpaque(currentMenuView)
        }

        if (betHandView == null || isUnexpectedlyDetached(betHandView, betHandEverAttached)) {
            if (betHandView != null) removeBetHand()
            if (addBetHand()) {
                changed = true
            } else {
                anyAttachFailed = true
            }
        } else {
            ensureViewVisibleAndOpaque(betHandView)
        }

        if (hasReceivedInfo) {
            val wantCashOut = wantCashOutHandNow()
            val hadCashOut = cashOutHandView != null
            if (wantCashOut) {
                if (cashOutHandView == null || isUnexpectedlyDetached(cashOutHandView, cashOutHandEverAttached)) {
                    if (cashOutHandView != null) removeCashOutHand()
                    if (!addCashOutHand()) {
                        anyAttachFailed = true
                    }
                } else {
                    ensureViewVisibleAndOpaque(cashOutHandView)
                }
            } else if (cashOutHandView != null) {
                removeCashOutHand()
            }
            if (hadCashOut != (cashOutHandView != null)) {
                changed = true
            }
        }

        applyCurrentPassThroughFlagsOnMain()
        if (changed) {
            applyInfo(lastInfo, allowReattach = false)
        }
        refreshOverlayBoundsSnapshot()

        if (anyAttachFailed) {
            scheduleAttachRecovery("add_view_failed", immediate = false)
        } else {
            attachRetryAttempt = 0
            mainHandler.removeCallbacks(attachRetryRunnable)
            attachRetryScheduled = false
        }
        startWatchdog()
    }

    /** Explicit manual user action to show/restore overlays. */
    fun showByUser() {
        runOnMain {
            userHidden = false
            serviceTornDown = false
            ensureOverlaysAttachedOnMain()
        }
    }

    /**
     * Ensures overlays are attached when the user has NOT manually hidden them.
     * Never overrides an explicit [hideByUser] / [hide] choice.
     */
    fun show() {
        runOnMain {
            serviceTornDown = false
            if (userHidden) return@runOnMain
            ensureOverlaysAttachedOnMain()
        }
    }

    /**
     * Ensures overlays remain attached after screen wake, unlock, or display/focus transitions.
     * Never overrides an explicit user hide or active service teardown.
     */
    fun onDisplayOrUserActive() {
        runOnMain {
            if (userHidden || serviceTornDown) return@runOnMain
            ensureOverlaysAttachedOnMain()
        }
    }

    private fun syncCashOutHandVisibility(shouldShowTimed: Boolean) {
        if (userHidden || serviceTornDown || !hasReceivedInfo) return
        val shouldShow = shouldShowTimed && lastInfo.resolvedCashOutMode() == CashOutMode.TIMED
        if (shouldShow) {
            if (cashOutHandView == null || isUnexpectedlyDetached(cashOutHandView, cashOutHandEverAttached)) {
                if (cashOutHandView != null) removeCashOutHand()
                if (addCashOutHand()) {
                    applyCurrentPassThroughFlagsOnMain()
                } else {
                    scheduleAttachRecovery("cashout_add_failed", immediate = false)
                }
            } else {
                ensureViewVisibleAndOpaque(cashOutHandView)
            }
        } else {
            if (cashOutHandView != null) removeCashOutHand()
        }
    }

    /** Explicit manual user action (or explicit EXIT) to hide all overlays. */
    fun hideByUser() {
        runOnMain {
            userHidden = true
            stopWatchdogAndRetry()
            gesturePassThrough = false
            interactionPassThroughMenu = false
            interactionPassThroughBet = false
            interactionPassThroughCashOut = false
            applyKeepScreenAwakeFlag(false)
            removeMenuOverlay()
            removeBetHand()
            removeCashOutHand()
            cachedOverlayBounds = emptyList()
            cachedProtectedControlBounds = emptyList()
        }
    }

    /** Compatibility alias for explicit user hide. */
    fun hide() {
        hideByUser()
    }

    /**
     * Detaches overlay windows strictly for AccessibilityService unbind/destroy teardown.
     * Preserves [userHidden] so overlays automatically re-attach when the service reconnects.
     */
    fun destroyForServiceTeardown() {
        runOnMain {
            serviceTornDown = true
            stopWatchdogAndRetry()
            gesturePassThrough = false
            interactionPassThroughMenu = false
            interactionPassThroughBet = false
            interactionPassThroughCashOut = false
            applyKeepScreenAwakeFlag(false)
            removeMenuOverlay()
            removeBetHand()
            removeCashOutHand()
            cachedOverlayBounds = emptyList()
            cachedProtectedControlBounds = emptyList()
        }
    }

    /** Clamps overlay coordinates to updated display bounds without removing any overlay window. */
    fun onConfigurationChanged() {
        runOnMain {
            clampAllPositionsToDisplay()
            updateViewLayoutSafely(bubbleView, layoutParams, "bubble")
            updateViewLayoutSafely(panelView, layoutParams, "panel")
            updateViewLayoutSafely(betHandView, betHandLayoutParams, "betHand")
            updateViewLayoutSafely(cashOutHandView, cashOutHandLayoutParams, "cashOutHand")
            if (!userHidden && !serviceTornDown) {
                ensureOverlaysAttachedOnMain()
            } else {
                refreshOverlayBoundsSnapshot()
            }
        }
    }

    /** Returns overlay window rectangles overlapping [targetBounds], or all visible overlay bounds when null. */
    fun overlappingBounds(targetBounds: RectBounds?): List<RectBounds> {
        val all = excludedBounds()
        if (targetBounds == null || targetBounds.isEmpty) return all
        return all.filter { it.overlaps(targetBounds) }
    }

    private suspend inline fun <T> onMainSuspend(crossinline block: () -> T): T =
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { block() }
        }

    /**
     * Non-destructive interaction pass-through for [targetBounds] (or all overlays when null).
     * NEVER removes, hides, destroys, or dims overlay windows; only sets [WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE]
     * so game-control interactions underneath proceed unobstructed while overlays stay continuously visible.
     */
    suspend fun hideTemporarilyForBounds(targetBounds: RectBounds?): Boolean {
        return onMainSuspend {
            runCatching {
                fun viewBounds(v: View?): RectBounds? {
                    if (v == null || !v.isAttachedToWindow || v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) {
                        return null
                    }
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    return RectBounds(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
                }
                fun overlapsTarget(b: RectBounds?): Boolean {
                    if (b == null) return false
                    if (targetBounds == null || targetBounds.isEmpty) return true
                    val padded = RectBounds(
                        (targetBounds.left - 6).coerceAtLeast(0),
                        (targetBounds.top - 6).coerceAtLeast(0),
                        targetBounds.right + 6,
                        targetBounds.bottom + 6
                    )
                    return b.overlaps(padded)
                }

                val passThroughAll = targetBounds == null || targetBounds.isEmpty
                val menuView = panelView ?: bubbleView
                if (menuView != null && (passThroughAll || overlapsTarget(viewBounds(menuView)))) {
                    interactionPassThroughMenu = true
                }
                if (betHandView != null && (passThroughAll || overlapsTarget(viewBounds(betHandView)))) {
                    interactionPassThroughBet = true
                }
                if (cashOutHandView != null && (passThroughAll || overlapsTarget(viewBounds(cashOutHandView)))) {
                    interactionPassThroughCashOut = true
                }
                applyCurrentPassThroughFlagsOnMain()
                refreshOverlayBoundsSnapshot()
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Immediately clears non-destructive interaction pass-through flags without waiting for the keyboard
     * and without ever removing or leaving overlays hidden.
     */
    suspend fun restoreAfterInteraction(waitForKeyboardClose: Boolean = true): Boolean {
        return onMainSuspend {
            runCatching {
                interactionPassThroughMenu = false
                interactionPassThroughBet = false
                interactionPassThroughCashOut = false
                applyCurrentPassThroughFlagsOnMain()
                if (!userHidden && !serviceTornDown) {
                    ensureOverlaysAttachedOnMain()
                }
                refreshOverlayBoundsSnapshot()
                true
            }.getOrDefault(false)
        }
    }

    fun asInteractionController(): OverlayInteractionController = object : OverlayInteractionController {
        override fun overlappingBounds(targetBounds: RectBounds?): List<RectBounds> =
            this@FloatingHandsOverlayManager.overlappingBounds(targetBounds)

        override suspend fun hideTemporarily(targetBounds: RectBounds?): Boolean =
            this@FloatingHandsOverlayManager.hideTemporarilyForBounds(targetBounds)

        override suspend fun restoreAfterInteraction(waitForKeyboardClose: Boolean): Boolean =
            this@FloatingHandsOverlayManager.restoreAfterInteraction(waitForKeyboardClose)
    }

    fun setExpanded(value: Boolean) {
        runOnMain {
            if (userHidden || serviceTornDown) {
                expanded = value
                return@runOnMain
            }
            val currentTarget = if (value) panelView else bubbleView
            if (expanded == value && currentTarget != null && !isUnexpectedlyDetached(currentTarget, if (value) panelEverAttached else bubbleEverAttached)) {
                ensureViewVisibleAndOpaque(currentTarget)
                return@runOnMain
            }
            if (bubbleView == null && panelView == null) {
                expanded = value
                ensureOverlaysAttachedOnMain()
                return@runOnMain
            }

            // Capture and add the replacement view BEFORE removing the previous view so a transient
            // WindowManager failure never leaves both bubbleView and panelView null.
            val prevBubble = bubbleView
            val prevPanel = panelView
            val prevExpanded = expanded
            clampAllPositionsToDisplay()
            expanded = value
            val added = if (value) addPanel() else addBubble()
            if (added) {
                if (value) {
                    if (bubbleView === prevBubble) {
                        bubbleView = null
                        bubbleEverAttached = false
                    }
                    removeViewSafely(prevBubble)
                } else {
                    removePanelWidgetsAndView(prevPanel)
                }
                applyCurrentPassThroughFlagsOnMain()
                applyInfo(lastInfo, allowReattach = false)
            } else {
                expanded = prevExpanded
                scheduleAttachRecovery("toggle_expand_failed", immediate = false)
            }
            refreshOverlayBoundsSnapshot()
        }
    }

    private fun applyCurrentPassThroughFlagsOnMain() {
        val menuPassThrough = gesturePassThrough || interactionPassThroughMenu
        val betPassThrough = gesturePassThrough || interactionPassThroughBet
        val cashPassThrough = gesturePassThrough || interactionPassThroughCashOut
        applyPassThroughToView(bubbleView, layoutParams, menuPassThrough)
        applyPassThroughToView(panelView, layoutParams, menuPassThrough)
        applyPassThroughToView(betHandView, betHandLayoutParams, betPassThrough)
        applyPassThroughToView(cashOutHandView, cashOutHandLayoutParams, cashPassThrough)
        betHandView?.apply {
            alpha = 1.0f
            scaleX = 1.0f
            scaleY = 1.0f
        }
        cashOutHandView?.apply {
            alpha = 1.0f
            scaleX = 1.0f
            scaleY = 1.0f
        }
    }

    fun setPassThrough(
        isPassThrough: Boolean,
        betHandDim: Boolean = isPassThrough,
        cashOutHandDim: Boolean = isPassThrough
    ) {
        val applyAction = Runnable {
            gesturePassThrough = isPassThrough
            applyCurrentPassThroughFlagsOnMain()
            refreshOverlayBoundsSnapshot()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyAction.run()
        } else {
            mainHandler.post(applyAction)
        }
    }

    fun update(info: OverlayInfo) {
        val applyUpdate = Runnable {
            hasReceivedInfo = true
            lastInfo = info
            if (userHidden) return@Runnable
            applyInfo(info)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyUpdate.run()
        } else {
            mainHandler.post(applyUpdate)
        }
    }

    private fun applyPassThroughToView(
        view: View?,
        params: WindowManager.LayoutParams,
        isPassThrough: Boolean
    ) {
        if (view == null) return
        val nextFlags = if (isPassThrough) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (params.flags != nextFlags) {
            params.flags = nextFlags
            updateViewLayoutSafely(view, params, "passThrough")
        }
    }

    private fun applyKeepScreenAwakeFlag(enabled: Boolean) {
        applyFlagToWindow(betHandView, betHandLayoutParams, WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, enabled)
        applyFlagToWindow(cashOutHandView, cashOutHandLayoutParams, WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, enabled)
        applyFlagToWindow(bubbleView, layoutParams, WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, enabled)
        applyFlagToWindow(panelView, layoutParams, WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, enabled)
    }

    private fun applyFlagToWindow(
        view: View?,
        params: WindowManager.LayoutParams,
        flag: Int,
        enabled: Boolean
    ) {
        val nextFlags = if (enabled) {
            params.flags or flag
        } else {
            params.flags and flag.inv()
        }
        if (params.flags != nextFlags) {
            params.flags = nextFlags
            if (view != null) {
                updateViewLayoutSafely(view, params, "flag")
            }
        }
    }

    // ------------------------------------------------------------------ building

    private fun stateColor(s: FloatingHandState): Int = when (s) {
        FloatingHandState.READY -> C_GREEN
        FloatingHandState.LOCKED -> C_GREY_DARK
        FloatingHandState.WAITING -> C_AMBER
    }

    private fun flat(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        setStroke(dp(1), stroke)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun button(label: String, fill: Int, textColor: Int, stroke: Int, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(textColor)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = flat(fill, stroke, 10)
            setOnClickListener { onClick() }
        }

    private fun label(textValue: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = textValue
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun menuDragListener(target: View, isBubble: Boolean): View.OnTouchListener {
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        var dragging = false
        val threshold = dp(8).toFloat()
        return View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layoutParams.x; startY = layoutParams.y
                    downX = event.rawX; downY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > threshold || abs(dy) > threshold) dragging = true
                    if (dragging) {
                        val (nx, ny) = clampMenuPosition(startX + dx.toInt(), startY + dy.toInt())
                        layoutParams.x = nx
                        layoutParams.y = ny
                        if (updateViewLayoutSafely(target, layoutParams, if (isBubble) "bubble" else "panel")) {
                            refreshOverlayBoundsSnapshot()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        val (nx, ny) = clampMenuPosition(layoutParams.x, layoutParams.y)
                        layoutParams.x = nx
                        layoutParams.y = ny
                        repository.saveOverlayPosition(layoutParams.x, layoutParams.y)
                        refreshOverlayBoundsSnapshot()
                    } else if (isBubble && lastInfo.isAlarmActive) {
                        onCancelAlarm()
                    } else {
                        setExpanded(!expanded)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val (nx, ny) = clampMenuPosition(layoutParams.x, layoutParams.y)
                        layoutParams.x = nx
                        layoutParams.y = ny
                        repository.saveOverlayPosition(layoutParams.x, layoutParams.y)
                        refreshOverlayBoundsSnapshot()
                    }
                    dragging = false
                    false
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun betHandTouchListener(view: TextView): View.OnTouchListener {
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        var dragging = false
        val threshold = dp(8).toFloat()
        return View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = betHandLayoutParams.x
                    startY = betHandLayoutParams.y
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > threshold || abs(dy) > threshold) {
                        dragging = true
                        isBetHandDragging = true
                    }
                    if (dragging) {
                        val (nx, ny) = clampHandPosition(startX + dx.toInt(), startY + dy.toInt())
                        betHandLayoutParams.x = nx
                        betHandLayoutParams.y = ny
                        if (updateViewLayoutSafely(view, betHandLayoutParams, "betHand")) {
                            refreshOverlayBoundsSnapshot()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    isBetHandDragging = false
                    if (dragging) {
                        val (nx, ny) = clampHandPosition(betHandLayoutParams.x, betHandLayoutParams.y)
                        betHandLayoutParams.x = nx
                        betHandLayoutParams.y = ny
                        repository.saveBetHandPosition(betHandLayoutParams.x, betHandLayoutParams.y)
                        val loc = IntArray(2)
                        val hasLoc = view.isAttachedToWindow &&
                            runCatching { view.getLocationOnScreen(loc) }.isSuccess
                        val left = if (hasLoc) loc[0] else betHandLayoutParams.x
                        val top = if (hasLoc) loc[1] else betHandLayoutParams.y
                        val w = view.width.takeIf { it > 0 } ?: betHandSizePx
                        val h = view.height.takeIf { it > 0 } ?: betHandSizePx
                        refreshOverlayBoundsSnapshot()
                        onBetHandDraggedTo(RectBounds(left, top, left + w, top + h))
                    } else {
                        guardedBetTap(allowWhenReadyOrManual = true)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    isBetHandDragging = false
                    if (dragging) {
                        val (nx, ny) = clampHandPosition(betHandLayoutParams.x, betHandLayoutParams.y)
                        betHandLayoutParams.x = nx
                        betHandLayoutParams.y = ny
                        repository.saveBetHandPosition(betHandLayoutParams.x, betHandLayoutParams.y)
                        refreshOverlayBoundsSnapshot()
                    }
                    false
                }
                else -> false
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun addBetHand(): Boolean {
        val hand = TextView(context).apply {
            text = "BET\nDRAG"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(C_GREEN_DARK)
            gravity = Gravity.CENTER
            visibility = View.VISIBLE
            alpha = 1.0f
            scaleX = 1.0f
            scaleY = 1.0f
            contentDescription = "Floating BET hand. Drag onto game Bet button or tap to bet."
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(C_GREEN_SOFT)
                setStroke(dp(3), C_GREEN)
            }
        }
        hand.setOnTouchListener(betHandTouchListener(hand))
        // Assign active ref BEFORE wm.addView so synchronous onViewAttachedToWindow marks everAttached = true.
        val prevHand = betHandView
        betHandView = hand
        betHandEverAttached = false
        attachStateTracker(
            view = hand,
            name = "betHand",
            isCurrentView = { betHandView === hand },
            onAttached = { betHandEverAttached = true }
        )
        return runCatching { wm.addView(hand, betHandLayoutParams) }
            .onSuccess {
                if (hand.isAttachedToWindow) betHandEverAttached = true
                if (prevHand != null && prevHand !== hand) removeViewSafely(prevHand)
                mainHandler.post { refreshOverlayBoundsSnapshot() }
            }
            .onFailure { err ->
                if (betHandView === hand) {
                    betHandView = prevHand
                    betHandEverAttached = prevHand?.isAttachedToWindow == true
                }
                Log.w(TAG, "Failed to attach BET hand overlay", err)
            }
            .isSuccess
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun cashOutHandTouchListener(view: TextView): View.OnTouchListener {
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        var dragging = false
        val threshold = dp(8).toFloat()
        return View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = cashOutHandLayoutParams.x
                    startY = cashOutHandLayoutParams.y
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > threshold || abs(dy) > threshold) {
                        dragging = true
                    }
                    if (dragging) {
                        val (nx, ny) = clampHandPosition(startX + dx.toInt(), startY + dy.toInt())
                        cashOutHandLayoutParams.x = nx
                        cashOutHandLayoutParams.y = ny
                        if (updateViewLayoutSafely(view, cashOutHandLayoutParams, "cashOutHand")) {
                            refreshOverlayBoundsSnapshot()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        val (nx, ny) = clampHandPosition(cashOutHandLayoutParams.x, cashOutHandLayoutParams.y)
                        cashOutHandLayoutParams.x = nx
                        cashOutHandLayoutParams.y = ny
                        repository.saveCashOutHandPosition(cashOutHandLayoutParams.x, cashOutHandLayoutParams.y)
                        val loc = IntArray(2)
                        val hasLoc = view.isAttachedToWindow &&
                            runCatching { view.getLocationOnScreen(loc) }.isSuccess
                        val left = if (hasLoc) loc[0] else cashOutHandLayoutParams.x
                        val top = if (hasLoc) loc[1] else cashOutHandLayoutParams.y
                        val w = view.width.takeIf { it > 0 } ?: betHandSizePx
                        val h = view.height.takeIf { it > 0 } ?: betHandSizePx
                        refreshOverlayBoundsSnapshot()
                        onCashOutHandDraggedTo(RectBounds(left, top, left + w, top + h))
                    } else {
                        guardedCashOutTap(allowWhenReadyOrManual = true)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val (nx, ny) = clampHandPosition(cashOutHandLayoutParams.x, cashOutHandLayoutParams.y)
                        cashOutHandLayoutParams.x = nx
                        cashOutHandLayoutParams.y = ny
                        repository.saveCashOutHandPosition(cashOutHandLayoutParams.x, cashOutHandLayoutParams.y)
                        refreshOverlayBoundsSnapshot()
                    }
                    dragging = false
                    false
                }
                else -> false
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun addCashOutHand(): Boolean {
        val hand = TextView(context).apply {
            text = "CASH\nDRAG"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(C_INK)
            gravity = Gravity.CENTER
            visibility = View.VISIBLE
            alpha = 1.0f
            scaleX = 1.0f
            scaleY = 1.0f
            contentDescription = "Floating CASHOUT hand. Drag onto game Cash Out button or tap to cash out."
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(C_PANEL)
                setStroke(dp(3), C_AMBER)
            }
        }
        hand.setOnTouchListener(cashOutHandTouchListener(hand))
        val prevHand = cashOutHandView
        cashOutHandView = hand
        cashOutHandEverAttached = false
        attachStateTracker(
            view = hand,
            name = "cashOutHand",
            isCurrentView = { cashOutHandView === hand },
            onAttached = { cashOutHandEverAttached = true }
        )
        return runCatching { wm.addView(hand, cashOutHandLayoutParams) }
            .onSuccess {
                if (hand.isAttachedToWindow) cashOutHandEverAttached = true
                if (prevHand != null && prevHand !== hand) removeViewSafely(prevHand)
                mainHandler.post { refreshOverlayBoundsSnapshot() }
            }
            .onFailure { err ->
                if (cashOutHandView === hand) {
                    cashOutHandView = prevHand
                    cashOutHandEverAttached = prevHand?.isAttachedToWindow == true
                }
                Log.w(TAG, "Failed to attach CASHOUT hand overlay", err)
            }
            .isSuccess
    }

    @SuppressLint("SetTextI18n")
    private fun addBubble(): Boolean {
        val bubble = TextView(context).apply {
            text = "BM"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(C_INK)
            gravity = Gravity.CENTER
            visibility = View.VISIBLE
            alpha = 1.0f
            minWidth = dp(54)
            minHeight = dp(54)
            contentDescription = "BetManager overlay menu"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(C_PANEL)
                setStroke(dp(3), C_AMBER)
            }
        }
        bubble.setOnTouchListener(menuDragListener(bubble, isBubble = true))
        val prevBubble = bubbleView
        bubbleView = bubble
        bubbleEverAttached = false
        attachStateTracker(
            view = bubble,
            name = "bubble",
            isCurrentView = { bubbleView === bubble },
            onAttached = { bubbleEverAttached = true }
        )
        return runCatching { wm.addView(bubble, layoutParams) }
            .onSuccess {
                if (bubble.isAttachedToWindow) bubbleEverAttached = true
                if (prevBubble != null && prevBubble !== bubble) removeViewSafely(prevBubble)
                mainHandler.post { refreshOverlayBoundsSnapshot() }
            }
            .onFailure { err ->
                if (bubbleView === bubble) {
                    bubbleView = prevBubble
                    bubbleEverAttached = prevBubble?.isAttachedToWindow == true
                }
                Log.w(TAG, "Failed to attach BM bubble overlay", err)
            }
            .isSuccess
    }

    @SuppressLint("SetTextI18n")
    private fun addPanel(): Boolean {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = flat(C_PANEL, C_BORDER, 18)
            minimumWidth = dp(304)
        }

        // Top drag header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = label("BetManager", 15f, C_INK, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val collapse = button("Hide", C_SOFT, C_INK, C_BORDER) {} .apply {
            minHeight = dp(34)
            textSize = 11f
            contentDescription = "Hide overlay (long press or tap twice to confirm)"
            setOnClickListener {
                if (hideConfirmPending) {
                    hideConfirmResetRunnable?.let { mainHandler.removeCallbacks(it) }
                    hideConfirmResetRunnable = null
                    hideConfirmPending = false
                    setExpanded(false)
                } else {
                    hideConfirmPending = true
                    text = "Confirm?"
                    setTextColor(C_RED_DARK)
                    background = flat(C_RED_SOFT, C_RED_DARK, 10)
                    hideConfirmResetRunnable?.let { mainHandler.removeCallbacks(it) }
                    val reset = Runnable {
                        hideConfirmPending = false
                        text = "Hide"
                        setTextColor(C_INK)
                        background = flat(C_SOFT, C_BORDER, 10)
                    }
                    hideConfirmResetRunnable = reset
                    mainHandler.postDelayed(reset, 2_500L)
                }
            }
            setOnLongClickListener {
                hideConfirmResetRunnable?.let { mainHandler.removeCallbacks(it) }
                hideConfirmResetRunnable = null
                hideConfirmPending = false
                setExpanded(false)
                true
            }
        }
        header.addView(title)
        header.addView(collapse)
        header.setOnTouchListener(menuDragListener(panel, isBubble = false))
        title.setOnTouchListener(menuDragListener(panel, isBubble = false))
        panel.addView(header)

        // Urgent STOP ALARM button directly on overlay main screen (shown when alarm is ringing)
        stopAlarmBannerBtn = button("🔔 STOP ALARM NOW", C_RED_DARK, 0xFFFFFFFF.toInt(), C_RED_DARK) {
            onCancelAlarm()
        }.apply {
            textSize = 13f
            minHeight = dp(44)
            contentDescription = "Cancel and silence active alarm"
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }
        panel.addView(stopAlarmBannerBtn)

        // Tab switcher strip: Live | Strategy | Settings
        val tabRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(6))
        }
        tabLiveBtn = button("Live", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            activeTab = OverlayTab.LIVE
            applyTabVisibility()
        }
        tabStrategyBtn = button("Strategy", C_SOFT, C_INK, C_BORDER) {
            activeTab = OverlayTab.STRATEGY
            applyTabVisibility()
        }
        tabSettingsBtn = button("Settings", C_SOFT, C_INK, C_BORDER) {
            activeTab = OverlayTab.SETTINGS
            applyTabVisibility()
        }
        tabRow.addView(tabLiveBtn, weightParams(end = 3))
        tabRow.addView(tabStrategyBtn, weightParams(start = 3, end = 3))
        tabRow.addView(tabSettingsBtn, weightParams(start = 3))
        panel.addView(tabRow)

        // ------------------ LIVE TAB ------------------
        val liveTab = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val statusHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(2))
        }
        primaryStatusBadge = label("STOPPED", 11f, C_GREY_DARK, bold = true).apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = flat(C_SOFT, C_GREY_DARK, 50)
        }
        statusText = label("Tap Start to monitor", 12f, C_INK_SOFT).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        statusHeaderRow.addView(primaryStatusBadge)
        statusHeaderRow.addView(statusText)

        // Shared Recovery Strip: Base -> Next, Losses, Debt (+ side chip; never overwrites pattern)
        recoveryStripRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = flat(C_SOFT, C_BORDER, 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(2)
            }
        }
        recoveryStripText = label("Base -- → Next --  L:0  Debt 0", 10.5f, C_INK, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        recoverySideChip = label("Cont. rec.", 9.5f, C_GREEN_DARK, bold = true).apply {
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = flat(C_GREEN_SOFT, C_GREEN, 50)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
        }
        recoveryStripRow?.addView(recoveryStripText)
        recoveryStripRow?.addView(recoverySideChip)

        patternText = label("Pattern: Waiting for data", 12f, C_INK, bold = true).apply {
            setPadding(0, dp(3), 0, dp(2))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        multipliersContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(4))
        }
        gameText = label("", 11f, C_INK_SOFT)
        crashText = label("Crash --   Tracked: 0", 12f, C_INK, bold = true)
        balanceText = label("Balance --", 12f, C_INK_SOFT)
        liveText = label("", 11f, C_INK_SOFT)
        autoCashOutBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = flat(C_SOFT, C_BORDER, 8)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(2)
            }
            setOnClickListener { onVerifyGameAutoCashOutNow() }
        }
        autoCashOutHeaderText = label("ACO: Setup…", 11f, C_INK, bold = true).apply {
            maxLines = 1
        }
        autoCashOutDetailText = label("", 10f, C_INK_SOFT).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        autoCashOutBox?.addView(autoCashOutHeaderText)
        autoCashOutBox?.addView(autoCashOutDetailText)
        timedCashOutStatusText = label("", 11f, C_INK_SOFT).apply {
            setPadding(0, dp(2), 0, dp(2))
            maxLines = 1
            visibility = View.GONE
        }
        resultsText = label("", 12f, C_INK).apply { setPadding(0, dp(2), 0, dp(8)) }
        listOf(
            statusHeaderRow,
            recoveryStripRow,
            patternText,
            multipliersContainer,
            gameText,
            crashText,
            balanceText,
            liveText,
            autoCashOutBox,
            timedCashOutStatusText,
            resultsText
        ).forEach {
            liveTab.addView(it)
        }

        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        betButton = button("BET", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            guardedBetTap(allowWhenReadyOrManual = true)
        }
        autoBetButton = button("Auto: OFF", C_SOFT, C_INK, C_BORDER) {
            onToggleHandAutoBet()
        }
        row1.addView(betButton, weightParams(end = 4))
        row1.addView(autoBetButton, weightParams(start = 4))
        liveTab.addView(row1)

        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        startStopButton = button("Start", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) { onToggleStartStop() }
        stakeMinus = button("-", C_SOFT, C_INK, C_BORDER) { onStakeStep(-1) }
        stakePlus = button("+", C_SOFT, C_INK, C_BORDER) { onStakeStep(1) }
        row2.addView(startStopButton, weightParams(end = 4))
        row2.addView(stakeMinus, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4) })
        row2.addView(stakePlus, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
        liveTab.addView(row2)

        val row3 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        keepAwakeButton = button("Awake: OFF", C_SOFT, C_INK, C_BORDER) {
            onToggleKeepScreenAwake()
        }.apply {
            contentDescription = "Toggle never sleep keep screen on"
        }
        val fullScreenBtn = button("Full Screen", C_SOFT, C_INK, C_BORDER) { onOpenApp() }.apply {
            contentDescription = "Open full screen BetManager app"
        }
        val exitBtn = button("EXIT", C_RED_SOFT, C_RED_DARK, C_RED_DARK) { onExitApp() }.apply {
            contentDescription = "Exit BetManager and clear all activities"
        }
        row3.addView(keepAwakeButton, weightParams(end = 3))
        row3.addView(fullScreenBtn, weightParams(start = 3, end = 3))
        row3.addView(exitBtn, weightParams(start = 3))
        liveTab.addView(row3)

        liveContainer = liveTab
        panel.addView(liveTab)

        // ------------------ STRATEGY TAB ------------------
        val stratTab = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        stratTab.addView(label("BETTING MODE", 11f, C_INK_SOFT, bold = true).apply {
            setPadding(0, dp(4), 0, dp(4))
        })
        val modeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        modeRulesBtn = button("Use Rules", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            onSelectBettingMode(BettingMode.USE_STRATEGY_RULES)
        }
        modeEveryRoundBtn = button("Every Round", C_SOFT, C_INK, C_BORDER) {
            onSelectBettingMode(BettingMode.BET_EVERY_ROUND)
        }
        modeRow.addView(modeRulesBtn, weightParams(end = 4))
        modeRow.addView(modeEveryRoundBtn, weightParams(start = 4))
        stratTab.addView(modeRow)

        stratTab.addView(label("USER STRATEGIES (TAP TO TOGGLE)", 11f, C_INK_SOFT, bold = true).apply {
            setPadding(0, dp(10), 0, dp(4))
        })
        val rulesList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val rulesScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(180)
            )
            addView(rulesList)
        }
        rulesListLayout = rulesList
        stratTab.addView(rulesScroll)

        strategyContainer = stratTab
        panel.addView(stratTab)

        // ------------------ SETTINGS TAB ------------------
        val setTab = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        setTab.addView(label("AFTER A LOSS (MARTINGALE)", 11f, C_INK_SOFT, bold = true).apply {
            setPadding(0, dp(4), 0, dp(4))
        })
        val lossRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        lossDoubleBtn = button("Double (2x)", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            onSelectAfterLossMode(AfterLossMode.DOUBLE)
        }
        lossAddBtn = button("Add (+)", C_SOFT, C_INK, C_BORDER) {
            onSelectAfterLossMode(AfterLossMode.ADD)
        }
        lossKeepBtn = button("Keep (None)", C_SOFT, C_INK, C_BORDER) {
            onSelectAfterLossMode(AfterLossMode.KEEP)
        }
        lossRow.addView(lossDoubleBtn, weightParams(end = 3))
        lossRow.addView(lossAddBtn, weightParams(start = 3, end = 3))
        lossRow.addView(lossKeepBtn, weightParams(start = 3))
        setTab.addView(lossRow)

        setTab.addView(label("BASE STAKE", 11f, C_INK_SOFT, bold = true).apply {
            setPadding(0, dp(10), 0, dp(4))
        })
        val stakeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        settingsStakeSummary = label("--", 13f, C_INK, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        settingsStakeMinus = button("-", C_SOFT, C_INK, C_BORDER) { onStakeStep(-1) }
        settingsStakePlus = button("+", C_SOFT, C_INK, C_BORDER) { onStakeStep(1) }
        stakeRow.addView(settingsStakeSummary)
        stakeRow.addView(settingsStakeMinus, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4) })
        stakeRow.addView(settingsStakePlus, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
        setTab.addView(stakeRow)

        setTab.addView(label("PATTERN ALARMS & NOTIFICATIONS", 11f, C_INK_SOFT, bold = true).apply {
            setPadding(0, dp(10), 0, dp(4))
        })
        val alertRow1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        alarmHighSignalBtn = button("Alarm: ON", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            onToggleAlarmHighSignal()
        }
        preSignalBtn = button("Pre-Sig: ON", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            onTogglePreSignal()
        }
        alertRow1.addView(alarmHighSignalBtn, weightParams(end = 4))
        alertRow1.addView(preSignalBtn, weightParams(start = 4))
        setTab.addView(alertRow1)

        val alertRow2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        alertSoundBtn = button("Sound: ON", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            onToggleAlertSound()
        }
        alertVibrateBtn = button("Vibrate: ON", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            onToggleAlertVibration()
        }
        alertRow2.addView(alertSoundBtn, weightParams(end = 4))
        alertRow2.addView(alertVibrateBtn, weightParams(start = 4))
        setTab.addView(alertRow2)

        exitAlarmBtn = button("Game Exit Alarm: ON", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            onToggleGameExitAlarm()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        setTab.addView(exitAlarmBtn)

        setTab.addView(label("CONTINUOUS RECOVERY (PINK & ABOVE 10x)", 11f, C_INK_SOFT, bold = true).apply {
            setPadding(0, dp(10), 0, dp(4))
        })
        continuousRecoveryBtn = button("Continuous Recovery (Pink/10x): OFF", C_SOFT, C_INK, C_BORDER) {
            onToggleContinuousRecovery()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        setTab.addView(continuousRecoveryBtn)

        setTab.addView(label("CASH-OUT MODE (EXCLUSIVE)", 11f, C_INK_SOFT, bold = true).apply {
            setPadding(0, dp(10), 0, dp(4))
        })
        val cashOutModeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        cashOutGameAcoBtn = button("Game ACO", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK) {
            onSelectCashOutMode(CashOutMode.GAME_ACO)
        }
        cashOutTimedBtn = button("Timed", C_SOFT, C_INK, C_BORDER) {
            onSelectCashOutMode(CashOutMode.TIMED)
        }
        cashOutManualBtn = button("Manual", C_SOFT, C_INK, C_BORDER) {
            onSelectCashOutMode(CashOutMode.MANUAL)
        }
        cashOutModeRow.addView(cashOutGameAcoBtn, weightParams(end = 3))
        cashOutModeRow.addView(cashOutTimedBtn, weightParams(start = 3, end = 3))
        cashOutModeRow.addView(cashOutManualBtn, weightParams(start = 3))
        setTab.addView(cashOutModeRow)

        settingsAcoChipText = label("ACO: Off", 11f, C_INK_SOFT, bold = true).apply {
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = flat(C_SOFT, C_BORDER, 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            setOnClickListener {
                if (lastInfo.resolvedCashOutMode() == CashOutMode.GAME_ACO) {
                    onVerifyGameAutoCashOutNow()
                }
            }
        }
        setTab.addView(settingsAcoChipText)

        val fullFromSettings = button("Open Full Screen Settings", C_SOFT, C_INK, C_BORDER) {
            onOpenApp()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        setTab.addView(fullFromSettings)

        settingsContainer = setTab
        panel.addView(setTab)

        val prevPanel = panelView
        panelView = panel
        panelEverAttached = false
        attachStateTracker(
            view = panel,
            name = "panel",
            isCurrentView = { panelView === panel },
            onAttached = { panelEverAttached = true }
        )
        return runCatching { wm.addView(panel, layoutParams) }
            .onSuccess {
                if (panel.isAttachedToWindow) panelEverAttached = true
                if (prevPanel != null && prevPanel !== panel) removeViewSafely(prevPanel)
                lastRenderedRulesKey = ""
                applyTabVisibility()
                mainHandler.post { refreshOverlayBoundsSnapshot() }
            }
            .onFailure { err ->
                if (panelView === panel) {
                    panelView = prevPanel
                    panelEverAttached = prevPanel?.isAttachedToWindow == true
                    if (prevPanel == null) {
                        clearPanelWidgetRefs()
                    }
                }
                Log.w(TAG, "Failed to attach expanded panel overlay", err)
            }
            .isSuccess
    }

    private fun applyTabVisibility() {
        liveContainer?.visibility = if (activeTab == OverlayTab.LIVE) View.VISIBLE else View.GONE
        strategyContainer?.visibility = if (activeTab == OverlayTab.STRATEGY) View.VISIBLE else View.GONE
        settingsContainer?.visibility = if (activeTab == OverlayTab.SETTINGS) View.VISIBLE else View.GONE

        stylePillButton(tabLiveBtn, activeTab == OverlayTab.LIVE)
        stylePillButton(tabStrategyBtn, activeTab == OverlayTab.STRATEGY)
        stylePillButton(tabSettingsBtn, activeTab == OverlayTab.SETTINGS)
    }

    private fun stylePillButton(btn: TextView?, active: Boolean) {
        btn ?: return
        if (active) {
            btn.setTextColor(C_GREEN_DARK)
            btn.background = flat(C_GREEN_SOFT, C_GREEN_DARK, 10)
        } else {
            btn.setTextColor(C_INK)
            btn.background = flat(C_SOFT, C_BORDER, 10)
        }
    }

    private fun weightParams(start: Int = 0, end: Int = 0) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(start)
            marginEnd = dp(end)
        }

    private fun guardedBetTap(allowWhenReadyOrManual: Boolean = false) {
        val now = System.currentTimeMillis()
        val canTap = allowWhenReadyOrManual || lastInfo.handState == FloatingHandState.READY
        if (canTap && now - lastTapAtMs > 650L) {
            lastTapAtMs = now
            onBetHandTapped()
        }
    }

    private fun guardedCashOutTap(allowWhenReadyOrManual: Boolean = false) {
        val now = System.currentTimeMillis()
        val canTap = allowWhenReadyOrManual || lastInfo.cashOutHandState == FloatingHandState.READY
        if (canTap && now - lastCashOutTapAtMs > 400L) {
            lastCashOutTapAtMs = now
            onCashOutHandTapped()
        }
    }

    private fun removeViewSafely(view: View?) {
        view ?: return
        runCatching { wm.removeView(view) }
    }

    private fun clearPanelWidgetRefs() {
        stopAlarmBannerBtn = null
        tabLiveBtn = null; tabStrategyBtn = null; tabSettingsBtn = null
        liveContainer = null; strategyContainer = null; settingsContainer = null
        primaryStatusBadge = null; statusText = null
        recoveryStripRow = null; recoveryStripText = null; recoverySideChip = null
        patternText = null; multipliersContainer = null
        gameText = null; crashText = null; balanceText = null
        liveText = null; autoCashOutBox = null; autoCashOutHeaderText = null
        autoCashOutDetailText = null; timedCashOutStatusText = null
        resultsText = null; betButton = null; autoBetButton = null
        keepAwakeButton = null; startStopButton = null; stakeMinus = null; stakePlus = null
        modeRulesBtn = null; modeEveryRoundBtn = null; rulesListLayout = null
        lossDoubleBtn = null; lossAddBtn = null; lossKeepBtn = null
        settingsStakeSummary = null; settingsStakeMinus = null; settingsStakePlus = null
        alarmHighSignalBtn = null; preSignalBtn = null; alertSoundBtn = null; alertVibrateBtn = null
        exitAlarmBtn = null
        continuousRecoveryBtn = null
        cashOutGameAcoBtn = null; cashOutTimedBtn = null; cashOutManualBtn = null
        settingsAcoChipText = null
        hideConfirmResetRunnable?.let { mainHandler.removeCallbacks(it) }
        hideConfirmResetRunnable = null
        hideConfirmPending = false
        lastRenderedRulesKey = ""
    }

    private fun removePanelWidgetsAndView(panelToRemove: LinearLayout?) {
        val wasCurrent = panelView === panelToRemove
        if (wasCurrent) {
            panelView = null
            panelEverAttached = false
            clearPanelWidgetRefs()
        }
        // Clear active reference BEFORE wm.removeView so synchronous onViewDetachedFromWindow
        // does not mistake intentional removal for unexpected detachment.
        removeViewSafely(panelToRemove)
    }

    private fun removeMenuOverlay() {
        val oldBubble = bubbleView
        bubbleView = null
        bubbleEverAttached = false
        removeViewSafely(oldBubble)
        removePanelWidgetsAndView(panelView)
        refreshOverlayBoundsSnapshot()
    }

    private fun removeBetHand() {
        val oldBet = betHandView
        betHandView = null
        betHandEverAttached = false
        removeViewSafely(oldBet)
        refreshOverlayBoundsSnapshot()
    }

    private fun removeCashOutHand() {
        val oldCashOut = cashOutHandView
        cashOutHandView = null
        cashOutHandEverAttached = false
        removeViewSafely(oldCashOut)
        refreshOverlayBoundsSnapshot()
    }

    // ------------------------------------------------------------------ updating

    @SuppressLint("SetTextI18n")
    private fun applyInfo(info: OverlayInfo, allowReattach: Boolean = true) {
        if (allowReattach && !userHidden && !serviceTornDown && hasReceivedInfo) {
            if (hasMissingOrDetachedOverlay()) {
                ensureOverlaysAttachedOnMain()
            }
        }
        val cashOutMode = info.resolvedCashOutMode()
        val acoChip = UiPresentationMapper.mapAcoChip(
            enabled = cashOutMode == CashOutMode.GAME_ACO,
            status = info.gameAutoCashOutStatus,
            switchState = info.gameAutoCashOutState,
            requestedTarget = info.gameAutoCashOutRequestedTarget,
            verifiedTarget = info.gameAutoCashOutVerifiedTarget,
            warning = info.gameAutoCashOutWarning
        )
        val safetyStoppedNow = info.isSafetyStopped || UiPresentationMapper.isSafetyStopped(info.monitorStatusLabel, info.statusLine)
        val isOperationallyActive = UiPresentationMapper.isOperationallyActive(
            serviceConnected = info.serviceConnected,
            isRunning = info.isRunning,
            isHeartbeatActive = info.isHeartbeatActive,
            isSafetyStopped = safetyStoppedNow,
            isPausedReconnecting = info.isPausedReconnecting
        )
        val rawUiSystemState = UiPresentationMapper.resolveSystemState(
            serviceConnected = info.serviceConnected,
            isRunning = info.isRunning,
            isAlarmActive = info.isAlarmActive,
            isSafetyStopped = safetyStoppedNow,
            recoveryState = info.recoveryState,
            cashOutMode = cashOutMode,
            acoChipState = acoChip.state,
            inRound = UiPresentationMapper.isInRound(info.phase, info.betLifecycleState),
            isHeartbeatActive = info.isHeartbeatActive,
            isPausedReconnecting = info.isPausedReconnecting
        )
        val nowMs = System.currentTimeMillis()
        val uiSystemState = systemStateColorStabilizer.resolveState(info, rawUiSystemState, acoChip, nowMs)
        val debtJustCleared = info.debtClearedAtMs > 0L && (nowMs - info.debtClearedAtMs) in 0L..12_000L &&
            info.lossStreak == 0 && info.recoveryDeficitValue <= 0.01
        val shortSubtitle = UiPresentationMapper.resolveShortSubtitle(
            uiState = uiSystemState,
            isAlarmActive = info.isAlarmActive,
            activeAlarmTitle = info.activeAlarmTitle,
            acoPresentation = acoChip,
            rawStatusLine = info.statusLine,
            isScanStale = info.isScanStale,
            lastScanAgeMs = info.lastScanAgeMs,
            debtJustCleared = debtJustCleared,
            isRunning = info.isRunning,
            isHeartbeatActive = info.isHeartbeatActive,
            handAutoBetEnabled = info.handAutoBetEnabled
        )
        val bubbleStrokeColor = uiSystemState.colorArgb

        if (hasReceivedInfo && !userHidden && (betHandView != null || bubbleView != null || panelView != null)) {
            syncCashOutHandVisibility(cashOutMode == CashOutMode.TIMED)
        }
        applyKeepScreenAwakeFlag(info.keepScreenAwake)

        bubbleView?.apply {
            if (info.isAlarmActive) {
                text = "STOP\nALARM"
                textSize = 10f
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(C_RED_DARK)
                    setStroke(dp(3), C_RED_SOFT)
                }
            } else {
                text = "BM"
                textSize = 14f
                setTextColor(C_INK)
                contentDescription = "BetManager: ${uiSystemState.label}"
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(C_PANEL)
                    setStroke(dp(3), bubbleStrokeColor)
                }
            }
        }

        betHandView?.apply {
            val (fill, stroke, textCol) = when {
                info.handState == FloatingHandState.LOCKED -> Triple(C_SOFT, C_GREY_DARK, C_INK_SOFT)
                info.handState == FloatingHandState.READY -> Triple(C_GREEN_SOFT, C_GREEN, C_GREEN_DARK)
                info.handAutoBetEnabled && isOperationallyActive && info.betTargetDetected -> Triple(C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK)
                info.betTargetDetected -> Triple(C_PANEL, C_GREEN, C_INK)
                else -> Triple(C_PANEL, C_AMBER, C_INK)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
                setStroke(dp(3), stroke)
            }
            setTextColor(textCol)
            val shortStake = shortStakeAmount(info.stakeText)
            text = when (info.handState) {
                FloatingHandState.LOCKED -> if (shortStake.isNotBlank()) "LOCK\n$shortStake" else "BET\nLOCK"
                else -> if (shortStake.isNotBlank()) "BET\n$shortStake" else "BET"
            }
        }

        cashOutHandView?.apply {
            val secLabel = if (info.timedAutoCashOutSeconds % 1.0 == 0.0) {
                info.timedAutoCashOutSeconds.toInt().toString()
            } else {
                info.timedAutoCashOutSeconds.toString()
            }
            val (fill, stroke, textCol) = when {
                info.cashOutHandState == FloatingHandState.LOCKED -> Triple(C_SOFT, C_GREY_DARK, C_INK_SOFT)
                info.cashOutHandState == FloatingHandState.READY -> Triple(C_GREEN_SOFT, C_GREEN, C_GREEN_DARK)
                info.timedAutoCashOutEnabled && info.cashOutTargetDetected -> Triple(C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_DARK)
                info.cashOutTargetDetected -> Triple(C_PANEL, C_GREEN, C_INK)
                else -> Triple(C_PANEL, C_AMBER, C_INK)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
                setStroke(dp(3), stroke)
            }
            setTextColor(textCol)
            text = when (info.cashOutHandState) {
                FloatingHandState.LOCKED -> "CASH\nLOCK"
                FloatingHandState.READY -> if (info.timedAutoCashOutEnabled) "CASH\n${secLabel}s" else "CASH\nTAP"
                FloatingHandState.WAITING -> when {
                    info.timedAutoCashOutEnabled && info.cashOutTargetDetected -> "AUTO\n${secLabel}s"
                    info.cashOutTargetDetected -> "CASH\nWAIT"
                    else -> "CASH\nDRAG"
                }
            }
        }

        if (panelView == null) return

        stopAlarmBannerBtn?.apply {
            visibility = if (info.isAlarmActive) View.VISIBLE else View.GONE
            text = if (!info.activeAlarmTitle.isNullOrBlank()) {
                "🔇 STOP ALARM"
            } else {
                "🔔 STOP ALARM NOW"
            }
        }

        // Live Tab — unified primary state badge + short subtitle
        val stateTint = uiSystemState.colorArgb
        primaryStatusBadge?.apply {
            text = if (info.isAlarmActive) "STOP ALARM" else uiSystemState.label.uppercase()
            setTextColor(stateTint)
            background = flat(withAlpha(stateTint, 0x24), stateTint, 50)
        }
        statusText?.apply {
            text = shortSubtitle
            setTextColor(if (info.isScanStale) C_AMBER else C_INK_SOFT)
        }

        // Shared Recovery Strip (+ small Cont. rec. / Debt cleared side chip — NEVER replaces patternText)
        val hasNumericValues = info.baseStakeValue > 0.0 || info.currentStakeValue > 0.0
        val stripText = if (hasNumericValues) {
            UiPresentationMapper.buildRecoveryStrip(
                baseStake = info.baseStakeValue,
                nextStake = info.currentStakeValue,
                consecutiveLosses = info.lossStreak,
                recoveryDeficit = info.recoveryDeficitValue,
                currency = info.currency,
                debtJustCleared = debtJustCleared
            ).toOverlayLine()
        } else {
            val baseStr = info.baseStakeText.ifBlank { info.stakeText }
            val debtStr = info.recoveryDeficitText.ifBlank { "0" }
            "Base $baseStr → Next ${info.stakeText}  L:${info.lossStreak}  Debt $debtStr"
        }
        val hasDebt = info.recoveryDeficitValue > 0.01 || info.recoveryDeficitText.isNotBlank()
        recoveryStripRow?.background = flat(
            when {
                debtJustCleared -> C_GREEN_SOFT
                else -> C_SOFT
            },
            when {
                debtJustCleared -> C_GREEN
                hasDebt -> C_AMBER
                else -> C_BORDER
            },
            8
        )
        recoveryStripText?.apply {
            text = stripText
            setTextColor(if (debtJustCleared) C_GREEN_DARK else C_INK)
        }
        recoverySideChip?.apply {
            when {
                debtJustCleared -> {
                    visibility = View.VISIBLE
                    text = "Debt cleared"
                    setTextColor(C_GREEN_DARK)
                    background = flat(C_GREEN_SOFT, C_GREEN, 50)
                }
                info.continuousRecoveryPinkAbove10x -> {
                    visibility = View.VISIBLE
                    val active = info.isContinuousRecoveryActive
                    text = if (active) "Cont. rec. ON" else "Cont. rec."
                    setTextColor(if (active) C_AMBER else C_GREEN_DARK)
                    background = flat(
                        if (active) withAlpha(C_AMBER, 0x26) else C_GREEN_SOFT,
                        if (active) C_AMBER else C_GREEN,
                        50
                    )
                }
                else -> visibility = View.GONE
            }
        }

        // Pattern line ALWAYS displays pattern summary (never stolen by continuous recovery)
        patternText?.apply {
            text = info.patternSummary.ifBlank { "Pattern: Waiting for data" }
            setTextColor(if (info.isPatternMatched) C_GREEN_DARK else C_INK)
        }
        multipliersContainer?.apply {
            removeAllViews()
            val recent = info.recordedMultipliers.take(5)
            if (recent.isEmpty()) {
                addView(label("No recorded crashes", 11f, C_INK_SOFT))
            } else {
                recent.forEach { mult ->
                    val (fill, stroke, textCol) = when {
                        mult < 2.0 -> Triple(0xFFD8E4F0.toInt(), 0xFF5B88C4.toInt(), 0xFF1C4278.toInt())
                        mult < 10.0 -> Triple(0xFFE8DCF0.toInt(), 0xFF9668B8.toInt(), 0xFF58287A.toInt())
                        else -> Triple(0xFFF2D8E6.toInt(), 0xFFC25B96.toInt(), 0xFF821A58.toInt())
                    }
                    val pill = TextView(context).apply {
                        text = "%.2fx".format(mult)
                        textSize = 10f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(textCol)
                        gravity = Gravity.CENTER
                        background = flat(fill, stroke, 8)
                        setPadding(dp(6), dp(2), dp(6), dp(2))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = dp(4) }
                    }
                    addView(pill)
                }
            }
        }
        gameText?.text = info.gameLine
        crashText?.text = "Crash ${info.latestCrashText}   Tracked: ${info.monitoredCrashes}"
        balanceText?.text = "Balance ${info.balanceText}"
        liveText?.apply {
            val baseLive = listOf(info.phaseText, info.multiplierText).filter { it.isNotBlank() }.joinToString("   ")
            if (info.isScanStale) {
                val secs = (info.lastScanAgeMs / 1000L).coerceAtLeast(1L)
                text = if (baseLive.isNotBlank()) "$baseLive · Stale (${secs}s)" else "Stale (${secs}s)"
                setTextColor(C_AMBER)
            } else {
                text = baseLive
                setTextColor(C_INK_SOFT)
            }
        }

        // Live overlay ACO rule: compact chip ONLY when running and NOT READY (no essay on Live tab).
        val showCompactAcoOnLive = info.isRunning &&
            cashOutMode == CashOutMode.GAME_ACO &&
            acoChip.state != AcoChipState.READY
        val (acoFill, acoStroke, acoAccent) = when (acoChip.state) {
            AcoChipState.OFF -> Triple(C_SOFT, C_BORDER, C_INK_SOFT)
            AcoChipState.SETUP -> Triple(withAlpha(UiSystemState.ACO_SETUP.colorArgb, 0x1E), UiSystemState.ACO_SETUP.colorArgb, UiSystemState.ACO_SETUP.colorArgb)
            AcoChipState.READY -> Triple(C_GREEN_SOFT, C_GREEN, C_GREEN_DARK)
            AcoChipState.FIX_NEEDED -> Triple(C_RED_SOFT, C_RED_DARK, C_RED_DARK)
        }
        autoCashOutBox?.apply {
            visibility = if (showCompactAcoOnLive) View.VISIBLE else View.GONE
            background = flat(acoFill, acoStroke, 8)
        }
        autoCashOutHeaderText?.apply {
            text = "ACO: ${acoChip.chipText}"
            setTextColor(acoAccent)
        }
        autoCashOutDetailText?.apply {
            text = acoChip.shortReason
            setTextColor(if (acoChip.state == AcoChipState.FIX_NEEDED) C_RED_DARK else C_INK_SOFT)
        }

        timedCashOutStatusText?.apply {
            if (cashOutMode != CashOutMode.TIMED) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                val secLbl = if (info.timedAutoCashOutSeconds % 1.0 == 0.0) {
                    info.timedAutoCashOutSeconds.toInt().toString()
                } else {
                    info.timedAutoCashOutSeconds.toString()
                }
                val handDetail = info.cashOutHandStatusText.ifBlank {
                    if (info.cashOutTargetDetected) "Ready" else "Drag CASH hand"
                }
                text = "Timed (${secLbl}s): $handDetail"
                setTextColor(if (info.cashOutTargetDetected) C_GREEN_DARK else C_AMBER)
            }
        }
        resultsText?.text = if (info.lastResults.isEmpty()) "No bets yet"
        else "Last: " + info.lastResults.joinToString(" ") { if (it) "W" else "L" }

        betButton?.apply {
            val stakeLabel = info.stakeText.takeIf { it.isNotBlank() && it != "--" }
            text = when (info.handState) {
                FloatingHandState.READY -> if (stakeLabel != null) "BET $stakeLabel" else "BET"
                FloatingHandState.LOCKED -> if (stakeLabel != null) "Bet placed $stakeLabel" else "Bet placed"
                FloatingHandState.WAITING -> if (stakeLabel != null) "BET $stakeLabel (Wait)" else "BET (Wait)"
            }
            alpha = if (info.handState != FloatingHandState.LOCKED) 1f else 0.6f
            isEnabled = true
        }
        autoBetButton?.apply {
            when {
                info.handAutoBetEnabled && isOperationallyActive -> {
                    text = "Auto: ON"
                    stylePillButton(this, true)
                }
                info.handAutoBetEnabled -> {
                    text = if (uiSystemState == UiSystemState.RECONNECTING || info.isPausedReconnecting) {
                        "Auto: Paused"
                    } else {
                        "Auto: Inactive"
                    }
                    setTextColor(C_AMBER)
                    background = flat(withAlpha(C_AMBER, 0x20), C_AMBER, 10)
                }
                else -> {
                    text = "Auto: OFF"
                    stylePillButton(this, false)
                }
            }
        }
        keepAwakeButton?.apply {
            text = if (info.keepScreenAwake) "Awake: ON" else "Awake: OFF"
            stylePillButton(this, info.keepScreenAwake)
        }
        startStopButton?.apply {
            if (info.isRunning) {
                text = "Stop"
                setTextColor(C_RED_DARK)
                background = flat(C_RED_SOFT, C_RED_DARK, 10)
            } else {
                text = "Start"
                setTextColor(C_GREEN_DARK)
                background = flat(C_GREEN_SOFT, C_GREEN_DARK, 10)
            }
        }
        val canEdit = info.canEditStake && !info.isRunning
        listOf(stakeMinus, stakePlus, settingsStakeMinus, settingsStakePlus).forEach {
            it?.alpha = if (canEdit) 1f else 0.4f
            it?.isEnabled = canEdit
        }

        // Strategy Tab
        stylePillButton(modeRulesBtn, info.bettingMode == BettingMode.USE_STRATEGY_RULES)
        stylePillButton(modeEveryRoundBtn, info.bettingMode == BettingMode.BET_EVERY_ROUND)

        val strategiesKey = info.customStrategies.joinToString("|") {
            "${it.id}:${it.name}:${it.isEnabled}:${it.currentlyReached}:${it.summaryDescription()}"
        }
        if (strategiesKey != lastRenderedRulesKey) {
            lastRenderedRulesKey = strategiesKey
            rulesListLayout?.apply {
                removeAllViews()
                if (info.customStrategies.isEmpty()) {
                    addView(
                        label(
                            "No strategies configured. Open Full Screen → Strategy to add one.",
                            12f,
                            C_INK_SOFT
                        ).apply { setPadding(0, dp(6), 0, dp(6)) }
                    )
                } else {
                    info.customStrategies.forEach { strategy ->
                        val row = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = flat(
                                if (strategy.isEnabled) C_GREEN_SOFT else C_SOFT,
                                if (strategy.isEnabled) C_GREEN_DARK else C_BORDER,
                                10
                            )
                            setPadding(dp(8), dp(6), dp(8), dp(6))
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                            setOnClickListener { onToggleCustomStrategy(strategy, !strategy.isEnabled) }
                        }
                        val col = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        col.addView(label(strategy.name, 12f, C_INK, bold = true))
                        val desc = strategy.summaryDescription()
                        if (desc.isNotBlank()) {
                            col.addView(label(desc, 10f, C_INK_SOFT))
                        }
                        val pillText = when {
                            strategy.isEnabled && strategy.currentlyReached -> "READY"
                            strategy.isEnabled -> "ON"
                            else -> "OFF"
                        }
                        val pill = label(
                            pillText,
                            11f,
                            if (strategy.isEnabled) C_GREEN_DARK else C_INK_SOFT,
                            bold = true
                        )
                        row.addView(col)
                        row.addView(pill)
                        addView(row)
                    }
                }
            }
        }

        // Settings Tab
        stylePillButton(lossDoubleBtn, info.afterLossMode == AfterLossMode.DOUBLE)
        stylePillButton(lossAddBtn, info.afterLossMode == AfterLossMode.ADD)
        stylePillButton(lossKeepBtn, info.afterLossMode == AfterLossMode.KEEP)
        val baseLabel = info.baseStakeText.ifBlank { info.stakeText }
        settingsStakeSummary?.text = if (info.lossStreak > 0 && info.stakeText.isNotBlank() && info.stakeText != "--") {
            "$baseLabel -> Next ${info.stakeText}"
        } else {
            "$baseLabel · Win>${"%.2fx".format(info.cashOutTarget)}"
        }

        alarmHighSignalBtn?.apply {
            text = if (info.alarmHighSignalEnabled) "Alarm: ON" else "Alarm: OFF"
            stylePillButton(this, info.alarmHighSignalEnabled)
        }
        preSignalBtn?.apply {
            text = if (info.preSignalEnabled) "Pre-Sig: ON" else "Pre-Sig: OFF"
            stylePillButton(this, info.preSignalEnabled)
        }
        alertSoundBtn?.apply {
            text = if (info.alertSoundEnabled) "Sound: ON" else "Sound: OFF"
            stylePillButton(this, info.alertSoundEnabled)
        }
        alertVibrateBtn?.apply {
            text = if (info.alertVibrationEnabled) "Vibrate: ON" else "Vibrate: OFF"
            stylePillButton(this, info.alertVibrationEnabled)
        }
        exitAlarmBtn?.apply {
            text = if (info.gameExitAlarmEnabled) "Game Exit Alarm: ON" else "Game Exit Alarm: OFF"
            stylePillButton(this, info.gameExitAlarmEnabled)
        }
        continuousRecoveryBtn?.apply {
            text = if (info.continuousRecoveryPinkAbove10x) {
                "Cont. Rec (Pink & 10x): ON"
            } else {
                "Cont. Rec (Pink & 10x): OFF"
            }
            stylePillButton(this, info.continuousRecoveryPinkAbove10x)
        }
        stylePillButton(cashOutGameAcoBtn, cashOutMode == CashOutMode.GAME_ACO)
        stylePillButton(cashOutTimedBtn, cashOutMode == CashOutMode.TIMED)
        stylePillButton(cashOutManualBtn, cashOutMode == CashOutMode.MANUAL)
        settingsAcoChipText?.apply {
            when (cashOutMode) {
                CashOutMode.GAME_ACO -> {
                    text = "ACO: ${acoChip.chipText} · ${acoChip.shortReason}"
                    setTextColor(acoAccent)
                    background = flat(acoFill, acoStroke, 8)
                }
                CashOutMode.TIMED -> {
                    val secLbl = StakeCalculator.formatStake(info.timedAutoCashOutSeconds)
                    text = "Timed CASH hand: ${secLbl}s · Game ACO Off"
                    setTextColor(C_INK_SOFT)
                    background = flat(C_SOFT, C_BORDER, 8)
                }
                CashOutMode.MANUAL -> {
                    text = "Manual only · Game ACO Off"
                    setTextColor(C_INK_SOFT)
                    background = flat(C_SOFT, C_BORDER, 8)
                }
            }
        }
    }

    private fun withAlpha(argb: Int, alpha: Int): Int =
        (argb and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    private fun isViewPassThrough(v: View, params: WindowManager.LayoutParams): Boolean =
        (params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0

    private fun computeAttachedOverlayBoundsOnMain(onlyInteractiveControls: Boolean = false): List<RectBounds> {
        val out = mutableListOf<RectBounds>()
        val entries = buildList<Pair<View, WindowManager.LayoutParams>> {
            bubbleView?.let { add(it to layoutParams) }
            panelView?.let { add(it to layoutParams) }
            if (!onlyInteractiveControls) {
                betHandView?.let { add(it to betHandLayoutParams) }
                cashOutHandView?.let { add(it to cashOutHandLayoutParams) }
            }
        }
        entries.forEach { (v, params) ->
            runCatching {
                if (v.isAttachedToWindow &&
                    v.visibility == View.VISIBLE &&
                    v.width > 0 &&
                    v.height > 0 &&
                    (!onlyInteractiveControls || !isViewPassThrough(v, params))
                ) {
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    out += RectBounds(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
                }
            }
        }
        return out
    }

    @Volatile
    private var cachedProtectedControlBounds: List<RectBounds> = emptyList()

    private fun refreshOverlayBoundsSnapshot() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cachedOverlayBounds = computeAttachedOverlayBoundsOnMain(onlyInteractiveControls = false)
            cachedProtectedControlBounds = computeAttachedOverlayBoundsOnMain(onlyInteractiveControls = true)
        } else {
            mainHandler.post {
                cachedOverlayBounds = computeAttachedOverlayBoundsOnMain(onlyInteractiveControls = false)
                cachedProtectedControlBounds = computeAttachedOverlayBoundsOnMain(onlyInteractiveControls = true)
            }
        }
    }

    fun excludedBounds(): List<RectBounds> {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val live = computeAttachedOverlayBoundsOnMain(onlyInteractiveControls = false)
            cachedOverlayBounds = live
            return live
        }
        return cachedOverlayBounds
    }

    /**
     * Bounds of interactive overlay controls (BM bubble, expanded panel: Hide/Start/Stop/Settings)
     * that automated game gestures must NEVER click or tap through.
     */
    fun protectedControlBounds(): List<RectBounds> {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val live = computeAttachedOverlayBoundsOnMain(onlyInteractiveControls = true)
            cachedProtectedControlBounds = live
            return live
        }
        return cachedProtectedControlBounds
    }

    fun isPointOverAnyOverlay(x: Float, y: Float, marginPx: Int = 12): Boolean =
        rectOverlapsPoint(excludedBounds(), x, y, marginPx)

    private fun shortStakeAmount(stakeText: String): String {
        val raw = stakeText.trim().substringBefore(' ')
        if (raw.isBlank() || raw == "--") return ""
        return if (raw.endsWith(".00")) raw.removeSuffix(".00") else raw
    }

    companion object {
        private const val TAG = "OverlayManager"
        private const val WATCHDOG_INTERVAL_MS = 2_500L
        private const val MAX_CONSECUTIVE_LAYOUT_FAILURES = 3
        private const val LAYOUT_RETRY_DELAY_MS = 40L
        private val RETRY_BACKOFF_MS = longArrayOf(300L, 600L, 1_200L, 2_500L)

        const val BUBBLE_COLOR_READY = 0xFF15803D.toInt()
        const val BUBBLE_COLOR_WAITING = 0xFFD97706.toInt()
        const val BUBBLE_COLOR_ALERT = 0xFFB91C1C.toInt()

        /**
         * Authoritative border color for the persistent BM status bubble.
         * Reflects overall engine readiness only (service/running/reconnection/ACO),
         * never transient per-round bet hand locks or strategy signal flicker.
         */
        fun resolveBubbleStrokeColor(info: OverlayInfo): Int = when {
            info.isAlarmActive || info.isSafetyStopped || UiPresentationMapper.isSafetyStopped(info.monitorStatusLabel, info.statusLine) -> BUBBLE_COLOR_ALERT
            !info.serviceConnected || !info.isRunning || !info.isHeartbeatActive || info.isPausedReconnecting || info.recoveryState.isInRecoveryFlow -> BUBBLE_COLOR_WAITING
            info.gameAutoCashOutEnabled && info.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY -> BUBBLE_COLOR_WAITING
            else -> BUBBLE_COLOR_READY
        }

        /**
         * Stabilizer for the shared [UiSystemState] border color on the BM floating bubble.
         * Delegates to [UiSystemStateStabilizer] so Home and Overlay handle transient ACO misses identically.
         */
        class BubbleSystemColorStabilizer(
            transientDropHoldMs: Long = UiSystemStateStabilizer.DEFAULT_TRANSIENT_DROP_HOLD_MS,
            transientDropConsecutiveFrames: Int = UiSystemStateStabilizer.DEFAULT_TRANSIENT_DROP_CONSECUTIVE_FRAMES
        ) {
            private val delegate = UiSystemStateStabilizer(
                transientDropHoldMs = transientDropHoldMs,
                transientDropConsecutiveFrames = transientDropConsecutiveFrames
            )

            fun reset() {
                delegate.reset()
            }

            fun resolveState(
                info: OverlayInfo,
                rawState: UiSystemState,
                acoChip: com.example.data.engine.AcoChipPresentation,
                nowMs: Long
            ): UiSystemState = delegate.resolveState(
                rawState = rawState,
                acoChipState = acoChip.state,
                acoStatus = info.gameAutoCashOutStatus,
                acoSwitchState = info.gameAutoCashOutState,
                nowMs = nowMs
            )

            fun resolve(
                info: OverlayInfo,
                rawState: UiSystemState,
                acoChip: com.example.data.engine.AcoChipPresentation,
                nowMs: Long
            ): Int = resolveState(info, rawState, acoChip, nowMs).colorArgb
        }

        /**
         * Debounces transient ACO scan misses so brief OCR/phase flickers cannot rapidly
         * alternate the BM circle border between green and amber, while real ALERT,
         * STOPPED, DISCONNECTED, RECOVERY, and hard ACO mismatch/OFF changes apply immediately.
         */
        class BubbleColorStabilizer(
            private val transientDropHoldMs: Long = 1_200L,
            private val transientDropConsecutiveFrames: Int = 2
        ) {
            private var currentColor: Int? = null
            private var pendingWaitingSinceMs: Long = 0L
            private var pendingWaitingFrames: Int = 0

            fun reset() {
                currentColor = null
                pendingWaitingSinceMs = 0L
                pendingWaitingFrames = 0
            }

            fun resolve(info: OverlayInfo, nowMs: Long): Int {
                val raw = resolveBubbleStrokeColor(info)
                val isHardImmediateWaiting = !info.serviceConnected ||
                    !info.isRunning ||
                    info.recoveryState.isInRecoveryFlow ||
                    (info.gameAutoCashOutEnabled && (
                        info.gameAutoCashOutState == SwitchState.OFF ||
                            info.gameAutoCashOutStatus == AutoCashOutConfigStatus.VERIFY_MISMATCH ||
                            info.gameAutoCashOutStatus == AutoCashOutConfigStatus.VERIFICATION_FAILED
                        ))

                if (currentColor == null ||
                    raw == BUBBLE_COLOR_ALERT ||
                    raw == BUBBLE_COLOR_READY ||
                    isHardImmediateWaiting
                ) {
                    currentColor = raw
                    pendingWaitingSinceMs = 0L
                    pendingWaitingFrames = 0
                    return raw
                }

                // Current color is READY and raw is a transient ACO waiting/scan-miss state.
                if (currentColor == BUBBLE_COLOR_READY && raw == BUBBLE_COLOR_WAITING) {
                    if (pendingWaitingFrames == 0) {
                        pendingWaitingSinceMs = nowMs
                    }
                    pendingWaitingFrames++
                    val elapsed = (nowMs - pendingWaitingSinceMs).coerceAtLeast(0L)
                    if (pendingWaitingFrames >= transientDropConsecutiveFrames && elapsed >= transientDropHoldMs) {
                        currentColor = BUBBLE_COLOR_WAITING
                        pendingWaitingSinceMs = 0L
                        pendingWaitingFrames = 0
                    }
                    return currentColor ?: raw
                }

                currentColor = raw
                pendingWaitingSinceMs = 0L
                pendingWaitingFrames = 0
                return raw
            }
        }

        fun rectOverlapsPoint(
            boundsList: List<RectBounds>,
            x: Float,
            y: Float,
            marginPx: Int = 12
        ): Boolean {
            val xi = x.toInt()
            val yi = y.toInt()
            return boundsList.any { b ->
                xi in (b.left - marginPx)..(b.right + marginPx) &&
                    yi in (b.top - marginPx)..(b.bottom + marginPx)
            }
        }

        // Flat, soft light-grey palette (no pure white / black, no gradients).
        private val C_PANEL = 0xF2EEEFF1.toInt()
        private val C_SOFT = 0xFFE1E3E6.toInt()
        private val C_BORDER = 0xFFC2C6CC.toInt()
        private val C_INK = 0xFF2D3138.toInt()
        private val C_INK_SOFT = 0xFF626975.toInt()
        private val C_GREEN = 0xFF4A8B6E.toInt()
        private val C_GREEN_SOFT = 0xFFD8E6DE.toInt()
        private val C_GREEN_DARK = 0xFF2F6650.toInt()
        private val C_AMBER = 0xFFB07F2E.toInt()
        private val C_RED_SOFT = 0xFFEBD3D0.toInt()
        private val C_RED_DARK = 0xFFB0524A.toInt()
        private val C_GREY_DARK = 0xFF7B828C.toInt()
    }
}
