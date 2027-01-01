package com.example.service

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ScanMode {
    SETUP,
    LIVE
}

enum class ScanReason {
    START_S1,
    PRE_BET_S2,
    CONFIRM_S3,
    HEARTBEAT_S4,
    CONTEXT_CHANGE_S5
}

/**
 * Controlled ScanScheduler with explicit SETUP vs LIVE modes:
 * - SETUP: ACO not READY yet; slower/OCR-heavy scans allowed while preparing.
 * - LIVE: ACO READY and monitoring active; fast heartbeat (<= 700ms) and burst (<= 350ms) on signal.
 * - S1: User presses Start
 * - S2: Right before each bet attempt
 * - S3: Confirming bet acceptance (max 3 polls @ 150ms)
 * - S4: Heartbeat while running
 * - S5: Foreground package change, rotation, or keyboard close
 */
class ScanScheduler(
    private val platform: DriverPlatform,
    private val scanDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val heartbeatIntervalMs: Long = 5000L,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    /** Optional OCR fallback: may only ADD missing evidence to the map. Null = behaviour unchanged. */
    private val ocrEnricher: (suspend (ScreenMap) -> ScreenMap)? = null,
    /** Optional OCR fallback receiving bypassOcrThrottle flag for interactive verification scans. */
    private val ocrEnricherWithOptions: (suspend (ScreenMap, Boolean) -> ScreenMap)? = null
) {
    private var heartbeatJob: Job? = null
    private var lastObservedPackage: String = ""
    private var lastObservedPhase: GamePhase = GamePhase.UNKNOWN
    private var lastImeState: Boolean = false
    private var lastScanAtMs: Long = 0L

    @Volatile
    var scanMode: ScanMode = ScanMode.LIVE
        private set

    @Volatile
    var isSignalBurstActive: Boolean = false
        private set

    fun setMode(mode: ScanMode) {
        scanMode = mode
        if (mode == ScanMode.SETUP) {
            isSignalBurstActive = false
        }
    }

    fun setBurstMode(active: Boolean) {
        isSignalBurstActive = active && scanMode == ScanMode.LIVE
    }

    val isHeartbeatActive: Boolean
        get() = heartbeatJob?.isActive == true

    var lastScreenMap: ScreenMap? = null
        private set

    var totalScansExecuted: Int = 0
        private set

    fun currentTimeMs(): Long = timeProvider()

    fun startHeartbeat(
        scope: CoroutineScope,
        intervalMs: Long = heartbeatIntervalMs,
        preferredBetPanelBoundsProvider: (() -> RectBounds?)? = null,
        preferredCashOutPanelBoundsProvider: (() -> RectBounds?)? = null,
        activeRecoveryProvider: (() -> Boolean)? = null,
        recoveryIntervalMs: Long = 750L,
        missingGameProvider: (() -> Boolean)? = null,
        missingGameIntervalMs: Long = 2000L,
        onHeartbeatError: ((Throwable) -> Unit)? = null,
        onHeartbeatScan: suspend (ScreenMap) -> Unit
    ) {
        stopHeartbeat()
        val effectiveInterval = intervalMs.coerceAtLeast(500L)
        val fastLiveInterval = minOf(effectiveInterval, 700L).coerceAtLeast(450L)
        val burstInterval = 350L
        val fastRecoveryInterval = recoveryIntervalMs.coerceAtLeast(300L)
        val missingSlowInterval = missingGameIntervalMs.coerceAtLeast(1500L)
        heartbeatJob = scope.launch {
            while (isActive) {
                val recovering = activeRecoveryProvider?.invoke() == true
                val gameMissing = missingGameProvider?.invoke() == true
                val waitMs = when {
                    recovering -> minOf(effectiveInterval, fastRecoveryInterval)
                    gameMissing -> missingSlowInterval
                    scanMode == ScanMode.LIVE && isSignalBurstActive -> burstInterval
                    scanMode == ScanMode.LIVE -> fastLiveInterval
                    else -> effectiveInterval
                }
                delay(waitMs)
                try {
                    val map = runScan(
                        reason = ScanReason.HEARTBEAT_S4,
                        preferredBetPanelBounds = preferredBetPanelBoundsProvider?.invoke(),
                        preferredCashOutPanelBounds = preferredCashOutPanelBoundsProvider?.invoke(),
                        skipOcr = false
                    )
                    onHeartbeatScan(map)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    onHeartbeatError?.invoke(err)
                    delay(250L)
                }
            }
        }
    }

    fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    suspend fun runScan(
        reason: ScanReason,
        preferredBetPanelBounds: RectBounds? = null,
        preferredCashOutPanelBounds: RectBounds? = null,
        skipOcr: Boolean = false,
        bypassOcrThrottle: Boolean = false
    ): ScreenMap = withContext(scanDispatcher) {
        val a11yMap = when {
            preferredCashOutPanelBounds != null -> platform.scanScreenWithPanels(
                preferredBetPanelBounds = preferredBetPanelBounds,
                preferredCashOutPanelBounds = preferredCashOutPanelBounds
            )
            preferredBetPanelBounds != null -> platform.scanScreenWithPanel(preferredBetPanelBounds)
            else -> platform.scanScreen()
        }
        val map = if (skipOcr) {
            a11yMap
        } else {
            val enrichWithOpts = ocrEnricherWithOptions
            val enrichSimple = ocrEnricher
            when {
                enrichWithOpts != null -> {
                    try {
                        enrichWithOpts(a11yMap, bypassOcrThrottle)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        a11yMap
                    }
                }
                enrichSimple != null -> {
                    try {
                        enrichSimple(a11yMap)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        a11yMap // OCR is a best-effort supplement; never break the accessibility scan
                    }
                }
                else -> a11yMap
            }
        }
        if (scanMode == ScanMode.LIVE &&
            lastObservedPhase != GamePhase.BETTING_OPEN &&
            map.phase == GamePhase.BETTING_OPEN
        ) {
            isSignalBurstActive = true
        }
        lastScreenMap = map
        lastObservedPackage = map.packageName
        lastObservedPhase = map.phase
        lastImeState = map.hasImeWindow
        lastScanAtMs = timeProvider()
        totalScansExecuted++
        map
    }

    private var lastContentDispatchAtMs: Long = 0L

    /**
     * Evaluates incoming AccessibilityEvents without causing scan storms (Section 3).
     * Content-changed events are ignored in onWindowEvent unless a context shift (package/keyboard)
     * or an explicitly requested same-package window transition during active monitoring occurred.
     */
    suspend fun onWindowEvent(
        packageName: String?,
        isWindowStateChanged: Boolean,
        isImeVisible: Boolean,
        preferredBetPanelBounds: RectBounds? = null,
        allowSamePackageWindowTransition: Boolean = false,
        preferredCashOutPanelBounds: RectBounds? = null,
        minSamePackageIntervalMs: Long = 250L,
        allowLauncherExitCheck: Boolean = false
    ): ScreenMap? {
        val isLauncher = allowLauncherExitCheck && AccessibilityController.isLauncherPackage(packageName)
        if (!isLauncher && AccessibilityController.isIgnoredSystemPackage(packageName, platform.ownPackageName)) {
            return null
        }

        val packageChanged = !packageName.isNullOrBlank() && packageName != lastObservedPackage
        val keyboardClosed = lastImeState && !isImeVisible
        val samePackageWindowShift = allowSamePackageWindowTransition &&
            !packageName.isNullOrBlank() &&
            (timeProvider() - lastScanAtMs) >= minSamePackageIntervalMs.coerceAtLeast(50L)

        return if (isWindowStateChanged && (packageChanged || keyboardClosed || samePackageWindowShift)) {
            runScan(ScanReason.CONTEXT_CHANGE_S5, preferredBetPanelBounds, preferredCashOutPanelBounds)
        } else {
            // Section 3: Ignore content-changed events and avoid continuous scanning.
            null
        }
    }

    /**
     * Live throttled scan for TYPE_WINDOW_CONTENT_CHANGED while actively monitoring or locked on a bet,
     * ensuring fast crash multipliers and pattern triggers aren't skipped between 5s heartbeats.
     */
    suspend fun onContentChangedThrottled(
        packageName: String?,
        preferredBetPanelBounds: RectBounds? = null,
        minIntervalMs: Long = 900L,
        preferredCashOutPanelBounds: RectBounds? = null
    ): ScreenMap? {
        if (AccessibilityController.isIgnoredSystemPackage(packageName, platform.ownPackageName)) {
            return null
        }
        val now = timeProvider()
        if ((now - lastScanAtMs) < minIntervalMs || (now - lastContentDispatchAtMs) < minIntervalMs) {
            return null
        }
        lastContentDispatchAtMs = now
        return runScan(ScanReason.CONTEXT_CHANGE_S5, preferredBetPanelBounds, preferredCashOutPanelBounds)
    }

    suspend fun onOrientationChanged(): ScreenMap =
        runScan(ScanReason.CONTEXT_CHANGE_S5)
}
