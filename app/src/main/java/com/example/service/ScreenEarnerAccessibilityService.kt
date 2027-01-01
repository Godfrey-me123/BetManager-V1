package com.example.service

import android.accessibilityservice.AccessibilityService
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.data.engine.AutomationEngine
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.GameRecoveryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * BetManager AccessibilityService.
 * Throttles events via ScanScheduler, ignores system surfaces (Edge panels, SystemUI, launchers, IMEs),
 * runs scanning off the main thread, and hosts the draggable floating BET hand + BM control overlay.
 */
class ScreenEarnerAccessibilityService : AccessibilityService() {

    companion object {
        private const val OVERLAY_UPDATE_THROTTLE_MS = 200L

        var instance: ScreenEarnerAccessibilityService? = null
            private set

        @Volatile
        var sharedEngine: AutomationEngine? = null
            private set

        fun getOrCreateEngine(repository: BetManagerRepository): AutomationEngine {
            return sharedEngine ?: synchronized(this) {
                sharedEngine ?: AutomationEngine(repository).also { sharedEngine = it }
            }
        }

        private var activeMainActivityRef: java.lang.ref.WeakReference<MainActivity>? = null

        fun registerMainActivity(activity: MainActivity) {
            activeMainActivityRef = java.lang.ref.WeakReference(activity)
        }

        fun unregisterMainActivity(activity: MainActivity) {
            if (activeMainActivityRef?.get() === activity) {
                activeMainActivityRef = null
            }
        }

        /** True after EXIT / app close: mirrors [BetManagerRepository.isAppExited]. */
        @Volatile
        var exited: Boolean = false
            private set

        fun syncExitedFromRepository(isExited: Boolean) {
            exited = isExited
        }

        /** Called by MainActivity every time the app is launched: leaves the exited state and restores the overlay. */
        fun onAppLaunched(context: Context? = null) {
            exited = false
            val appCtx = context?.applicationContext ?: instance?.applicationContext
            if (appCtx != null) {
                runCatching {
                    BetManagerRepository.setAppExited(appCtx, false)
                }
                com.example.diagnostics.AppDiagnostics.setIntentionalExit(appCtx, false)
                com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(appCtx, "onAppLaunched")
            }
            runCatching { sharedEngine?.resumeAfterLaunch(clearExitedFlag = true) }
            instance?.restoreOverlayAfterLaunch()
        }

        enum class LaunchTargetKind {
            BROWSER_TARGETED_URL,
            BROWSER_DEFAULT_URL,
            APP_PACKAGE
        }

        data class LaunchCandidate(
            val kind: LaunchTargetKind,
            val packageName: String?,
            val url: String?
        )

        /**
         * Explicit return target fallback order:
         * - Browser games: (1) targeted browser URL intent, (2) default browser URL handler, (3) browser package launcher.
         * - Native app games: (1) verified app package launcher, (2) targeted URL fallback if present, (3) default URL handler if present.
         */
        fun buildLaunchCandidates(targetPkg: String, url: String?): List<LaunchCandidate> {
            val cleanPkg = targetPkg.trim()
            val cleanUrl = url?.trim()?.takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }
            val isBrowser = AccessibilityController.isBrowserPackage(cleanPkg)
            val candidates = mutableListOf<LaunchCandidate>()
            if (isBrowser) {
                if (cleanUrl != null && cleanPkg.isNotBlank()) {
                    candidates += LaunchCandidate(LaunchTargetKind.BROWSER_TARGETED_URL, cleanPkg, cleanUrl)
                }
                if (cleanUrl != null) {
                    candidates += LaunchCandidate(LaunchTargetKind.BROWSER_DEFAULT_URL, null, cleanUrl)
                }
                if (cleanPkg.isNotBlank()) {
                    candidates += LaunchCandidate(LaunchTargetKind.APP_PACKAGE, cleanPkg, null)
                }
            } else {
                if (cleanPkg.isNotBlank()) {
                    candidates += LaunchCandidate(LaunchTargetKind.APP_PACKAGE, cleanPkg, null)
                }
                if (cleanUrl != null && cleanPkg.isNotBlank()) {
                    candidates += LaunchCandidate(LaunchTargetKind.BROWSER_TARGETED_URL, cleanPkg, cleanUrl)
                }
                if (cleanUrl != null) {
                    candidates += LaunchCandidate(LaunchTargetKind.BROWSER_DEFAULT_URL, null, cleanUrl)
                }
            }
            return candidates
        }

        private val diagnosticsExceptionHandler = CoroutineExceptionHandler { _, throwable ->
            com.example.diagnostics.AppDiagnostics.recordCoroutineException(
                instance?.applicationContext,
                "AccessibilityService.diagnosticsIoScope",
                throwable
            )
        }
        private val diagnosticsIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + diagnosticsExceptionHandler)

        fun recordLifecycleDiagnostic(context: Context, eventName: String, details: String = "") {
            val appCtx = context.applicationContext
            com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(
                context = appCtx,
                eventName = eventName,
                details = details,
                commitSync = eventName == "performFullExit" || eventName.endsWith("onDestroy") || eventName.endsWith("onUnbind")
            )
            diagnosticsIoScope.launch {
                runCatching {
                    val db = BetManagerDatabase.getInstance(appCtx)
                    val repo = BetManagerRepository(appCtx, db.betManagerDao())
                    repo.log(com.example.data.model.LogCategory.DETECTION, "LIFECYCLE: $eventName", details)
                }
            }
        }

        /**
         * Stops monitoring & automation, hides all floating hands/panels, cancels notifications,
         * wipes play-session progression/history, and launches ACTION_EXIT_APP when requested.
         */
        fun performFullExit(context: Context, relaunchExit: Boolean = true, source: String = "unspecified") {
            val appCtx = context.applicationContext
            val alreadyExited = exited && BetManagerRepository.isAppExited(appCtx)
            runCatching {
                BetManagerRepository.setAppExited(appCtx, true)
            }
            com.example.diagnostics.AppDiagnostics.setIntentionalExit(appCtx, true)
            com.example.diagnostics.AppDiagnostics.setExitRequestSource(appCtx, source)
            exited = true
            if (alreadyExited && !relaunchExit) {
                runCatching { AlarmAudioController.stopAlarm(appCtx) }
                runCatching { sharedEngine?.stopForExit() }
                runCatching { instance?.hideFloatingHand() }
                return
            }
            recordLifecycleDiagnostic(appCtx, "performFullExit", "relaunchExit=$relaunchExit source=$source")
            runCatching { AlarmAudioController.stopAlarm(appCtx) }
            runCatching { sharedEngine?.stopForExit() }
            diagnosticsIoScope.launch {
                runCatching { sharedEngine?.resetForNewSession() }
            }
            runCatching { instance?.hideFloatingHand() }
            runCatching { ScreenEarnerOverlayService.clearStatusNotification(appCtx) }
            runCatching {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancelAll()
            }
            if (relaunchExit) {
                // Only close an existing MainActivity instance; never cold-launch the app just to exit it.
                activeMainActivityRef?.get()?.let { activity ->
                    runCatching { activity.finishFromExit() }
                }
            }
        }
    }

    private val serviceExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        android.util.Log.e("BetManagerService", "Uncaught coroutine error in accessibility service", throwable)
        com.example.diagnostics.AppDiagnostics.recordCoroutineException(
            applicationContext,
            "ScreenEarnerAccessibilityService",
            throwable
        )
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main + serviceExceptionHandler)
    private var stateObserverJob: Job? = null
    private var trailingContentScanJob: Job? = null
    private var pendingOverlayPushJob: Job? = null
    private var pendingOverlayInfo: OverlayInfo? = null
    private var lastOverlayInfo: OverlayInfo? = null
    private var lastImmediateOverlayKey: OverlayImmediateKey? = null
    private var lastOverlayPushAtMs: Long = 0L
    private var lastNotifiedRecoveryKey: String? = null
    private var lastConfigShowFloatingHand: Boolean? = null

    private lateinit var repository: BetManagerRepository
    private lateinit var engine: AutomationEngine
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    @Volatile
    private var platform: AndroidAccessibilityPlatform? = null
    private var overlayManager: FloatingHandsOverlayManager? = null
    private var screenStateReceiverRegistered = false
    private fun isPersistedExited(): Boolean {
        return if (::repository.isInitialized) {
            repository.isAppExited().also { exited = it }
        } else {
            exited
        }
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_USER_PRESENT) {
                if (isPersistedExited() || !::repository.isInitialized) return
                serviceScope.launch {
                    val showPref = repository.getConfig().showFloatingHand
                    if (!isPersistedExited() && showPref) {
                        overlayManager?.onDisplayOrUserActive()
                    }
                }
            }
        }
    }

    private fun showToastSafely(message: String) {
        if (isPersistedExited() || message.isBlank()) return
        serviceScope.launch(Dispatchers.Main) {
            runCatching {
                Toast.makeText(this@ScreenEarnerAccessibilityService, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        com.example.diagnostics.AppDiagnostics.setAccessibilityConnected(applicationContext, true)

        val db = BetManagerDatabase.getInstance(applicationContext)
        repository = BetManagerRepository(applicationContext, db.betManagerDao())
        engine = getOrCreateEngine(repository)
        engine.attachExitAlarmContext(applicationContext)

        val currentPlatform = AndroidAccessibilityPlatform(
            service = this,
            onPassThroughRequested = { passThrough ->
                val betActive = ::engine.isInitialized && engine.isBetActionActive()
                val cashActive = ::engine.isInitialized && engine.isCashOutActionActive()
                overlayManager?.setPassThrough(
                    isPassThrough = passThrough,
                    betHandDim = passThrough && (betActive || !cashActive),
                    cashOutHandDim = passThrough && cashActive
                )
            },
            isPointOverOverlay = { x, y ->
                overlayManager?.isPointOverAnyOverlay(x, y) == true
            }
        )
        platform = currentPlatform
        driver = AutoTouchDriver(currentPlatform)
        val ocrReader = com.example.service.ocr.OcrFallbackReader(
            service = this,
            excludedRegionsProvider = { overlayManager?.excludedBounds().orEmpty() }
        )
        val ocrEnricher = com.example.service.ocr.OcrMapEnricher()
        scheduler = ScanScheduler(
            currentPlatform,
            ocrEnricherWithOptions = { map, bypassThrottle ->
                val excludedNow = overlayManager?.excludedBounds().orEmpty()
                val mapWithOverlay = if (excludedNow.isNotEmpty()) {
                    map.copy(excludedOverlayBounds = (map.excludedOverlayBounds + excludedNow).distinct())
                } else {
                    map
                }
                val needAcoOcr = ::engine.isInitialized && engine.needsAutoCashOutOcr()
                if (ocrReader.isSupported &&
                    !AccessibilityController.isIgnoredSystemPackage(mapWithOverlay.packageName, packageName) &&
                    (bypassThrottle || ocrReader.needsOcr(mapWithOverlay, includeAutoCashOut = needAcoOcr))
                ) {
                    val frame = ocrReader.capture(bypassThrottle = bypassThrottle)
                    try {
                        ocrEnricher.enrich(
                            map = mapWithOverlay,
                            frame = frame,
                            calibratedRois = repository.getAllNormalizedRois()
                        )
                    } finally {
                        frame?.onDispose?.invoke()
                    }
                } else {
                    mapWithOverlay
                }
            }
        )
        val alertManager = PatternAlertManager(applicationContext, repository)
        val strategyNotifManager = StrategyNotificationManager(applicationContext, repository)
        engine.attachPatternAlertManager(alertManager)
        engine.attachStrategyNotificationManager(strategyNotifManager)
        engine.overlayBoundsProvider = { overlayManager?.excludedBounds().orEmpty() }
        driver.protectedOverlayBoundsProvider = { overlayManager?.protectedControlBounds().orEmpty() }
        engine.currentOrientationProvider = { resources.configuration.orientation }
        engine.appLauncher = { targetPkg, url ->
            var launched = false
            for (candidate in buildLaunchCandidates(targetPkg, url)) {
                val intent = when (candidate.kind) {
                    LaunchTargetKind.BROWSER_TARGETED_URL ->
                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(candidate.url)).apply {
                            candidate.packageName?.takeIf { it.isNotBlank() }?.let { setPackage(it) }
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            )
                        }.takeIf { packageManager.resolveActivity(it, 0) != null }
                    LaunchTargetKind.BROWSER_DEFAULT_URL ->
                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(candidate.url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }.takeIf { packageManager.resolveActivity(it, 0) != null }
                    LaunchTargetKind.APP_PACKAGE ->
                        candidate.packageName?.takeIf { it.isNotBlank() }?.let { pkg ->
                            packageManager.getLaunchIntentForPackage(pkg)?.apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                            }
                        }
                } ?: continue
                launched = runCatching {
                    startActivity(intent)
                    true
                }.getOrDefault(false)
                if (launched) break
            }
            launched
        }
        val persistedExited = repository.isAppExited()
        exited = persistedExited
        engine.attachAccessibility(driver, scheduler)
        if (persistedExited) {
            runCatching { AlarmAudioController.stopAlarm(applicationContext) }
            runCatching { engine.stopForExit() }
        } else {
            runCatching { engine.resumeAfterLaunch(clearExitedFlag = false) }
            runCatching { engine.onAccessibilityConnectedAcoCheck() }
        }
        recordLifecycleDiagnostic(applicationContext, "AccessibilityService.onServiceConnected", "exited=$exited")

        overlayManager = FloatingHandsOverlayManager(
            context = this,
            repository = repository,
            onBetHandTapped = {
                engine.triggerManualHandBet { _, message ->
                    showToastSafely(message)
                }
            },
            onBetHandDraggedTo = { handBounds ->
                engine.onBetHandDraggedAndDropped(handBounds) { _, message ->
                    showToastSafely(message)
                }
            },
            onToggleHandAutoBet = {
                val next = !engine.state.value.handAutoBetEnabled
                val accepted = engine.setHandAutoBetEnabled(next)
                val msg = when {
                    !next -> "BET hand Auto Bet OFF"
                    accepted -> "BET hand Auto Bet ON"
                    else -> engine.state.value.statusLine
                }
                showToastSafely(msg)
            },
            onToggleStartStop = {
                if (engine.state.value.isRunning) {
                    engine.stop()
                } else {
                    if (isPersistedExited()) {
                        onAppLaunched(this)
                    }
                    engine.start()
                }
            },
            onStakeStep = { dir -> stepBaseStake(dir) },
            onOpenApp = {
                onAppLaunched(this)
                runCatching {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .putExtra(MainActivity.EXTRA_FULL_SCREEN, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }
            },
            onExitApp = {
                performFullExit(this, source = "overlay_panel_exit_button")
            },
            onToggleKeepScreenAwake = {
                serviceScope.launch {
                    val updated = repository.updateConfig { c -> c.copy(keepScreenAwake = !c.keepScreenAwake) }
                    showToastSafely(if (updated.keepScreenAwake) "Never Sleep ON" else "Never Sleep OFF")
                }
            },
            onCancelAlarm = {
                engine.cancelActiveAlarm()
                showToastSafely("Alarm stopped")
            },
            onSelectAfterLossMode = { mode ->
                serviceScope.launch {
                    val c = repository.getConfig()
                    repository.saveConfig(c.copy(afterLoss = mode).normalized())
                    engine.syncStakeWithConfig()
                }
            },
            onSelectBettingMode = { mode ->
                serviceScope.launch {
                    val c = repository.getConfig()
                    repository.saveConfig(c.copy(bettingMode = mode).normalized())
                    engine.syncStakeWithConfig()
                }
            },
            onToggleCustomStrategy = { strategy, enabled ->
                serviceScope.launch {
                    engine.setCustomStrategyEnabledWithBaseline(strategy, enabled)
                }
            },
            onToggleAlarmHighSignal = {
                val next = !repository.isAlarmHighSignalEnabled()
                repository.setAlarmHighSignalEnabled(next)
                serviceScope.launch {
                    val s = repository.getNotificationSettings()
                    repository.saveNotificationSettings(s.copy(highPriorityAlarmEnabled = next))
                }
            },
            onTogglePreSignal = {
                val next = !repository.isPreSignalNotificationEnabled()
                repository.setPreSignalNotificationEnabled(next)
                serviceScope.launch {
                    val s = repository.getNotificationSettings()
                    repository.saveNotificationSettings(s.copy(approachingEnabled = next))
                }
            },
            onToggleAlertSound = {
                val next = !repository.isAlertSoundEnabled()
                repository.setAlertSoundEnabled(next)
                serviceScope.launch {
                    val s = repository.getNotificationSettings()
                    repository.saveNotificationSettings(s.copy(soundEnabled = next))
                }
            },
            onToggleAlertVibration = {
                val next = !repository.isAlertVibrationEnabled()
                repository.setAlertVibrationEnabled(next)
                serviceScope.launch {
                    val s = repository.getNotificationSettings()
                    repository.saveNotificationSettings(s.copy(vibrationEnabled = next))
                }
            },
            onToggleGameExitAlarm = {
                val next = !repository.isGameExitAlarmEnabled()
                repository.setGameExitAlarmEnabled(next)
                engine.notifyGameExitAlarmToggled(next)
                showToastSafely(if (next) "Game Exit Alarm ON" else "Game Exit Alarm OFF")
            },
            onToggleContinuousRecovery = {
                serviceScope.launch {
                    val c = repository.getConfig()
                    val next = !c.continuousRecoveryPinkAbove10x
                    repository.saveConfig(c.copy(continuousRecoveryPinkAbove10x = next).normalized())
                    engine.syncStakeWithConfig(resetProgression = false)
                    showToastSafely(if (next) "Continuous Recovery (Pink/10x) ON" else "Continuous Recovery (Pink/10x) OFF")
                }
            },
            onToggleGameAutoCashOut = {
                serviceScope.launch {
                    val c = repository.getConfig()
                    val nextMode = if (c.gameAutoCashOutEnabled) {
                        com.example.data.model.CashOutMode.MANUAL
                    } else {
                        com.example.data.model.CashOutMode.GAME_ACO
                    }
                    val updated = c.withCashOutMode(nextMode).normalized()
                    repository.saveConfig(updated)
                    showToastSafely("Cash-out: ${nextMode.shortLabel}")
                    if (nextMode == com.example.data.model.CashOutMode.GAME_ACO) {
                        engine.verifyAndConfigureAutoCashOutNow(knownConfig = updated)
                    }
                }
            },
            onSelectCashOutMode = { mode ->
                serviceScope.launch {
                    val c = repository.getConfig()
                    val updated = c.withCashOutMode(mode).normalized()
                    repository.saveConfig(updated)
                    showToastSafely("Cash-out: ${mode.shortLabel}")
                    if (mode == com.example.data.model.CashOutMode.GAME_ACO) {
                        engine.verifyAndConfigureAutoCashOutNow(knownConfig = updated)
                    }
                }
            },
            onVerifyGameAutoCashOutNow = {
                serviceScope.launch {
                    val cfg = repository.getConfig()
                    val ready = if (cfg.gameAutoCashOutEnabled) {
                        engine.verifyAndConfigureAutoCashOutNow(knownConfig = cfg)
                    } else {
                        false
                    }
                    val msg = when {
                        !cfg.gameAutoCashOutEnabled -> "Game Auto Cash Out is OFF"
                        ready -> "Game Auto Cash Out verified"
                        else -> engine.state.value.gameAutoCashOutMessage ?: "Checking Game Auto Cash Out..."
                    }
                    showToastSafely(msg)
                }
            },
            onCashOutHandTapped = {
                engine.triggerManualHandCashOut { _, message ->
                    showToastSafely(message)
                }
            },
            onCashOutHandDraggedTo = { handBounds ->
                engine.onCashOutHandDraggedAndDropped(handBounds) { _, message ->
                    showToastSafely(message)
                }
            }
        )
        overlayManager?.isKeyboardVisibleProvider = { driver.hasImeWindow() }
        engine.overlayController = overlayManager?.asInteractionController()
        if (!screenStateReceiverRegistered) {
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                ContextCompat.registerReceiver(
                    this,
                    screenStateReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                screenStateReceiverRegistered = true
            }
        }

        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            val coreFlow = combine(
                engine.state,
                repository.configFlow,
                repository.lastFiveBetResultsFlow
            ) { ui, config, last ->
                OverlayCoreData(ui, config, last)
            }
            val alertPrefsFlow = combine(
                repository.alarmHighSignalFlow,
                repository.preSignalNotificationFlow,
                repository.alertSoundFlow,
                repository.alertVibrationFlow,
                repository.gameExitAlarmFlow
            ) { highAlarm, preSig, sound, vibrate, exitAlarm ->
                AlertOverlayToggles(highAlarm, preSig, sound, vibrate, exitAlarm)
            }
            val prefsFlow = combine(
                repository.customStrategiesFlow,
                alertPrefsFlow
            ) { customStrategies, alerts ->
                OverlayPrefsData(
                    customStrategies = customStrategies,
                    alarmHighSignalEnabled = alerts.alarmHighSignalEnabled,
                    preSignalEnabled = alerts.preSignalEnabled,
                    alertSoundEnabled = alerts.alertSoundEnabled,
                    alertVibrationEnabled = alerts.alertVibrationEnabled,
                    gameExitAlarmEnabled = alerts.gameExitAlarmEnabled
                )
            }

            lastConfigShowFloatingHand = null
            lastOverlayInfo = null
            lastImmediateOverlayKey = null
            lastOverlayPushAtMs = 0L
            pendingOverlayInfo = null
            pendingOverlayPushJob?.cancel()
            pendingOverlayPushJob = null
            combine(coreFlow, prefsFlow) { core, prefs -> core to prefs }
                .collectLatest { (d, p) ->
                    val ui = d.ui
                    val isExited = isPersistedExited()
                    val showPref = d.config.showFloatingHand
                    val prevShowPref = lastConfigShowFloatingHand
                    lastConfigShowFloatingHand = showPref
                    when {
                        isExited -> overlayManager?.hideByUser()
                        prevShowPref == null -> {
                            if (showPref) overlayManager?.showByUser() else overlayManager?.hideByUser()
                        }
                        showPref != prevShowPref -> {
                            if (showPref) overlayManager?.showByUser() else overlayManager?.hideByUser()
                        }
                        showPref -> overlayManager?.show()
                    }
                    val stake = ui.currentStake
                    val effectiveBase = ui.effectiveBaseStake.takeIf { it.isFinite() && it > 0.0 } ?: d.config.baseStake
                    val overlayInfo =
                        OverlayInfo(
                            isRunning = ui.isRunning,
                            statusLine = ui.statusLine,
                            gameLine = "${ui.gameName} · ${ui.siteUrl}",
                            balanceText = ui.balance?.let { "%.2f %s".format(it, ui.currency) } ?: "--",
                            stakeText = "%.2f %s".format(stake, ui.currency),
                            baseStakeText = "%.2f %s".format(effectiveBase, ui.currency),
                            lossStreak = ui.consecutiveLosses,
                            phaseText = ui.phase.name.lowercase().replace('_', ' '),
                            multiplierText = ui.liveMultiplier?.let { "%.2fx".format(it) } ?: "",
                            latestCrashText = ui.latestCrashMultiplier?.let { "%.2fx".format(it) } ?: "--",
                            monitoredCrashes = ui.monitoredCrashCount,
                            lastResults = d.last.mapNotNull { it.won }.reversed(),
                            handState = ui.handState,
                            betTargetDetected = ui.betTargetDetected,
                            handAutoBetEnabled = ui.handAutoBetEnabled,
                            keepScreenAwake = d.config.keepScreenAwake,
                            canEditStake = !ui.isRunning,
                            recordedMultipliers = ui.recordedMultipliers,
                            patternSummary = ui.patternProgress.statusText,
                            isPatternMatched = ui.isPatternMatched,
                            isAlarmActive = ui.isAlarmActive,
                            activeAlarmTitle = ui.activeAlarmTitle,
                            afterLossMode = d.config.afterLoss,
                            bettingMode = d.config.bettingMode,
                            cashOutTarget = d.config.cashOutTarget,
                            customStrategies = p.customStrategies,
                            alarmHighSignalEnabled = p.alarmHighSignalEnabled,
                            preSignalEnabled = p.preSignalEnabled,
                            alertSoundEnabled = p.alertSoundEnabled,
                            alertVibrationEnabled = p.alertVibrationEnabled,
                            continuousRecoveryPinkAbove10x = d.config.continuousRecoveryPinkAbove10x,
                            isContinuousRecoveryActive = ui.isContinuousRecoveryActive,
                            continuousRecoveryStrategyName = ui.continuousRecoveryStrategyName,
                            cashOutHandState = ui.cashOutHandState,
                            cashOutHandStatusText = ui.cashOutHandStatusText,
                            cashOutTargetDetected = ui.cashOutTargetDetected,
                            cashOutTargetSummary = ui.cashOutTargetSummary,
                            timedAutoCashOutEnabled = ui.timedAutoCashOutEnabled,
                            timedAutoCashOutSeconds = ui.timedAutoCashOutSeconds,
                            gameAutoCashOutEnabled = d.config.gameAutoCashOutEnabled,
                            gameAutoCashOutState = ui.gameAutoCashOutState,
                            gameAutoCashOutStatus = ui.gameAutoCashOutStatus,
                            gameAutoCashOutRequestedTarget = ui.gameAutoCashOutRequestedTarget ?: d.config.gameAutoCashOutTarget.takeIf { d.config.gameAutoCashOutEnabled },
                            gameAutoCashOutVerifiedTarget = ui.gameAutoCashOutVerifiedTarget ?: ui.gameAutoCashOutTarget,
                            gameAutoCashOutSource = ui.gameAutoCashOutSource,
                            gameAutoCashOutConfidence = ui.gameAutoCashOutConfidence,
                            gameAutoCashOutMessage = ui.gameAutoCashOutMessage,
                            gameAutoCashOutWarning = ui.gameAutoCashOutWarning,
                            gameExitAlarmEnabled = p.gameExitAlarmEnabled,
                            recoveryState = ui.recoveryState,
                            serviceConnected = ui.serviceConnected,
                            isScanStale = ui.isRunning && ui.lastScanAtMs > 0L &&
                                (System.currentTimeMillis() - ui.lastScanAtMs) >= 4_000L,
                            lastScanAgeMs = if (ui.lastScanAtMs > 0L) {
                                (System.currentTimeMillis() - ui.lastScanAtMs).coerceAtLeast(0L)
                            } else 0L,
                            recoveryDeficitText = if (ui.recoveryDeficit > 0.01) {
                                "%.2f %s".format(ui.recoveryDeficit, ui.currency)
                            } else "",
                            phase = ui.phase,
                            betLifecycleState = ui.betLifecycleState,
                            monitorStatusLabel = ui.monitorStatusLabel,
                            currentStakeValue = ui.currentStake,
                            baseStakeValue = effectiveBase,
                            recoveryDeficitValue = ui.recoveryDeficit,
                            currency = ui.currency,
                            debtClearedAtMs = ui.debtClearedAtMs,
                            isHeartbeatActive = ui.isRunning && (if (::scheduler.isInitialized) scheduler.isHeartbeatActive else ui.isHeartbeatActive),
                            isPausedReconnecting = ui.isPausedReconnecting,
                            isSafetyStopped = ui.isSafetyStopped || com.example.data.engine.UiPresentationMapper.isSafetyStopped(ui.monitorStatusLabel, ui.statusLine)
                        )
                    // Prevent flicker: throttle high-frequency overlay updates (liveMultiplier/latestCrashText)
                    // to ~200ms while applying critical state/visibility changes immediately.
                    val immediateKey = OverlayImmediateKey(
                        isRunning = overlayInfo.isRunning,
                        serviceConnected = overlayInfo.serviceConnected,
                        showFloatingHand = showPref,
                        handState = overlayInfo.handState,
                        handAutoBetEnabled = overlayInfo.handAutoBetEnabled,
                        betTargetDetected = overlayInfo.betTargetDetected,
                        cashOutHandState = overlayInfo.cashOutHandState,
                        cashOutTargetDetected = overlayInfo.cashOutTargetDetected,
                        phase = overlayInfo.phase,
                        betLifecycleState = overlayInfo.betLifecycleState,
                        recoveryState = overlayInfo.recoveryState,
                        isAlarmActive = overlayInfo.isAlarmActive,
                        activeAlarmTitle = overlayInfo.activeAlarmTitle,
                        isPatternMatched = overlayInfo.isPatternMatched,
                        patternSummary = overlayInfo.patternSummary,
                        monitorStatusLabel = overlayInfo.monitorStatusLabel,
                        statusLine = overlayInfo.statusLine,
                        stakeText = overlayInfo.stakeText,
                        baseStakeText = overlayInfo.baseStakeText,
                        lossStreak = overlayInfo.lossStreak,
                        recoveryDeficitValue = overlayInfo.recoveryDeficitValue,
                        afterLossMode = overlayInfo.afterLossMode,
                        bettingMode = overlayInfo.bettingMode,
                        cashOutTarget = overlayInfo.cashOutTarget,
                        timedAutoCashOutEnabled = overlayInfo.timedAutoCashOutEnabled,
                        gameAutoCashOutEnabled = overlayInfo.gameAutoCashOutEnabled,
                        gameAutoCashOutState = overlayInfo.gameAutoCashOutState,
                        gameAutoCashOutStatus = overlayInfo.gameAutoCashOutStatus,
                        gameAutoCashOutVerifiedTarget = overlayInfo.gameAutoCashOutVerifiedTarget,
                        keepScreenAwake = overlayInfo.keepScreenAwake,
                        lastResults = overlayInfo.lastResults,
                        customStrategiesCount = overlayInfo.customStrategies.size,
                        alarmFlags = (if (overlayInfo.alarmHighSignalEnabled) 1 else 0) or
                            (if (overlayInfo.preSignalEnabled) 2 else 0) or
                            (if (overlayInfo.alertSoundEnabled) 4 else 0) or
                            (if (overlayInfo.alertVibrationEnabled) 8 else 0) or
                            (if (overlayInfo.gameExitAlarmEnabled) 16 else 0),
                        continuousRecoveryEnabled = overlayInfo.continuousRecoveryPinkAbove10x,
                        isContinuousRecoveryActive = overlayInfo.isContinuousRecoveryActive,
                        isScanStale = overlayInfo.isScanStale,
                        debtClearedAtMs = overlayInfo.debtClearedAtMs,
                        isHeartbeatActive = overlayInfo.isHeartbeatActive,
                        isPausedReconnecting = overlayInfo.isPausedReconnecting,
                        isSafetyStopped = overlayInfo.isSafetyStopped
                    )
                    if (overlayInfo != lastOverlayInfo) {
                        val nowElapsed = SystemClock.elapsedRealtime()
                        val elapsed = nowElapsed - lastOverlayPushAtMs
                        if (immediateKey != lastImmediateOverlayKey || lastOverlayPushAtMs == 0L || elapsed >= OVERLAY_UPDATE_THROTTLE_MS) {
                            pendingOverlayPushJob?.cancel()
                            pendingOverlayPushJob = null
                            pendingOverlayInfo = null
                            lastImmediateOverlayKey = immediateKey
                            lastOverlayInfo = overlayInfo
                            lastOverlayPushAtMs = nowElapsed
                            overlayManager?.update(overlayInfo)
                        } else {
                            pendingOverlayInfo = overlayInfo
                            if (pendingOverlayPushJob?.isActive != true) {
                                val waitMs = (OVERLAY_UPDATE_THROTTLE_MS - elapsed).coerceAtLeast(1L)
                                pendingOverlayPushJob = serviceScope.launch {
                                    delay(waitMs)
                                    val latest = pendingOverlayInfo ?: return@launch
                                    pendingOverlayInfo = null
                                    pendingOverlayPushJob = null
                                    if (latest != lastOverlayInfo) {
                                        lastOverlayInfo = latest
                                        lastOverlayPushAtMs = SystemClock.elapsedRealtime()
                                        overlayManager?.update(latest)
                                    }
                                }
                            }
                        }
                    }
                    val recoveryMsg = ui.recoveryStatusMessage
                    val isRecoveredNotice = recoveryMsg == "Session resumed" || recoveryMsg == "Game recovered"
                    val isExitedNow = isPersistedExited()
                    if (!isExitedNow && (ui.recoveryState.isInRecoveryFlow || isRecoveredNotice)) {
                        val notifKey = "${ui.recoveryState.name}:${recoveryMsg ?: ui.statusLine}"
                        if (notifKey != lastNotifiedRecoveryKey) {
                            lastNotifiedRecoveryKey = notifKey
                            ScreenEarnerOverlayService.updateStatusNotification(
                                context = this@ScreenEarnerAccessibilityService,
                                isRunning = ui.isRunning,
                                statusLine = recoveryMsg ?: ui.statusLine
                            )
                        }
                    } else if (isExitedNow || (!ui.recoveryState.isInRecoveryFlow && !isRecoveredNotice)) {
                        lastNotifiedRecoveryKey = null
                    }
                }
        }
    }

    private data class OverlayImmediateKey(
        val isRunning: Boolean,
        val serviceConnected: Boolean,
        val showFloatingHand: Boolean,
        val handState: com.example.data.engine.FloatingHandState,
        val handAutoBetEnabled: Boolean,
        val betTargetDetected: Boolean,
        val cashOutHandState: com.example.data.engine.FloatingHandState,
        val cashOutTargetDetected: Boolean,
        val phase: GamePhase,
        val betLifecycleState: com.example.data.engine.BetLifecycleState,
        val recoveryState: GameRecoveryState,
        val isAlarmActive: Boolean,
        val activeAlarmTitle: String?,
        val isPatternMatched: Boolean,
        val patternSummary: String,
        val monitorStatusLabel: String,
        val statusLine: String,
        val stakeText: String,
        val baseStakeText: String,
        val lossStreak: Int,
        val recoveryDeficitValue: Double,
        val afterLossMode: com.example.data.model.AfterLossMode,
        val bettingMode: com.example.data.model.BettingMode,
        val cashOutTarget: Double,
        val timedAutoCashOutEnabled: Boolean,
        val gameAutoCashOutEnabled: Boolean,
        val gameAutoCashOutState: SwitchState,
        val gameAutoCashOutStatus: com.example.data.engine.AutoCashOutConfigStatus,
        val gameAutoCashOutVerifiedTarget: Double?,
        val keepScreenAwake: Boolean,
        val lastResults: List<Boolean>,
        val customStrategiesCount: Int,
        val alarmFlags: Int,
        val continuousRecoveryEnabled: Boolean,
        val isContinuousRecoveryActive: Boolean,
        val isScanStale: Boolean,
        val debtClearedAtMs: Long,
        val isHeartbeatActive: Boolean,
        val isPausedReconnecting: Boolean,
        val isSafetyStopped: Boolean
    )

    private class OverlayCoreData(
        val ui: com.example.data.engine.EngineUiState,
        val config: com.example.data.model.StrategyConfig,
        val last: List<com.example.data.model.RoundRecord>
    )

    private class AlertOverlayToggles(
        val alarmHighSignalEnabled: Boolean,
        val preSignalEnabled: Boolean,
        val alertSoundEnabled: Boolean,
        val alertVibrationEnabled: Boolean,
        val gameExitAlarmEnabled: Boolean
    )

    private class OverlayPrefsData(
        val customStrategies: List<com.example.data.model.CustomPatternStrategy>,
        val alarmHighSignalEnabled: Boolean,
        val preSignalEnabled: Boolean,
        val alertSoundEnabled: Boolean,
        val alertVibrationEnabled: Boolean,
        val gameExitAlarmEnabled: Boolean
    )

    /** Overlay stake -/+ : only while stopped. Step scales with the base stake. */
    private fun stepBaseStake(dir: Int) {
        if (engine.state.value.isRunning) return
        serviceScope.launch {
            repository.updateConfig { c ->
                val step = when {
                    c.baseStake >= 100 -> 50.0
                    c.baseStake >= 20 -> 10.0
                    else -> 1.0
                }
                val newBase = maxOf(1.0, c.baseStake + dir * step)
                c.copy(baseStake = newBase).normalized()
            }
            engine.syncStakeWithConfig(resetProgression = false)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (isPersistedExited()) return
        if (event == null || !::scheduler.isInitialized) return
        val pkg = runCatching { event.packageName?.toString() }.getOrNull()
        val eventType = runCatching { event.eventType }.getOrDefault(-1)
        val isWindowStateChanged = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val isWindowContentChanged = eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        if (!isWindowStateChanged && !isWindowContentChanged) return

        val launcherExitMonitor = isWindowStateChanged &&
            AccessibilityController.isLauncherPackage(pkg) &&
            ::engine.isInitialized &&
            engine.state.value.isRunning &&
            engine.hasIdentifiedActiveGameSession() &&
            !engine.isBetActionActive()
        if (!launcherExitMonitor && AccessibilityController.isIgnoredSystemPackage(pkg, packageName)) return

        val targetBounds = if (::engine.isInitialized) engine.activeTargetBounds() else null
        val cashOutBounds = if (::engine.isInitialized) engine.activeCashOutScanBounds() else null

        val allowAcoScan = ::engine.isInitialized && engine.needsProactiveAutoCashOutScan()

        if (isWindowStateChanged) {
            serviceScope.launch {
                try {
                    val imeVisible = platform?.hasImeWindow() == true
                    val betPending = ::engine.isInitialized && engine.isBetActionActive()
                    val allowSamePkg = ::engine.isInitialized && !betPending &&
                        (engine.state.value.isRunning || allowAcoScan)
                    val scan = scheduler.onWindowEvent(
                        packageName = pkg,
                        isWindowStateChanged = true,
                        isImeVisible = imeVisible,
                        preferredBetPanelBounds = targetBounds,
                        allowSamePackageWindowTransition = allowSamePkg,
                        preferredCashOutPanelBounds = cashOutBounds,
                        minSamePackageIntervalMs = 150L,
                        allowLauncherExitCheck = launcherExitMonitor
                    )
                    if (scan != null) {
                        engine.handleScreenEvent(scan)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e("BetManagerService", "Window event scan error", e)
                }
            }
            return
        }

        // Fast throttled live monitoring on TYPE_WINDOW_CONTENT_CHANGED while running, clearing a bet lock, or configuring ACO
        val betPending = ::engine.isInitialized && engine.isBetActionActive()
        if (betPending) {
            trailingContentScanJob?.cancel()
            return
        }
        val shouldScanContent = ::engine.isInitialized && (
            engine.state.value.isRunning ||
                engine.hasActiveBetLock() ||
                allowAcoScan
            )
        if (!shouldScanContent) return

        serviceScope.launch {
            try {
                val scan = scheduler.onContentChangedThrottled(
                    packageName = pkg,
                    preferredBetPanelBounds = targetBounds,
                    minIntervalMs = 150L,
                    preferredCashOutPanelBounds = cashOutBounds
                )
                if (scan != null) {
                    trailingContentScanJob?.cancel()
                    engine.handleScreenEvent(scan)
                } else if (trailingContentScanJob?.isActive != true) {
                    trailingContentScanJob = serviceScope.launch {
                        try {
                            delay(110L)
                            val trailingTarget = if (::engine.isInitialized) engine.activeTargetBounds() else targetBounds
                            val trailingCashOut = if (::engine.isInitialized) engine.activeCashOutScanBounds() else cashOutBounds
                            val followUp = scheduler.onContentChangedThrottled(
                                packageName = pkg,
                                preferredBetPanelBounds = trailingTarget,
                                minIntervalMs = 120L,
                                preferredCashOutPanelBounds = trailingCashOut
                            )
                            if (followUp != null) {
                                engine.handleScreenEvent(followUp)
                            }
                        } catch (e: CancellationException) {
                            throw e
                            } catch (e: Exception) {
                                android.util.Log.e("BetManagerService", "Trailing content scan error", e)
                                com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(
                                    applicationContext,
                                    "AccessibilityService.trailingContentScan",
                                    e
                                )
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e("BetManagerService", "Content event scan error", e)
                    com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(
                        applicationContext,
                        "AccessibilityService.contentEventScan",
                        e
                    )
                }
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            recordLifecycleDiagnostic(
                applicationContext,
                "AccessibilityService.onConfigurationChanged",
                "orientation=${newConfig.orientation} widthDp=${newConfig.screenWidthDp} heightDp=${newConfig.screenHeightDp}"
            )
            overlayManager?.onConfigurationChanged()
            if (!::scheduler.isInitialized) return
            serviceScope.launch {
                try {
                    if (::engine.isInitialized) {
                        engine.onScreenLayoutChanged()
                    }
                    val scan = scheduler.onOrientationChanged()
                    engine.handleScreenEvent(scan)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e("BetManagerService", "Orientation scan error", e)
                    com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(
                        applicationContext,
                        "AccessibilityService.orientationScan",
                        e
                    )
                }
            }
        }

    fun showFloatingHand() {
        if (!isPersistedExited()) {
            overlayManager?.showByUser()
        }
    }

    fun restoreOverlayAfterLaunch() {
        if (!::repository.isInitialized) return
        serviceScope.launch {
            val showPref = repository.getConfig().showFloatingHand
            if (showPref && !isPersistedExited()) overlayManager?.showByUser()
        }
    }

    fun showAndExpandOverlay() {
        if (!isPersistedExited()) {
            overlayManager?.showByUser()
            overlayManager?.setExpanded(true)
        }
    }

    fun hideFloatingHand() {
        overlayManager?.hideByUser()
    }

    override fun onInterrupt() {
        com.example.diagnostics.AppDiagnostics.setBackgroundServiceState(applicationContext, "ACCESSIBILITY_INTERRUPTED")
        recordLifecycleDiagnostic(applicationContext, "AccessibilityService.onInterrupt", "exited=$exited")
        if (::engine.isInitialized) {
            engine.onAccessibilityInterrupt("accessibility interrupted")
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        com.example.diagnostics.AppDiagnostics.setAccessibilityConnected(applicationContext, false)
        recordLifecycleDiagnostic(applicationContext, "AccessibilityService.onUnbind", "exited=$exited")
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        com.example.diagnostics.AppDiagnostics.setAccessibilityConnected(applicationContext, false)
        recordLifecycleDiagnostic(applicationContext, "AccessibilityService.onDestroy", "exited=$exited")
        cleanup()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cleanup() {
        if (screenStateReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenStateReceiverRegistered = false
        }
        stateObserverJob?.cancel()
        pendingOverlayPushJob?.cancel()
        pendingOverlayPushJob = null
        pendingOverlayInfo = null
        trailingContentScanJob?.cancel()
        // Detach windows for service unbind/destroy WITHOUT flipping userHidden, so
        // overlays restore automatically when the AccessibilityService reconnects.
        overlayManager?.destroyForServiceTeardown()
        if (::engine.isInitialized) {
            engine.detachAccessibility()
        }
        ScreenEarnerOverlayService.clearStatusNotification(this)
        instance = null
    }
}
