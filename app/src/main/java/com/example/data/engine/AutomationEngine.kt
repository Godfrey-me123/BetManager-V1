package com.example.data.engine

import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.CalendarHourUtils
import com.example.data.model.CollectionSource
import com.example.data.model.ColorClassifier
import com.example.data.model.CrashRecord
import com.example.data.model.GameRecoveryState
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.LogCategory
import com.example.data.model.MultiplierRecord
import com.example.data.model.PersistedBetSnapshot
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyNotificationType
import com.example.data.model.StrategyRule
import com.example.service.AccessibilityController
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.GamePhase
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanMode
import com.example.service.ScanReason
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.StrategyNotificationManager
import com.example.service.SwitchState
import com.example.service.TouchAuditDecision
import com.example.service.TouchActionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class FloatingHandState {
    WAITING,
    READY,
    LOCKED
}

enum class BetHandAction {
    BET,
    TIMED_CASHOUT
}

enum class CashOutHandStage {
    WAITING_FOR_CONFIRMED_BET,
    WAITING_FOR_ACTIVE_FLIGHT,
    WAITING_FOR_MOVING_MULTIPLIER,
    COUNTDOWN_RUNNING,
    RETRY_PENDING,
    CASHOUT_EXECUTED,
    ROUND_ENDED_OR_CANCELLED
}

enum class BetLifecycleState {
    WAITING_FOR_SIGNAL,
    SIGNAL_CONFIRMED,
    BET_REQUESTED,
    BET_DISPATCHED,
    BET_CONFIRMED,
    WAITING_FOR_RESULT,
    SETTLED
}

enum class RoundTransitionStage {
    IDLE,
    BET_ACTIVE_AWAITING_RESULT,
    CASHED_OUT_PLANE_IN_FLIGHT,
    ROUND_ENDED_AWAITING_BETTING_OPEN,
    BETTING_OPEN_STAKE_UNVERIFIED,
    BETTING_OPEN_STAKE_VERIFIED
}

enum class StrategySignalSourceType {
    BET_EVERY_ROUND,
    CUSTOM_MULTIPLIER_PATTERN,
    CUSTOM_TIME_WAIT,
    LEGACY_RULE,
    CONTINUOUS_RECOVERY
}

data class StrategySignalOwnership(
    val gameId: String,
    val sessionGeneration: Long,
    val roundKey: String,
    val roundEpochId: Long,
    val strategyIdentity: String,
    val strategyName: String,
    val sourceType: StrategySignalSourceType,
    val signalCreatedAtMs: Long,
    val triggerSignature: String,
    val triggerConditions: String,
    val sequenceSummary: String,
    val strategyDbId: Long? = null,
    val canonicalStrategyId: String? = null
)

data class ActiveBetRecord(
    val roundSignature: String,
    val stake: Double,
    val targetMultiplier: Double = 2.0,
    val strategyName: String?,
    val placedAtMs: Long = System.currentTimeMillis(),
    val balanceBeforeBet: Double? = null,
    val balanceAfterConfirm: Double? = null,
    val autoCashOutStateAtBet: SwitchState = SwitchState.UNREADABLE,
    val autoCashOutTargetAtBet: Double? = null,
    val observedCashOutMultiplier: Double? = null,
    val observedWinAmount: Double? = null,
    val latestObservedBalance: Double? = null,
    val strategyDbId: Long? = null,
    val canonicalStrategyId: String? = null,
    val createdAtMs: Long = placedAtMs,
    val roundEpochId: Long = 0L,
    val isTapUncertain: Boolean = false,
    val awaitingDelayedCrashRead: Boolean = false,
    val canClaimScreenBanner: Boolean = false,
    val observedCrashMultiplier: Double? = null,
    val balanceDeductedConfirmed: Boolean = false,
    val baseStakeAtBet: Double? = null,
    val afterLossModeAtBet: AfterLossMode? = null,
    val addAmountAtBet: Double? = null,
    val stopAfterLossesAtBet: Int? = null,
    val resetAfterWinAtBet: Boolean? = null,
    val continuousRecoveryEnabledAtBet: Boolean? = null,
    val timedAutoCashOutEnabledAtBet: Boolean? = null,
    val gameId: String = "",
    val progressionVersionAtBet: Long = 0L
)

data class EngineUiState(
    val isRunning: Boolean = false,
    val serviceConnected: Boolean = false,
    val statusLine: String = "Stopped: press Start to watch the game",
    val gameName: String = "Aviator",
    val siteUrl: String = "BetPawa",
    val balance: Double? = null,
    val currency: String = "TZS",
    val currentStake: Double = 20.0,
    val effectiveBaseStake: Double = 20.0,
    val consecutiveLosses: Int = 0,
    val phase: GamePhase = GamePhase.UNKNOWN,
    val liveMultiplier: Double? = null,
    val latestCrashMultiplier: Double? = null,
    val monitoredCrashCount: Int = 0,
    val monitorStatusLabel: String = "Idle",
    val betTargetDetected: Boolean = false,
    val betTargetSummary: String = "Drag BET hand onto game Bet button",
    val handAutoBetEnabled: Boolean = false,
    val handState: FloatingHandState = FloatingHandState.WAITING,
    val handStatusText: String = "Waiting",
    val handAction: BetHandAction = BetHandAction.BET,
    val lastRoundId: String? = null,
    val recordedMultipliers: List<Double> = emptyList(),
    val patternProgress: PatternProgress = PatternProgress(),
    val patternSignalStage: PatternSignalStage = PatternSignalStage.NONE,
    val isPatternMatched: Boolean = false,
    val activeStrategyName: String? = null,
    val isAlarmActive: Boolean = false,
    val activeAlarmTitle: String? = null,
    val afterLossMode: AfterLossMode = AfterLossMode.DOUBLE,
    val targetMultiplier: Double = 2.0,
    val recoveryDeficit: Double = 0.0,
    val recoveryState: GameRecoveryState = GameRecoveryState.IDLE,
    val recoveryStatusMessage: String? = null,
    val timedAutoCashOutEnabled: Boolean = false,
    val timedAutoCashOutSeconds: Double = 6.0,
    val continuousRecoveryEnabled: Boolean = false,
    val isContinuousRecoveryActive: Boolean = false,
    val continuousRecoveryStrategyId: com.example.data.model.ContinuousRecoveryStrategyId? = null,
    val continuousRecoveryStrategyName: String? = null,
    val cashOutTargetDetected: Boolean = false,
    val cashOutTargetSummary: String = "Drag CASHOUT hand onto game Cash Out button",
    val cashOutHandState: FloatingHandState = FloatingHandState.WAITING,
    val cashOutHandStatusText: String = "Waiting",
    val cashOutHandStage: CashOutHandStage = CashOutHandStage.WAITING_FOR_CONFIRMED_BET,
    val betLifecycleState: BetLifecycleState = BetLifecycleState.WAITING_FOR_SIGNAL,
    val betLifecycleHistory: List<BetLifecycleState> = emptyList(),
    val recoveryStageState: RecoveryStageState = RecoveryStageState.NO_RECOVERY_REQUIRED,
    val recoveryStageHistory: List<RecoveryStageState> = emptyList(),
    val roundTransitionStage: RoundTransitionStage = RoundTransitionStage.IDLE,
    val gameAutoCashOutEnabled: Boolean = false,
    val gameAutoCashOutState: com.example.service.SwitchState = com.example.service.SwitchState.UNREADABLE,
    val gameAutoCashOutTarget: Double? = null,
    val gameAutoCashOutStatus: AutoCashOutConfigStatus = AutoCashOutConfigStatus.NOT_DETECTED,
    val gameAutoCashOutVerifiedTarget: Double? = null,
    val gameAutoCashOutRequestedTarget: Double? = null,
    /**
     * True only when a fresh scan proved the game's switch is ON and its numeric target equals the
     * requested target for the current session generation. Never derived from the user's setting.
     */
    val gameAutoCashOutVerifiedReady: Boolean = false,
    val gameAutoCashOutMessage: String? = null,
    val gameAutoCashOutWarning: String? = null,
    val gameAutoCashOutSource: String = "NONE",
    val gameAutoCashOutConfidence: Float = 0f,
    val gameAutoCashOutSessionGeneration: Long = 0L,
    val lastScanAtMs: Long = 0L,
    val debtClearedAtMs: Long = 0L,
    val isHeartbeatActive: Boolean = false,
    val isPausedReconnecting: Boolean = false,
    val isSafetyStopped: Boolean = false
) {
    val isOperationallyActive: Boolean
        get() = isRunning && serviceConnected && isHeartbeatActive && !isSafetyStopped && !isPausedReconnecting
}

/**
 * Coordinates live crash multiplier monitoring, strategy evaluation, BetSequence execution,
 * round settlement, and draggable floating BET hand detection/locking/auto-betting.
 * Never wipes saved history/rules/configuration on stop or restart.
 */
class AutomationEngine(
    private val repository: BetManagerRepository,
    private val scope: CoroutineScope = createDefaultScope(),
    private val elapsedRealtimeProvider: () -> Long = { android.os.SystemClock.elapsedRealtime() }
) {
    private val _state = MutableStateFlow(EngineUiState())
    val state: StateFlow<EngineUiState> = _state.asStateFlow()

    var patternAlertManager: com.example.service.PatternAlertManager? = null
    var strategyNotificationManager: StrategyNotificationManager? = null
    var overlayBoundsProvider: () -> List<RectBounds> = { emptyList() }
    var currentOrientationProvider: () -> Int = { 0 }
    var overlayController: com.example.service.OverlayInteractionController? = null
    var appLauncher: ((packageName: String, url: String?) -> Boolean)? = null
    private val autoCashOutManager = AutoCashOutVerificationManager()
    private var autoCashOutConfigJob: kotlinx.coroutines.Job? = null
    private var acoMonitorJob: kotlinx.coroutines.Job? = null
    private var gameReconnectionJob: kotlinx.coroutines.Job? = null
    private val acoPriorityRequested = java.util.concurrent.atomic.AtomicBoolean(false)
    private val acoConfigRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var screenInteractionOwner: String = "IDLE"
    @Volatile
    private var lastAcoMonitorScanAtMs: Long = 0L
    @Volatile
    private var consecutiveMonitorGameAbsentScans: Int = 0
    @Volatile
    private var lastAutoCashOutConfigAttemptMs: Long = 0L

    /** Persistent-monitor state: suspended means "game temporarily absent", never "monitor stopped". */
    @Volatile
    private var acoMonitorSuspended: Boolean = false
    @Volatile
    private var acoMonitorSuspendedSinceMs: Long = 0L
    @Volatile
    private var acoMonitorSessionGeneration: Long = 0L
    @Volatile
    private var acoMonitorOperationId: String = ""
    private val acoSetupAttemptCounter = java.util.concurrent.atomic.AtomicInteger(0)

    fun isAcoMonitorSuspended(): Boolean = acoMonitorSuspended

    fun currentAcoMonitorOperationId(): String = acoMonitorOperationId

    fun saveAutoCashOutControlRoi(
        controlId: com.example.service.ControlId,
        bounds: RectBounds,
        viewport: RectBounds
    ): Boolean {
        val roi = com.example.service.NormalizedRoi.fromScreenBounds(
            bounds = bounds,
            viewport = viewport,
            orientation = currentOrientationProvider()
        ) ?: return false
        repository.saveNormalizedRoi(controlId, roi)
        autoCashOutManager.invalidate("Calibration updated for ${controlId.label}")
        return true
    }
    private val liveRecordedMultipliers = CopyOnWriteArrayList<Double>()
    private val liveCrashSamples = CopyOnWriteArrayList<LiveCrashSample>()
    private val lastTimeMatchedSignatures = java.util.concurrent.ConcurrentHashMap<Long, String>()
    private val consumedPatternSignatures: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val settledBetSignatures: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val outcomeAppliedSignatures: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val roundBetAcceptedSignatures: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val initialHistoricalCrashKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val sessionObservedCrashKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val sequenceMutex = Mutex()
    private val cashOutMutex = Mutex()
    private val scanMutex = Mutex()
    private val crashTracker = CrashMonitorTracker()
    private val patternDetectionEngine = PatternDetectionEngine()

    private var scheduler: ScanScheduler? = null
    private var driver: AutoTouchDriver? = null
    private var betSequence: BetSequence? = null

    private var activeBet: ActiveBetRecord? = null
    private val pendingSettlementBets = CopyOnWriteArrayList<ActiveBetRecord>()
    /**
     * Single authority for bet-attempt bookkeeping and terminal outcomes. Attempts always end in
     * WON / LOST / NO_BET, so an unresolved tap, unknown state or missing callback cannot block betting.
     */
    private val betAttemptLedger = BetAttemptLedger()
    /** Single writer for loss/win progression, keyed by attempt so replays cannot double-apply. */
    private val stakeProgressionAuthority = StakeProgressionAuthority()
    @Volatile
    private var lastAttemptSweepLogKey: String? = null
    private val progressionLock = Mutex()
    private val betPriorityRequests = AtomicInteger(0)
    @Volatile
    private var isBetActionPending: Boolean = false
    @Volatile
    private var betActionPendingSinceMs: Long = 0L
    @Volatile
    private var isBetExecutionQueuedOrRunning: Boolean = false
    @Volatile
    private var betExecutionQueuedSinceMs: Long = 0L
    @Volatile
    private var lastRecoveryExhaustedLogKey: String? = null
    @Volatile
    private var lastObservedBalanceTimestampMs: Long = 0L
    private val BET_ACTION_LOCK_TIMEOUT_MS = 4_000L

    private fun validBalanceObservation(value: Double?): Double? =
        value?.takeIf { it.isFinite() && it > 0.0 }

    private fun resolveOrAssignRoundId(roundSignature: String, fallbackRoundId: String? = null): String {
        if (roundSignature.isBlank()) {
            return fallbackRoundId ?: "R-${++roundCounter}"
        }
        repository.getMappedRoundId(roundSignature)?.let { return it }
        val assigned = fallbackRoundId ?: "R-${++roundCounter}"
        repository.saveMappedRoundId(roundSignature, assigned)
        return assigned
    }

    private fun elapsedSinceTimestamp(sinceMs: Long, nowMs: Long): Long {
        if (sinceMs <= 0L) return Long.MAX_VALUE
        val effectiveNow = if (sinceMs >= 1_000_000_000_000L && nowMs < 1_000_000_000_000L) {
            System.currentTimeMillis()
        } else {
            nowMs
        }
        return effectiveNow - sinceMs
    }

    internal fun clearStaleBetActionLocksIfTimedOut(nowMs: Long): Boolean {
        var cleared = false
        val pendingSince = betActionPendingSinceMs
        if (isBetActionPending && pendingSince > 0L && elapsedSinceTimestamp(pendingSince, nowMs) >= BET_ACTION_LOCK_TIMEOUT_MS) {
            isBetActionPending = false
            betActionPendingSinceMs = 0L
            cleared = true
        }
        val queuedSince = betExecutionQueuedSinceMs
        if (isBetExecutionQueuedOrRunning && queuedSince > 0L && elapsedSinceTimestamp(queuedSince, nowMs) >= BET_ACTION_LOCK_TIMEOUT_MS) {
            isBetExecutionQueuedOrRunning = false
            betExecutionQueuedSinceMs = 0L
            cleared = true
        }
        return cleared
    }

    internal fun markBetActionLocksForTest(pending: Boolean, queued: Boolean, sinceMs: Long) {
        isBetActionPending = pending
        betActionPendingSinceMs = if (pending) sinceMs else 0L
        isBetExecutionQueuedOrRunning = queued
        betExecutionQueuedSinceMs = if (queued) sinceMs else 0L
    }

    internal fun hasStaleBetActionLockFlag(): Boolean = isBetActionPending || isBetExecutionQueuedOrRunning

    internal fun seedGhostRoundLockForTest(
        map: ScreenMap,
        lockAtMs: Long,
        includeAcceptedSignature: Boolean = true
    ): String {
        if (roundEpochCounter == 0L) {
            roundEpochCounter = 1L
        }
        val key = computeRoundKey(map)
        lockedRoundKey = key
        lockedAtMs = lockAtMs
        lastBetTapRoundKey = key
        lastBetTapAtEventMs = lockAtMs
        if (includeAcceptedSignature) {
            roundBetAcceptedSignatures.add(key)
        }
        return key
    }

    internal fun seedPendingBetForTest(record: ActiveBetRecord) {
        upsertPendingBet(record)
    }

    internal fun setAcoConfigRunningForTest(running: Boolean) {
        acoConfigRunning.set(running)
    }

    internal fun tryLockCashOutMutexForTest(): Boolean = cashOutMutex.tryLock()

    internal fun unlockCashOutMutexForTest() {
        if (cashOutMutex.isLocked) cashOutMutex.unlock()
    }

    private var isCashOutActionPending: Boolean = false
    private var engineStartedAtMs: Long = 0L
    private var alarmObserverJob: kotlinx.coroutines.Job? = null
    private var timerTickJob: kotlinx.coroutines.Job? = null
    private var initJob: kotlinx.coroutines.Job? = null
    private var startJob: kotlinx.coroutines.Job? = null
    private var preEditJob: kotlinx.coroutines.Job? = null
    private val preEditJobLock = Any()
    private var lockedRoundKey: String? = null
    private var lockedAtMs: Long = 0L
    @Volatile
    private var postCashOutFlightActive: Boolean = false
    @Volatile
    private var postCashOutRoundEndedConfirmed: Boolean = false
    @Volatile
    private var postCashOutRoundEndedAwaitingOpen: Boolean = false
    private var postCashOutRoundEpochId: Long = 0L
    private var postCashOutConsecutiveCleanOpenScans: Int = 0
    private var lastCashedOutRoundSignature: String? = null
    private var sawCancelOrFlightAfterBet: Boolean = false
    private var sawFlightOrCrashAfterBet: Boolean = false
    private var lastBetSequenceStartEventTimeMs: Long = 0L
    private var lastBetTapRoundKey: String? = null
    private var lastBetTapAtEventMs: Long = 0L
    private var lastObservedRoundKey: String = ""
    private var lastPersistedCrashTsMs: Long = 0L
    private var preTapRetryRoundKey: String? = null
    private var preTapRetryCount: Int = 0
    private var lastDelayedCrashRescanKey: String? = null
    private var delayedCrashRescanJob: kotlinx.coroutines.Job? = null
    private var lastTransientDomRescanKey: String? = null
    private var transientDomRescanJob: kotlinx.coroutines.Job? = null
    private var previousPhase: GamePhase = GamePhase.UNKNOWN
    private var roundCounter: Long = 0L
    private var roundEpochCounter: Long = 0L
    @Volatile
    private var pendingEpochAdvanceOnCleanOpen: Boolean = false
    private var lastCompletedRoundEpochId: Long = 0L
    private var latestConfirmedBetEpoch: Long = 0L
    private var liveMultiplierSequenceCounter: Long = 0L
    private var calibratedBetBounds: RectBounds? = repository.getCalibratedBetBounds()
    private var calibratedHandBounds: RectBounds? = repository.getCalibratedHandBounds()
    private var calibratedCashOutBounds: RectBounds? = repository.getCalibratedCashOutBounds()
    private var calibratedCashOutHandBounds: RectBounds? = repository.getCalibratedCashOutHandBounds()
    private val recoveryManager = GameSessionRecoveryManager()
    private var activeSessionSnapshot: GameSessionSnapshot? = null
    private var sessionIntentionallyStopped: Boolean = false
    private var pausedByAccessibilityInterruption: Boolean = false
    private var reconnectingSyncPending: Boolean = false
    private var lastActiveObservedGameId: String? = null
    @Volatile
    private var lockedSessionGameId: String? = null
    @Volatile
    private var lockedSessionGameTitle: String? = null
    private var lastLoggedRecoveryKey: String? = null
    private var lastUnverifiedLogSignature: String? = null
    private var noBetCounter: Long = 0L
    private var lastNoBetRecordedRoundKey: String? = null
    private var activeContinuousRecoveryOwner: com.example.data.model.ContinuousRecoveryStrategyId? = null
    private var activeContinuousRecoveryRuleDbId: Long? = null
    private var activeContinuousRecoveryName: String? = null
    private var exitAlarmContext: android.content.Context? = null
    private var ownAppPackageName: String? = null
    private var exitAlarmTriggeredForDeparture: Boolean = false
    private var activeExitAlarmTitle: String? = null
    @Volatile
    private var activePreEditKey: String? = null
    @Volatile
    private var activePreEditCoreKey: String? = null
    @Volatile
    private var handoverPreEditJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var lastPreEditKey: String? = null
    @Volatile
    private var lastPreEditAtMs: Long = 0L
    @Volatile
    private var lastPreEditSucceeded: Boolean = false
    @Volatile
    private var lastPreEditFailedKey: String? = null
    @Volatile
    private var lastPreEditFailedAtMs: Long = 0L
    @Volatile
    private var lastCanAutoBetRejectLogKey: String? = null
    @Volatile
    private var lastCanAutoBetRejectLogAtMs: Long = 0L
    @Volatile
    private var lastConsumedOrCooldownLogKey: String? = null
    @Volatile
    private var lastConsumedOrCooldownLogAtMs: Long = 0L
    private var consecutiveCleanOpenIdleScans: Int = 0
    private var consecutiveCleanOpenIdleRoundKey: String = ""
    @Volatile
    private var authoritativeProgressionVersion: Long = 0L
    @Volatile
    private var latestSettledBetEpoch: Long = 0L
    @Volatile
    private var lastConfirmedWinVersion: Long = 0L
    @Volatile
    private var lastConfirmedWinEpoch: Long = 0L
    @Volatile
    private var activeAutoCashOutJobGeneration: Long = 0L
    @Volatile
    private var lastObservedGameWindowFound: Boolean = false
    @Volatile
    private var lastObservedGameIdentity: String? = null
    private val preparationSessionGeneration = AtomicLong(1L)
    @Volatile
    private var cancelledPreEditToJoin: kotlinx.coroutines.Job? = null
    @Volatile
    private var isStarting: Boolean = false
    @Volatile
    var lastBetExecutionTimings: BetExecutionTimings? = null
        private set
    private var reconnectResumeJob: kotlinx.coroutines.Job? = null
    private var lastForensicScreenConditionKey: String? = null

    private sealed class PostScanAction {
        data object None : PostScanAction()
        data class FailClosedSafetyStop(val reason: String) : PostScanAction()
        data class ExecuteAutoBet(
            val map: ScreenMap,
            val preferredBetBounds: RectBounds?,
            val customDecisionOverride: StrategyDecision?,
            val customProgressOverride: PatternProgress?,
            val signalDetectedAtMs: Long,
            val signalQualifiedAtMs: Long,
            val executionRequestedAtMs: Long,
            val evaluatedConfig: StrategyConfig,
            val evaluatedRules: List<StrategyRule>,
            val evaluatedCustomStrategies: List<com.example.data.model.CustomPatternStrategy>,
            val evaluatedDecision: StrategyDecision,
            val evaluatedProgress: PatternProgress,
            val evaluatedRoundKey: String,
            val evaluatedGameId: String,
            val evaluatedRoundEpoch: Long,
            val evaluatedSessionGeneration: Long,
            val evaluatedScanSequence: Int,
            val evaluatedSignalOwnership: StrategySignalOwnership? = null
        ) : PostScanAction()
        data class RunBackgroundPreEdit(
            val map: ScreenMap,
            val config: StrategyConfig,
            val currentScreenGameId: String,
            val betButtonLooksClean: Boolean,
            val calibratedTarget: RectBounds?,
            val nowMs: Long,
            val expectedStake: Double? = null,
            val expectedProgressionVersion: Long? = null
        ) : PostScanAction()
        data class ReconnectGame(
            val snapshot: GameSessionSnapshot,
            val map: ScreenMap,
            val eventTimeMs: Long
        ) : PostScanAction()
    }

    private fun executionClockMs(): Long = elapsedRealtimeProvider()

    private fun invalidatePreparedStakeState(reason: String, bumpSessionGeneration: Boolean = false) {
        if (bumpSessionGeneration) {
            advanceSessionGenerationAndResetAco(reason, clearScreenContext = false)
            return
        }
        driver?.invalidateVerifiedStakeCache()
        lastPreEditKey = null
        lastPreEditAtMs = 0L
        lastPreEditSucceeded = false
        lastPreEditFailedKey = null
        lastPreEditFailedAtMs = 0L
    }

    /**
     * Single authoritative session-generation transition (Invariants C4, C5, C7).
     * Bumps [preparationSessionGeneration], cancels obsolete ACO and pre-edit jobs,
     * clears ACO READY + session fallback + cached stake/screen refs, while preserving
     * requested ACO target, strategies, normal stake settings, recovery settings, and stats.
     */
    private fun advanceSessionGenerationAndResetAco(
        reason: String,
        clearScreenContext: Boolean = false,
        nextStatus: AutoCashOutConfigStatus = AutoCashOutConfigStatus.SCAN_REQUIRED
    ): Long {
        val newGen = preparationSessionGeneration.incrementAndGet()
        val prevAcoJob = autoCashOutConfigJob
        autoCashOutConfigJob = null
        activeAutoCashOutJobGeneration = 0L
        prevAcoJob?.cancel()
        lastAutoCashOutConfigAttemptMs = 0L
        autoCashOutManager.invalidate(reason, clearSessionFallback = true)
        cancelActivePreEdit()
        driver?.invalidateVerifiedStakeCache()
        lastPreEditKey = null
        lastPreEditAtMs = 0L
        lastPreEditSucceeded = false
        lastPreEditFailedKey = null
        lastPreEditFailedAtMs = 0L
        if (clearScreenContext) {
            driver?.lastScreenContext = null
        }
        _state.update {
            it.copy(
                gameAutoCashOutStatus = nextStatus,
                gameAutoCashOutVerifiedTarget = null,
                gameAutoCashOutVerifiedReady = false,
                gameAutoCashOutSessionGeneration = newGen
            )
        }
        return newGen
    }

    private fun cancelActivePreEdit(): kotlinx.coroutines.Job? {
        val jobToCancel = synchronized(preEditJobLock) {
            val active = preEditJob
            preEditJob = null
            activePreEditKey = null
            activePreEditCoreKey = null
            handoverPreEditJob = null
            active?.also { it.cancel() }
        }
        lastPreEditKey = null
        lastPreEditAtMs = 0L
        lastPreEditSucceeded = false
        lastPreEditFailedKey = null
        lastPreEditFailedAtMs = 0L
        val wasActivelyRunning = jobToCancel != null && jobToCancel.isActive
        if (wasActivelyRunning) {
            cancelledPreEditToJoin = jobToCancel
            driver?.invalidateVerifiedStakeCache()
        }
        return jobToCancel
    }

    private suspend fun waitForPreEditHandover(): Long {
        val job = cancelledPreEditToJoin ?: return 0L
        cancelledPreEditToJoin = null
        val isMatchingHandover = (handoverPreEditJob === job)
        val waitStartMs = executionClockMs()
        try {
            if (job.isActive) {
                val timeoutMs = if (isMatchingHandover) 600L else 250L
                kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                    job.join()
                }
            }
        } finally {
            if (handoverPreEditJob === job) {
                handoverPreEditJob = null
            }
        }
        val waitedMs = (executionClockMs() - waitStartMs).coerceAtLeast(0L)
        val cached = driver?.lastVerifiedStake
        val liveCfg = repository.getConfig()
        val clampedBase = resolveEffectiveBaseStake(liveCfg)
        val auth = repository.getAuthoritativeProgression(clampedBase)
        val expected = StakeCalculator.resolveAuthoritativeRecovery(
            config = liveCfg,
            progression = auth,
            hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
        ).targetStake
        val tolerance = liveCfg.stakeTolerance
        if (job.isActive ||
            cached == null ||
            cached.progressionVersion != auth.version ||
            kotlin.math.abs(cached.value - expected) > tolerance ||
            driver?.hasImeWindow() == true
        ) {
            driver?.invalidateVerifiedStakeCache()
        }
        return waitedMs
    }

    private fun requestBetExecutionPriority(
        expectedGameId: String? = null,
        expectedStake: Double? = null,
        expectedProgressionVersion: Long? = null
    ): Long {
        betPriorityRequests.incrementAndGet()
        val expectedCoreKey = if (!expectedGameId.isNullOrBlank() && expectedStake != null && expectedProgressionVersion != null) {
            "$expectedGameId|${StakeCalculator.formatStake(expectedStake)}|$expectedProgressionVersion"
        } else {
            null
        }
        val matchedJob = synchronized(preEditJobLock) {
            val active = preEditJob
            if (active != null && active.isActive && expectedCoreKey != null && activePreEditCoreKey == expectedCoreKey) {
                handoverPreEditJob = active
                cancelledPreEditToJoin = active
                active
            } else {
                handoverPreEditJob = null
                null
            }
        }
        if (matchedJob == null) {
            cancelActivePreEdit()
        }
        return executionClockMs()
    }

    private fun releaseBetExecutionPriority() {
        while (true) {
            val cur = betPriorityRequests.get()
            if (cur <= 0) break
            if (betPriorityRequests.compareAndSet(cur, cur - 1)) break
        }
    }

    private data class TimedCashOutSession(
        val betId: String,
        val roundSignature: String,
        val roundKey: String,
        val platformPackage: String,
        val gameId: String?,
        val gameName: String,
        val configuredDelayMs: Long,
        var previousValidMultiplier: Double? = null,
        var flightUpwardConfirmed: Boolean = false,
        var startedElapsedMs: Long? = null,
        var sawCashOutButtonVisible: Boolean = false,
        var dispatchAttempted: Boolean = false,
        var cashOutRequested: Boolean = false,
        var invalidated: Boolean = false,
        var invalidatedReason: String? = null,
        var consecutiveUnknownPhaseScans: Int = 0,
        var expiryRetryCount: Int = 0,
        var clickFailureCount: Int = 0,
        var retryPending: Boolean = false,
        var retryPendingReason: String? = null,
        var pausedForRecovery: Boolean = false,
        var timerJob: kotlinx.coroutines.Job? = null,
        var retryJob: kotlinx.coroutines.Job? = null
    )

    private val timedStateLock = Any()
    private var timedCashOutSession: TimedCashOutSession? = null
    private val timedCashOutInvalidatedSignatures: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val cashOutExecutedSignatures: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var lastRoundCashOutStageOverride: CashOutHandStage? = null
    private var lastNonFlightLiveMultiplier: Double? = null

    fun activeTargetBounds(): RectBounds? = calibratedBetBounds ?: calibratedHandBounds

    fun activeCashOutTargetBounds(): RectBounds? = calibratedCashOutBounds ?: calibratedCashOutHandBounds

    fun activeCashOutScanBounds(
        timedEnabled: Boolean = _state.value.timedAutoCashOutEnabled
    ): RectBounds? = if (timedEnabled) activeCashOutTargetBounds() else null

    fun isBetActionActive(): Boolean = isBetActionPending

    fun isCashOutActionActive(): Boolean = isCashOutActionPending

    fun isAcoMonitorActive(): Boolean = acoMonitorJob?.isActive == true

    fun isAcoPriorityRequested(): Boolean = acoPriorityRequested.get()

    fun currentScreenInteractionOwner(): String = screenInteractionOwner

    private fun setScreenInteractionOwner(owner: String, reason: String = "") {
        val prev = screenInteractionOwner
        screenInteractionOwner = owner
        if (prev != owner && (owner == "ACO" || prev == "ACO")) {
            val detail = if (reason.isNotBlank()) "prev=$prev -> owner=$owner ($reason)" else "prev=$prev -> owner=$owner"
            scope.launch {
                repository.log(LogCategory.STAKE, "ACO_SCREEN_OWNER", detail)
            }
        }
    }

    private fun isAcoPriorityBlockingBet(config: StrategyConfig? = null): Boolean = false

    fun onScreenLayoutChanged() {
        scheduler?.setMode(if (_state.value.isRunning) ScanMode.LIVE else ScanMode.SETUP)
        if (!_state.value.isRunning) {
            scheduler?.setBurstMode(false)
        }
        advanceSessionGenerationAndResetAco(
            reason = "Screen orientation or layout changed — recalculating ACO bounds",
            clearScreenContext = true,
            nextStatus = AutoCashOutConfigStatus.SCAN_REQUIRED
        )
        if (!sessionIntentionallyStopped && !repository.isAppExited() && _state.value.gameAutoCashOutEnabled) {
            acoPriorityRequested.set(true)
            ensureAcoMonitorRunning()
        }
    }

    fun onAccessibilityConnectedAcoCheck() {
        if (sessionIntentionallyStopped || repository.isAppExited()) return
        scope.launch {
            val cfg = repository.getConfig()
            if (!cfg.gameAutoCashOutEnabled || sessionIntentionallyStopped || repository.isAppExited()) return@launch
            _state.update {
                it.copy(
                    gameAutoCashOutEnabled = true,
                    gameAutoCashOutRequestedTarget = cfg.gameAutoCashOutTarget
                )
            }
            ensureAcoMonitorRunning()
            val liveMap = scheduler?.lastScreenMap
            if (liveMap != null && liveMap.gameWindowFound) {
                acoPriorityRequested.set(true)
                maybeScheduleProactiveAutoCashOutConfig(
                    map = liveMap,
                    knownConfig = cfg,
                    preferredBounds = activeTargetBounds() ?: liveMap.betButton?.bounds,
                    ignoreThrottle = true
                )
            }
        }
    }

    fun attachExitAlarmContext(context: android.content.Context) {
        val appCtx = context.applicationContext
        exitAlarmContext = appCtx
        ownAppPackageName = appCtx.packageName
    }

    private fun resolvedExitAlarmContext(): android.content.Context? =
        exitAlarmContext ?: com.example.service.ScreenEarnerAccessibilityService.instance?.applicationContext

    fun notifyGameExitAlarmToggled(enabled: Boolean) {
        exitAlarmTriggeredForDeparture = false
        if (!enabled) {
            stopOwnExitAlarmIfRinging()
        }
    }

    private fun stopOwnExitAlarmIfRinging() {
        val title = activeExitAlarmTitle
        if ((title != null && AlarmAudioController.activeAlarmTitle.value == title) || AlarmAudioController.isAlarmRinging.value) {
            AlarmAudioController.stopAlarm(resolvedExitAlarmContext())
        }
        activeExitAlarmTitle = null
    }

    private fun clearContinuousRecoveryOwner() {
        activeContinuousRecoveryOwner = null
        activeContinuousRecoveryRuleDbId = null
        activeContinuousRecoveryName = null
        repository.saveContinuousRecoveryOwner(null, null, null)
    }

    private suspend fun checkDailyLimitsAndStopIfReached(config: StrategyConfig): Boolean {
        val todayProfit = repository.getTodayProfit()
        if (config.dailyProfitTarget > 0.0 && todayProfit >= config.dailyProfitTarget) {
            val reason = "daily profit target reached (${StakeCalculator.formatStake(todayProfit)})"
            stop(reason)
            return true
        }
        if (config.dailyLossLimit > 0.0 && todayProfit <= -config.dailyLossLimit) {
            val reason = "daily loss limit reached (${StakeCalculator.formatStake(-todayProfit)})"
            stop(reason)
            return true
        }
        return false
    }

    private fun hasPendingSettlementBets(): Boolean = pendingSettlementBets.isNotEmpty()

    private fun isUnresolvedBlockingBet(bet: ActiveBetRecord, screenGameId: String): Boolean =
        betMatchesScreenGame(bet, screenGameId) &&
            bet.roundSignature !in settledBetSignatures &&
            bet.roundSignature !in outcomeAppliedSignatures

    /**
     * Bounded, deterministic attempt resolution. Any attempt that outlives its resolution window is
     * classified NO_BET, its engine locks are released, and monitoring continues. Progression is
     * never touched here: an unproven bet is never counted as a win or a loss.
     */
    private suspend fun sweepExpiredBetAttempts(nowMs: Long) {
        val expired = betAttemptLedger.sweepExpired(nowMs)
        if (expired.isEmpty()) return
        for (attempt in expired) {
            val matchingActive = activeBet?.takeIf { it.roundSignature == attempt.roundKey }
            if (matchingActive != null) {
                // Keep only records that actually carry settlement evidence; drop ghost locks entirely.
                val hasSettlementEvidence = matchingActive.balanceDeductedConfirmed ||
                    matchingActive.balanceAfterConfirm != null ||
                    matchingActive.observedCashOutMultiplier != null ||
                    matchingActive.observedWinAmount != null ||
                    matchingActive.observedCrashMultiplier != null
                if (hasSettlementEvidence) {
                    upsertPendingBet(matchingActive.copy(canClaimScreenBanner = true))
                }
                activeBet = null
            }
            if (lockedRoundKey == attempt.roundKey) {
                lockedRoundKey = null
                lockedAtMs = 0L
            }
            if (lastBetTapRoundKey == attempt.roundKey) {
                lastBetTapRoundKey = null
                lastBetTapAtEventMs = 0L
            }
            if (_state.value.betLifecycleState != BetLifecycleState.WAITING_FOR_SIGNAL) {
                transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
            }
            val logKey = "${attempt.attemptId}|${attempt.roundKey}"
            if (logKey != lastAttemptSweepLogKey) {
                lastAttemptSweepLogKey = logKey
                repository.log(
                    LogCategory.SKIP,
                    "Attempt ${attempt.attemptId} → NO_BET",
                    "round=${attempt.roundKey} stake=${StakeCalculator.formatStake(attempt.stakePlacedActual)} " +
                        "reason=${attempt.resolutionReason} — progression untouched, monitoring continues"
                )
            }
        }
    }

    private fun pruneSettledPendingBets(): Int {
        val before = pendingSettlementBets.size
        if (before == 0) return 0
        pendingSettlementBets.removeAll { pending ->
            pending.roundSignature in settledBetSignatures ||
                pending.roundSignature in outcomeAppliedSignatures
        }
        return before - pendingSettlementBets.size
    }

    private fun hasPendingBetForRound(roundKey: String): Boolean =
        pendingSettlementBets.any {
            it.roundSignature == roundKey &&
                it.roundSignature !in settledBetSignatures &&
                it.roundSignature !in outcomeAppliedSignatures
        }

    private fun hasConfirmedPendingBetForRound(roundKey: String, map: ScreenMap? = null): Boolean =
        pendingSettlementBets.any {
            it.roundSignature == roundKey &&
                it.roundSignature !in settledBetSignatures &&
                it.roundSignature !in outcomeAppliedSignatures &&
                (map == null || !isBetAlreadyCashedOut(it, map)) &&
                (it.balanceDeductedConfirmed || it.balanceAfterConfirm != null ||
                    it.observedCashOutMultiplier != null || it.observedWinAmount != null ||
                    it.observedCrashMultiplier != null || !it.isTapUncertain)
        }

    private fun hasHardBetBlock(
        map: ScreenMap,
        config: StrategyConfig,
        roundKey: String,
        checkAco: Boolean = false,
        acoReady: Boolean = true
    ): Boolean {
        val betBtnLower = map.betButton?.primaryText()?.trim()?.lowercase().orEmpty()
        val buttonNotClean = map.betButton != null &&
            (betBtnLower.contains("cancel") || betBtnLower.contains("cash"))
        return activeBet != null ||
            map.cancelButton != null ||
            map.cashOutButton != null ||
            buttonNotClean ||
            map.liveMultiplier != null ||
            map.phase == GamePhase.IN_FLIGHT ||
            isBetActionPending ||
            isBetExecutionQueuedOrRunning ||
            hasConfirmedPendingBetForRound(roundKey, map)
    }

    private fun upsertPendingBet(record: ActiveBetRecord) {
        val idx = pendingSettlementBets.indexOfFirst { it.roundSignature == record.roundSignature }
        if (idx >= 0) {
            pendingSettlementBets[idx] = record
        } else {
            pendingSettlementBets.add(record)
        }
    }

    private fun removePendingBet(roundSignature: String) {
        pendingSettlementBets.removeAll { it.roundSignature == roundSignature }
    }

    fun hasActiveBetLock(): Boolean = activeBet != null || lockedRoundKey != null || pendingSettlementBets.any {
        it.roundSignature !in settledBetSignatures && it.roundSignature !in outcomeAppliedSignatures
    } || isBetActionPending
    fun pendingSettlementCount(): Int = pendingSettlementBets.count {
        it.roundSignature !in settledBetSignatures && it.roundSignature !in outcomeAppliedSignatures
    }

    fun hasActiveRecoveryFlow(): Boolean =
        (activeSessionSnapshot?.recoveryState?.isInRecoveryFlow == true) ||
            _state.value.recoveryState.isInRecoveryFlow

    private fun resolveEffectiveBaseStake(config: StrategyConfig): Double {
        val rawBase = if (config.autoBalanceBaseStakeEnabled) {
            val calculated = repository.getCurrentCalculatedBaseStake()?.takeIf { it.isFinite() && it > 0.0 }
            if (calculated != null) {
                val minPermitted = config.minPermittedBaseStake.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
                maxOf(calculated, minPermitted)
            } else {
                config.baseStake
            }
        } else {
            config.baseStake
        }
        return StakeCalculator.clampStake(rawBase, config.minStake, config.maxStake)
    }

    private fun validateBalanceAndStakeSafety(
        config: StrategyConfig,
        proposedStake: Double?,
        liveBalance: Double?,
        checkBalance: Boolean
    ): String? {
        if (config.minStake < 0.0 || config.maxStake < 0.0 ||
            (config.minStake > 0.0 && config.maxStake > 0.0 && config.minStake > config.maxStake)
        ) {
            return "Invalid stake limits (${config.minStake}..${config.maxStake})"
        }
        if (proposedStake == null || !proposedStake.isFinite() || proposedStake <= 0.0) {
            return "Invalid stake ($proposedStake)"
        }
        if (config.autoBalanceBaseStakeEnabled &&
            config.minPermittedBaseStake.isFinite() &&
            config.minPermittedBaseStake > 0.0 &&
            proposedStake < config.minPermittedBaseStake - 0.001
        ) {
            return "Stake ${StakeCalculator.formatStake(proposedStake)} is below minimum permitted base stake ${StakeCalculator.formatStake(config.minPermittedBaseStake)}"
        }
        if (config.minStake > 0.0 && proposedStake < config.minStake - 0.001) {
            return "Stake ${StakeCalculator.formatStake(proposedStake)} is below minimum stake ${StakeCalculator.formatStake(config.minStake)}"
        }
        if (config.maxStake > 0.0 && proposedStake > config.maxStake + 0.001) {
            return "Stake ${StakeCalculator.formatStake(proposedStake)} exceeds maximum stake ${StakeCalculator.formatStake(config.maxStake)}"
        }
        if (checkBalance) {
            if (liveBalance == null || !liveBalance.isFinite() || liveBalance <= 0.0) {
                return "Unreadable or zero live balance"
            }
            if (liveBalance + 0.001 < proposedStake) {
                return "Insufficient live balance (${StakeCalculator.formatStake(liveBalance)}) for stake ${StakeCalculator.formatStake(proposedStake)}"
            }
        }
        return null
    }

    private suspend fun triggerFailClosedSafetyStop(
        reason: String,
        currentJob: kotlinx.coroutines.Job? = null
    ) {
        repository.setStoppedInvalidBalanceOrStake(true, reason)
        repository.setHandAutoBetEnabled(false)
        isStarting = false
        cancelActivePreEdit()
        invalidatePreparedStakeState("Fail-closed safety stop: $reason", bumpSessionGeneration = true)
        if (reconnectResumeJob !== currentJob) {
            reconnectResumeJob?.cancel()
            reconnectResumeJob = null
        }
        if (startJob !== currentJob) {
            startJob?.cancel()
            startJob = null
        }
        scheduler?.stopHeartbeat()
        invalidateTimedCashOut("Fail-closed safety stop: $reason", markSignatureInvalid = true)
        sessionIntentionallyStopped = true
        pausedByAccessibilityInterruption = false
        reconnectingSyncPending = false
        if (delayedCrashRescanJob !== currentJob) {
            delayedCrashRescanJob?.cancel()
            delayedCrashRescanJob = null
        }
        if (transientDomRescanJob !== currentJob) {
            transientDomRescanJob?.cancel()
            transientDomRescanJob = null
        }
        stopOwnExitAlarmIfRinging()
        activeSessionSnapshot = activeSessionSnapshot?.copy(
            sessionActive = false,
            intentionallyStopped = true,
            wasAutomationRunning = false,
            handAutoBetEnabled = false,
            recoveryState = GameRecoveryState.IDLE,
            recoveryStatusMessage = "Safety stopped: $reason",
            updatedAtMs = System.currentTimeMillis()
        )?.also { repository.saveGameSessionSnapshot(it) }
        _state.update {
            it.copy(
                isRunning = false,
                isHeartbeatActive = false,
                isPausedReconnecting = false,
                isSafetyStopped = true,
                handAutoBetEnabled = false,
                monitorStatusLabel = "Safety Stopped",
                statusLine = "Stopped (Safety): $reason",
                handState = if (activeBet != null) FloatingHandState.LOCKED else FloatingHandState.WAITING,
                handStatusText = "Safety Stop",
                handAction = BetHandAction.BET,
                cashOutHandState = FloatingHandState.WAITING,
                cashOutHandStatusText = if (it.timedAutoCashOutEnabled) "Paused" else "Off",
                recoveryState = GameRecoveryState.IDLE,
                recoveryStatusMessage = "Safety stopped: $reason",
                betLifecycleState = if (activeBet == null && pendingSettlementBets.isEmpty()) BetLifecycleState.WAITING_FOR_SIGNAL else it.betLifecycleState,
                roundTransitionStage = if (activeBet != null) RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT else RoundTransitionStage.IDLE
            )
        }
        repository.log(LogCategory.ERROR, "Fail-closed safety stop: $reason")
    }

    private suspend fun evaluateLiveBalanceAndRecalculateIfEligible(
        map: ScreenMap,
        config: StrategyConfig,
        hasActiveRecovery: Boolean
    ) {
        if (!map.gameWindowFound) return
        val rawBalance = map.balance
        val liveBalance = validBalanceObservation(rawBalance)
        if (liveBalance == null) {
            if (rawBalance != null) {
                repository.log(
                    LogCategory.SKIP,
                    "Rejected invalid balance observation",
                    "raw=$rawBalance prev=${repository.getLastVerifiedGameBalance()}"
                )
            }
            return
        }
        val prevBalance = repository.getLastVerifiedGameBalance()
        val observedAtMs = map.timestampMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        val accepted = repository.saveLastVerifiedGameBalance(liveBalance, observedAtMs)
        if (!accepted) {
            repository.log(
                LogCategory.SKIP,
                "Rejected stale balance observation",
                "observed=${StakeCalculator.formatStake(liveBalance)} at=$observedAtMs prev=${prevBalance?.let { StakeCalculator.formatStake(it) }} prevTs=${repository.getLastVerifiedGameBalanceTimestampMs()}"
            )
            return
        }
        lastObservedBalanceTimestampMs = maxOf(lastObservedBalanceTimestampMs, observedAtMs)
        if (prevBalance == null || kotlin.math.abs(prevBalance - liveBalance) > 0.001) {
            val delta = prevBalance?.let { liveBalance - it }
            repository.log(
                LogCategory.RESULT,
                "Balance observation updated",
                "before=${prevBalance?.let { StakeCalculator.formatStake(it) } ?: "none"} after=${StakeCalculator.formatStake(liveBalance)} delta=${delta?.let { StakeCalculator.formatStake(it) } ?: "n/a"}"
            )
        }
        repository.setBalanceVerifiedForCurrentSession(true)

        if (!config.autoBalanceBaseStakeEnabled) return

        val existingRef = repository.getLastAcceptedBalanceReference()
        if (existingRef == null) {
            repository.saveLastAcceptedBalanceReference(liveBalance)
            return
        }

        val growthPct = StakeCalculator.computeGrowthPercentage(liveBalance, existingRef)
        val dropPct = StakeCalculator.computeDropPercentage(liveBalance, existingRef)
        val growthReached = growthPct >= config.balanceGrowthRecalcPercentage
        val dropReached = dropPct >= config.balanceDropRecalcPercentage
        if (!growthReached && !dropReached) return

        val hasLiveOrPendingBet = activeBet != null || pendingSettlementBets.isNotEmpty() || isBetActionPending
        if (hasActiveRecovery || hasLiveOrPendingBet) {
            if (growthReached && !repository.isPendingGrowthRecalc()) {
                repository.setPendingGrowthRecalc(true)
                repository.setPendingDropRecalc(false)
                repository.log(
                    LogCategory.STRATEGY,
                    "Balance growth (+${StakeCalculator.formatStake(growthPct)}%) detected during recovery — recalculation deferred until recovery closes",
                    "balance=${StakeCalculator.formatStake(liveBalance)} ref=${StakeCalculator.formatStake(existingRef)}"
                )
            } else if (dropReached && !repository.isPendingDropRecalc()) {
                repository.setPendingDropRecalc(true)
                repository.log(
                    LogCategory.STRATEGY,
                    "Balance drop (-${StakeCalculator.formatStake(dropPct)}%) detected during recovery — recalculation deferred until recovery closes",
                    "balance=${StakeCalculator.formatStake(liveBalance)} ref=${StakeCalculator.formatStake(existingRef)}"
                )
            }
            return
        }

        progressionLock.withLock {
            val minPermitted = config.minPermittedBaseStake.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
            val currentBase = resolveEffectiveBaseStake(config)
            val rawCalculated = StakeCalculator.calculatePercentageBaseStake(liveBalance, config.baseStakePercentage)
            if (!rawCalculated.isFinite() || rawCalculated <= 0.0) return@withLock

            val nextBase: Double
            val logMessage: String
            if (growthReached) {
                nextBase = StakeCalculator.clampStake(
                    rawCalculated.coerceAtLeast(minPermitted),
                    config.minStake,
                    config.maxStake
                )
                logMessage = "Balance grew +${StakeCalculator.formatStake(growthPct)}% -> recalculated base stake ${StakeCalculator.formatStake(nextBase)}"
            } else {
                nextBase = StakeCalculator.applyDownwardStakeProtection(
                    calculatedStake = rawCalculated,
                    currentBaseStake = currentBase,
                    minPermittedBaseStake = minPermitted,
                    gameMinStake = config.minStake,
                    gameMaxStake = config.maxStake
                )
                logMessage = "Balance dropped -${StakeCalculator.formatStake(dropPct)}% -> protected base stake ${StakeCalculator.formatStake(nextBase)} (from ${StakeCalculator.formatStake(currentBase)})"
            }

            repository.saveCurrentCalculatedBaseStake(nextBase)
            repository.saveLastAcceptedBalanceReference(liveBalance)
            repository.setPendingGrowthRecalc(false)
            repository.setPendingDropRecalc(false)
            val savedAuth = repository.saveAuthoritativeProgression(nextBase, 0, 0.0)
            authoritativeProgressionVersion = savedAuth.version
            invalidatePreparedStakeState("Balance-based base stake recalculated")
            repository.log(
                LogCategory.STAKE,
                logMessage,
                "balance=${StakeCalculator.formatStake(liveBalance)} ref=${StakeCalculator.formatStake(existingRef)} pct=${config.baseStakePercentage}%"
            )
            _state.update {
                it.copy(
                    currentStake = nextBase,
                    effectiveBaseStake = nextBase,
                    consecutiveLosses = 0,
                    recoveryDeficit = 0.0
                )
            }
        }
    }

    suspend fun getAuthoritativeRecoveryState(config: StrategyConfig? = null): AuthoritativeRecoveryState {
        val cfg = config ?: repository.getConfig()
        val clampedBase = resolveEffectiveBaseStake(cfg)
        val auth = repository.getAuthoritativeProgression(clampedBase)
        return StakeCalculator.resolveAuthoritativeRecovery(
            config = cfg,
            progression = auth,
            hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
        )
    }

    private fun transitionRecoveryStage(next: RecoveryStageState) {
        _state.update { cur ->
            if (cur.recoveryStageState == next) return@update cur
            val nextHistory = (cur.recoveryStageHistory + next).takeLast(32)
            cur.copy(
                recoveryStageState = next,
                recoveryStageHistory = nextHistory
            )
        }
    }

    private fun isStaleSupersededBet(
        bet: ActiveBetRecord,
        currentAuthVersion: Long = authoritativeProgressionVersion
    ): Boolean {
        val persistedWinVer = maxOf(lastConfirmedWinVersion, repository.getLastConfirmedWinVersion())
        val persistedWinEpoch = maxOf(lastConfirmedWinEpoch, repository.getLastConfirmedWinEpoch())
        if (bet.roundEpochId > 0L && latestSettledBetEpoch > bet.roundEpochId) return true
        if (bet.roundEpochId > 0L && persistedWinEpoch > bet.roundEpochId) return true
        if (persistedWinVer > 0L && bet.progressionVersionAtBet in 1L until persistedWinVer) return true
        if (bet.progressionVersionAtBet > 0L && currentAuthVersion > bet.progressionVersionAtBet) {
            if ((bet.roundEpochId > 0L && latestSettledBetEpoch > bet.roundEpochId) ||
                (bet.roundEpochId > 0L && latestConfirmedBetEpoch > bet.roundEpochId)
            ) {
                return true
            }
        }
        return false
    }

    fun hasIdentifiedActiveGameSession(): Boolean =
        activeSessionSnapshot?.let {
            it.sessionActive && !it.intentionallyStopped && it.hasIdentifiedGameAndPlatform
        } == true

    fun currentSessionSnapshot(): GameSessionSnapshot? = activeSessionSnapshot

    fun markSignatureConsumed(signature: String) {
        if (signature.isNotBlank()) {
            consumedPatternSignatures.add(signature)
        }
    }

    suspend fun setCustomStrategyEnabledWithBaseline(
        strategy: com.example.data.model.CustomPatternStrategy,
        enabled: Boolean
    ) {
        if (enabled) {
            val crashes = repository.getCrashRecords()
            val latestCrashKey = crashes.lastOrNull()?.dedupKey
            val baselineKey = if (latestCrashKey != null) "baseline_${strategy.id}_$latestCrashKey" else null
            val enabledStrat = strategy.copy(
                isEnabled = true,
                currentlyReached = false,
                currentlyApproaching = false,
                lastEvaluatedRecordKey = latestCrashKey,
                lastTriggeredOccurrenceKey = baselineKey ?: strategy.lastTriggeredOccurrenceKey
            )
            repository.updateCustomStrategy(enabledStrat)
            if (crashes.isNotEmpty()) {
                val cfg = repository.getConfig()
                val batch = patternDetectionEngine.evaluateStrategiesOnCrashRecords(
                    strategies = listOf(enabledStrat.copy(lastEvaluatedRecordKey = null)),
                    crashRecords = crashes,
                    lowThreshold = cfg.lowThreshold,
                    bigThreshold = cfg.bigThreshold
                )
                batch.events.forEach { ev ->
                    repository.saveConsumedTriggerSignature(ev.occurrenceKey)
                    markSignatureConsumed(ev.occurrenceKey)
                }
            }
            baselineKey?.let { markSignatureConsumed(it) }
        } else {
            repository.updateCustomStrategy(
                strategy.copy(
                    isEnabled = false,
                    currentlyReached = false,
                    currentlyApproaching = false
                )
            )
        }
        repository.log(
            LogCategory.STRATEGY,
            "${strategy.name} ${if (enabled) "enabled" else "disabled"}"
        )
    }

    suspend fun consumeBaselineForRule(rule: com.example.data.model.StrategyRule) {
        val recentRounds = repository.getRecentRounds()
        val nowMs = System.currentTimeMillis()
        val progFromRounds = StrategyEvaluator.computeRuleProgress(rule, recentRounds, consumedPatternSignatures, nowMs)
        if (progFromRounds.isMatched && progFromRounds.triggerSignature.isNotBlank()) {
            consumedPatternSignatures.add(progFromRounds.triggerSignature)
            repository.saveConsumedTriggerSignature(progFromRounds.triggerSignature)
        }
        if (liveRecordedMultipliers.isNotEmpty()) {
            val latestOrder = (liveMultiplierSequenceCounter - 1L).coerceAtLeast((liveRecordedMultipliers.size - 1).toLong())
            val synthetic = liveRecordedMultipliers.mapIndexed { idx, m ->
                RoundRecord(
                    roundId = "M-${(latestOrder - idx).coerceAtLeast(0L)}",
                    timestampMs = nowMs - idx * 5000L,
                    crashMultiplier = m
                )
            }
            val progFromLive = StrategyEvaluator.computeRuleProgress(rule, synthetic, consumedPatternSignatures, nowMs)
            if (progFromLive.isMatched && progFromLive.triggerSignature.isNotBlank()) {
                consumedPatternSignatures.add(progFromLive.triggerSignature)
                repository.saveConsumedTriggerSignature(progFromLive.triggerSignature)
            }
        }
    }

    init {
        initJob = scope.launch {
            repository.ensureInitialized()
            progressionLock.withLock {
                val config = repository.getConfig()
                val clampedBase = resolveEffectiveBaseStake(config)
                val handAutoBet = repository.isHandAutoBetEnabled()
                val hasTarget = (calibratedBetBounds ?: calibratedHandBounds) != null
                val hasCashOutTarget = (calibratedCashOutBounds ?: calibratedCashOutHandBounds) != null
                consumedPatternSignatures.addAll(repository.getConsumedTriggerSignatures())
                outcomeAppliedSignatures.addAll(repository.getOutcomeAppliedSignatures())
                val appExitedPersisted = repository.isAppExited()
                val restoredSession = repository.getGameSessionSnapshot()
                val validSessionToRestore = if (appExitedPersisted) null else {
                    restoredSession?.takeIf { it.sessionActive && !it.intentionallyStopped }
                }
                var auth = repository.getAuthoritativeProgression(clampedBase)
                lastConfirmedWinVersion = maxOf(lastConfirmedWinVersion, repository.getLastConfirmedWinVersion())
                lastConfirmedWinEpoch = maxOf(lastConfirmedWinEpoch, repository.getLastConfirmedWinEpoch())
                val rawLosses = auth.consecutiveLosses
                val rawDeficit = auth.recoveryDeficit
                val rawStake = auth.currentStake
                val validRecovery = (rawLosses > 0 || rawDeficit > 0.01) &&
                    config.afterLoss != AfterLossMode.KEEP
                val savedStake = if (validRecovery) {
                    StakeCalculator.clampStake(rawStake.coerceAtLeast(clampedBase), config.minStake, config.maxStake)
                } else {
                    clampedBase
                }
                val savedLosses = if (validRecovery) rawLosses else 0
                val savedDeficit = if (validRecovery) rawDeficit else 0.0
                if (auth.version == 0L ||
                    (!validRecovery && (rawLosses != 0 || rawDeficit > 0.01 || kotlin.math.abs(rawStake - savedStake) > 0.01)) ||
                    kotlin.math.abs(rawStake - savedStake) > 0.001
                ) {
                    auth = repository.saveAuthoritativeProgression(savedStake, savedLosses, savedDeficit)
                }
                authoritativeProgressionVersion = auth.version
                if (validRecovery && config.continuousRecoveryPinkAbove10x) {
                    val savedOwner = repository.getSavedContinuousRecoveryOwner()
                    val resolvedOwner = com.example.data.model.ContinuousRecoveryStrategyId.fromId(savedOwner?.first)
                    if (resolvedOwner != null) {
                        activeContinuousRecoveryOwner = resolvedOwner
                        activeContinuousRecoveryRuleDbId = savedOwner?.second
                        activeContinuousRecoveryName = savedOwner?.third ?: resolvedOwner.displayName
                    } else {
                        clearContinuousRecoveryOwner()
                    }
                } else {
                    clearContinuousRecoveryOwner()
                }
                if (validSessionToRestore != null) {
                    if (activeBet == null) {
                        activeBet = validSessionToRestore.activeBet?.toActiveBetRecord()
                    }
                    activeBet?.let {
                        latestConfirmedBetEpoch = maxOf(latestConfirmedBetEpoch, it.roundEpochId)
                    }
                    if (pendingSettlementBets.isEmpty()) {
                        val toRestore = validSessionToRestore.pendingSettlementBets.ifEmpty {
                            listOfNotNull(validSessionToRestore.pendingSettlementBet)
                        }
                        var maxRestoredEpoch = 0L
                        var droppedSuperseded = 0
                        toRestore.forEach { snapItem ->
                            val restored = snapItem.toActiveBetRecord()
                            val supersededByConfirmedWin =
                                (lastConfirmedWinVersion > 0L && restored.progressionVersionAtBet in 1L until lastConfirmedWinVersion) ||
                                    (restored.roundEpochId > 0L && lastConfirmedWinEpoch > restored.roundEpochId)
                            if (supersededByConfirmedWin) {
                                droppedSuperseded++
                                settledBetSignatures.add(restored.roundSignature)
                                return@forEach
                            }
                            val ts = restored.createdAtMs.takeIf { it > 0L }
                                ?: validSessionToRestore.pendingCreatedAtMs.takeIf { it > 0L }
                                ?: restored.placedAtMs
                            pendingSettlementBets.add(
                                restored.copy(
                                    createdAtMs = ts,
                                    canClaimScreenBanner = true
                                )
                            )
                            maxRestoredEpoch = maxOf(maxRestoredEpoch, restored.roundEpochId)
                        }
                        if (droppedSuperseded > 0) {
                            repository.log(
                                LogCategory.SKIP,
                                "Dropped $droppedSuperseded superseded pending settlement(s) older than confirmed win",
                                "lastConfirmedWinVersion=$lastConfirmedWinVersion lastConfirmedWinEpoch=$lastConfirmedWinEpoch"
                            )
                        }
                        if (activeBet == null && pendingSettlementBets.isNotEmpty()) {
                            roundEpochCounter = maxOf(roundEpochCounter, maxRestoredEpoch + 1L)
                        }
                    }
                    val normalizedRecovery = when (validSessionToRestore.recoveryState) {
                        GameRecoveryState.REOPENING_GAME,
                        GameRecoveryState.VERIFYING_GAME,
                        GameRecoveryState.RESTORING_SESSION,
                        GameRecoveryState.READY_TO_RESUME -> GameRecoveryState.RECOVERY_PENDING
                        else -> validSessionToRestore.recoveryState
                    }
                    activeSessionSnapshot = validSessionToRestore.copy(
                        currentStake = savedStake,
                        consecutiveLosses = savedLosses,
                        recoveryDeficit = savedDeficit,
                        recoveryState = normalizedRecovery
                    )
                    sessionIntentionallyStopped = false
                } else {
                    activeSessionSnapshot = restoredSession
                    sessionIntentionallyStopped = appExitedPersisted || (restoredSession?.intentionallyStopped ?: false)
                    if (validSessionToRestore != null &&
                        !GameAdapterRegistry.isGenericGameIdentity(validSessionToRestore.gameId, validSessionToRestore.gameTitle)
                    ) {
                        lockedSessionGameId = validSessionToRestore.gameId
                        lockedSessionGameTitle = validSessionToRestore.gameTitle.takeIf { it.isNotBlank() }
                    }
                }
                val restoredRecoveryState = activeSessionSnapshot
                    ?.takeIf { it.sessionActive && !it.intentionallyStopped }
                    ?.recoveryState
                    ?: GameRecoveryState.IDLE
                val restoredRecoveryMsg = activeSessionSnapshot
                    ?.takeIf { it.sessionActive && !it.intentionallyStopped && it.recoveryState.isInRecoveryFlow }
                    ?.recoveryStatusMessage
                    ?.ifBlank { null }
                val restoredLifecycleState = when {
                    activeBet != null -> BetLifecycleState.WAITING_FOR_RESULT
                    pendingSettlementBets.any { it.isTapUncertain } -> BetLifecycleState.BET_DISPATCHED
                    else -> BetLifecycleState.WAITING_FOR_SIGNAL
                }
                val resolvedRecovery = StakeCalculator.resolveAuthoritativeRecovery(
                    config = config,
                    progression = auth,
                    hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
                )
                val restoredRecoveryStage = when {
                    activeBet != null && resolvedRecovery.isRecoveryActive -> RecoveryStageState.BET_PLACED_WITH_RECOVERY_STAKE
                    pendingSettlementBets.isNotEmpty() && resolvedRecovery.isRecoveryActive -> RecoveryStageState.OUTCOME_PENDING_VERIFICATION
                    else -> resolvedRecovery.stage
                }
                val safetyStoppedPersisted = repository.isStoppedInvalidBalanceOrStake()
                val safetyReasonPersisted = repository.getStoppedInvalidBalanceReason()
                if (safetyStoppedPersisted) {
                    repository.setHandAutoBetEnabled(false)
                    sessionIntentionallyStopped = true
                }
                val effectiveHandAutoBet = if (safetyStoppedPersisted) false else handAutoBet
                val restoredPausedReconnecting = !safetyStoppedPersisted &&
                    !appExitedPersisted &&
                    validSessionToRestore?.wasAutomationRunning == true &&
                    restoredRecoveryState.isInRecoveryFlow
                _state.update {
                    it.copy(
                        currentStake = savedStake,
                        effectiveBaseStake = clampedBase,
                        consecutiveLosses = savedLosses,
                        recoveryDeficit = savedDeficit,
                        balance = it.balance ?: repository.getLastVerifiedGameBalance(),
                        handAutoBetEnabled = effectiveHandAutoBet,
                        isSafetyStopped = safetyStoppedPersisted,
                        isPausedReconnecting = restoredPausedReconnecting,
                        monitorStatusLabel = when {
                            safetyStoppedPersisted -> "Safety Stopped"
                            restoredPausedReconnecting -> "Reconnecting"
                            else -> it.monitorStatusLabel
                        },
                        statusLine = if (safetyStoppedPersisted) {
                            "Stopped (Safety): ${safetyReasonPersisted ?: "invalid balance or stake"}"
                        } else {
                            it.statusLine
                        },
                        afterLossMode = config.afterLoss,
                        targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
                        gameName = validSessionToRestore?.gameTitle?.ifBlank { it.gameName } ?: it.gameName,
                        siteUrl = validSessionToRestore?.siteName?.ifBlank { it.siteUrl } ?: it.siteUrl,
                        recoveryState = restoredRecoveryState,
                        recoveryStatusMessage = restoredRecoveryMsg,
                        betTargetDetected = hasTarget,
                        betTargetSummary = if (hasTarget) {
                            "Bet target calibrated"
                        } else {
                            "Drag BET hand onto game Bet button"
                        },
                        cashOutTargetDetected = hasCashOutTarget,
                        cashOutTargetSummary = if (hasCashOutTarget) {
                            "Cash Out target calibrated"
                        } else {
                            "Drag CASHOUT hand onto game Cash Out button"
                        },
                        timedAutoCashOutEnabled = config.timedAutoCashOutEnabled,
                        timedAutoCashOutSeconds = config.timedAutoCashOutSeconds,
                        gameAutoCashOutEnabled = config.gameAutoCashOutEnabled,
                        continuousRecoveryEnabled = config.continuousRecoveryPinkAbove10x,
                        isContinuousRecoveryActive = activeContinuousRecoveryOwner != null,
                        continuousRecoveryStrategyId = activeContinuousRecoveryOwner,
                        continuousRecoveryStrategyName = activeContinuousRecoveryName,
                        betLifecycleState = restoredLifecycleState,
                        recoveryStageState = restoredRecoveryStage
                    )
                }
            }
            lastPersistedCrashTsMs = repository.getCrashRecords().maxOfOrNull { it.crashTimestamp } ?: 0L
            lastObservedBalanceTimestampMs = repository.getLastVerifiedGameBalanceTimestampMs()
            roundCounter = maxOf(roundCounter, repository.getMaxStoredRoundNumber("R-").toLong())
            noBetCounter = maxOf(noBetCounter, repository.getMaxStoredRoundNumber("NB-").toLong())
        }
        startAlarmStateObserver()
        startPeriodicTimerTick()
    }

    private fun isTestCoroutineScope(): Boolean {
        val interceptorName = scope.coroutineContext[kotlin.coroutines.ContinuationInterceptor]?.javaClass?.name.orEmpty()
        return interceptorName.contains("TestDispatcher") || interceptorName.contains("TestCoroutine")
    }

    private fun startPeriodicTimerTick() {
        if (isTestCoroutineScope()) return
        timerTickJob?.cancel()
        timerTickJob = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(5_000L)
                runCatching { tickTimeSchedules(System.currentTimeMillis()) }
            }
        }
    }

    private fun startConfiguredHeartbeat(currentScheduler: ScanScheduler, intervalMs: Long) {
        currentScheduler.startHeartbeat(
            scope = scope,
            intervalMs = intervalMs.coerceAtLeast(500L),
            preferredBetPanelBoundsProvider = { calibratedBetBounds ?: calibratedHandBounds },
            preferredCashOutPanelBoundsProvider = { activeCashOutScanBounds() },
            activeRecoveryProvider = { hasActiveRecoveryFlow() },
            missingGameProvider = {
                activeSessionSnapshot?.recoveryState == GameRecoveryState.GAME_MISSING && !isBetActionPending
            },
            onHeartbeatError = { err ->
                exitAlarmContext?.let { ctx ->
                    com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(
                        ctx,
                        "AutomationEngine.heartbeatScan",
                        err
                    )
                }
                scope.launch {
                    repository.log(
                        LogCategory.ERROR,
                        "Heartbeat scan error (loop kept alive)",
                        err.message ?: err.javaClass.simpleName
                    )
                }
            },
            onHeartbeatScan = { map ->
                processScreenMap(map, allowAutoBet = true)
            }
        )
        _state.update {
            it.copy(isHeartbeatActive = it.isRunning && currentScheduler.isHeartbeatActive)
        }
    }

    private suspend fun ensureHeartbeatAlive(reason: String) {
        if (!_state.value.isRunning || isStarting || sessionIntentionallyStopped || repository.isAppExited()) {
            if (!_state.value.isRunning && _state.value.isHeartbeatActive) {
                _state.update { it.copy(isHeartbeatActive = false) }
            }
            return
        }
        if (isTestCoroutineScope()) {
            return
        }
        val currentScheduler = scheduler
        if (currentScheduler == null || driver == null || !_state.value.serviceConnected) {
            _state.update {
                it.copy(
                    isRunning = false,
                    isHeartbeatActive = false,
                    monitorStatusLabel = if (_state.value.serviceConnected) "Error" else "Disconnected",
                    statusLine = "Stopped: accessibility connection unavailable ($reason)"
                )
            }
            repository.log(
                LogCategory.ERROR,
                "Heartbeat watchdog stopped running state: scheduler or service unavailable",
                "reason=$reason"
            )
            return
        }
        if (currentScheduler.isHeartbeatActive) {
            if (!_state.value.isHeartbeatActive) {
                _state.update { it.copy(isHeartbeatActive = true) }
            }
            return
        }
        val cfg = repository.getConfig()
        startConfiguredHeartbeat(currentScheduler, cfg.scanHeartbeatMs)
        if (currentScheduler.isHeartbeatActive) {
            _state.update { it.copy(isHeartbeatActive = true) }
            repository.log(
                LogCategory.DETECTION,
                "Heartbeat watchdog restarted monitoring scan loop",
                "reason=$reason"
            )
        } else {
            _state.update {
                it.copy(
                    isRunning = false,
                    isHeartbeatActive = false,
                    monitorStatusLabel = "Error",
                    statusLine = "Error: Monitoring loop stopped — tap Start"
                )
            }
            repository.log(
                LogCategory.ERROR,
                "Heartbeat watchdog failed to restart scan loop — forced stopped",
                "reason=$reason"
            )
        }
    }

    suspend fun tickTimeSchedules(nowMs: Long = System.currentTimeMillis()) {
        repository.refreshDayBounds(nowMs)
        if (!_state.value.isRunning || sessionIntentionallyStopped || repository.isAppExited()) {
            if (!_state.value.isRunning && _state.value.isHeartbeatActive) {
                _state.update { it.copy(isHeartbeatActive = false) }
            }
            return
        }
        ensureHeartbeatAlive("periodic_watchdog")
        try {
            val config = repository.getConfig()
            val customStrategies = repository.getCustomStrategies()
            if (customStrategies.isEmpty()) return
            val crashes = repository.getCrashRecords()
            val timeBatch = patternDetectionEngine.evaluateTimeSchedulesTick(
                strategies = customStrategies,
                crashRecords = crashes,
                bigThreshold = config.bigThreshold,
                nowMs = nowMs
            )
            val byId = customStrategies.associateBy { it.id }
            timeBatch.updatedStrategies.forEach { upd ->
                if (byId[upd.id] != upd) {
                    repository.updateCustomStrategy(upd)
                }
            }
            if (timeBatch.newOccurrences.isNotEmpty()) {
                repository.recordPatternOccurrences(timeBatch.newOccurrences)
            }
            if (timeBatch.events.isNotEmpty()) {
                val settings = repository.getNotificationSettings()
                timeBatch.events.forEach { ev ->
                    strategyNotificationManager?.dispatchPatternAlert(ev, settings, nowMs)
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (err: Throwable) {
            exitAlarmContext?.let { ctx ->
                com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(ctx, "AutomationEngine.tickTimeSchedules", err)
            }
            repository.log(
                LogCategory.ERROR,
                "Time schedule evaluation failed",
                err.message ?: err.javaClass.simpleName
            )
        }
    }

    fun attachStrategyNotificationManager(manager: StrategyNotificationManager) {
        this.strategyNotificationManager = manager
    }

    fun attachPatternAlertManager(manager: com.example.service.PatternAlertManager) {
        this.patternAlertManager = manager
        startAlarmStateObserver()
    }

    private fun startAlarmStateObserver() {
        alarmObserverJob?.cancel()
        val mgr = patternAlertManager
        alarmObserverJob = scope.launch {
            if (mgr != null) {
                kotlinx.coroutines.flow.combine(
                    mgr.isAlarmActiveFlow,
                    mgr.activeAlarmTitleFlow,
                    AlarmAudioController.isAlarmRinging,
                    AlarmAudioController.activeAlarmTitle
                ) { mgrActive, mgrTitle, audioActive, audioTitle ->
                    val anyActive = mgrActive || audioActive
                    val title = mgrTitle ?: audioTitle
                    anyActive to title
                }.collect { (active, title) ->
                    _state.update { it.copy(isAlarmActive = active, activeAlarmTitle = title) }
                }
            } else {
                kotlinx.coroutines.flow.combine(
                    AlarmAudioController.isAlarmRinging,
                    AlarmAudioController.activeAlarmTitle
                ) { audioActive, audioTitle ->
                    audioActive to audioTitle
                }.collect { (active, title) ->
                    _state.update { it.copy(isAlarmActive = active, activeAlarmTitle = title) }
                }
            }
        }
    }

    fun cancelActiveAlarm() {
        patternAlertManager?.cancelAlarm()
        AlarmAudioController.stopAlarm()
        _state.update { it.copy(isAlarmActive = false, activeAlarmTitle = null) }
        scope.launch {
            repository.log(LogCategory.STRATEGY, "Alarm silenced by user")
        }
    }

    fun syncStakeWithConfig(resetProgression: Boolean = false) {
        scope.launch {
            initJob?.join()
            progressionLock.withLock {
                val config = repository.getConfig()
                val safeTarget = config.cashOutTarget.coerceAtLeast(1.01)
                val clampedBase = resolveEffectiveBaseStake(config)
                val auth = repository.getAuthoritativeProgression(clampedBase)
                val curState = _state.value
                val snap = activeSessionSnapshot
                val hasPreservedSession = !sessionIntentionallyStopped &&
                    !repository.isAppExited() &&
                    snap != null &&
                    snap.sessionActive &&
                    (snap.wasAutomationRunning ||
                        snap.hasIdentifiedGameAndPlatform ||
                        snap.recoveryState.isInRecoveryFlow ||
                        snap.activeBet != null ||
                        snap.pendingSettlementBets.isNotEmpty() ||
                        snap.pendingSettlementBet != null)
                val effectiveLosses = if (auth.version >= authoritativeProgressionVersion) auth.consecutiveLosses else curState.consecutiveLosses
                val effectiveDeficit = if (auth.version >= authoritativeProgressionVersion) auth.recoveryDeficit else curState.recoveryDeficit
                val effectiveRawStake = if (auth.version >= authoritativeProgressionVersion) auth.currentStake else curState.currentStake
                val inRecovery = effectiveLosses > 0 ||
                    effectiveDeficit > 0.01 ||
                    activeContinuousRecoveryOwner != null
                val betLive = activeBet != null || pendingSettlementBets.isNotEmpty() || isBetActionPending
                val allowReset = resetProgression && !betLive
                val idleReset = !curState.isRunning && !hasPreservedSession && !inRecovery && !betLive && config.resetAfterWin
                val updatedStake = when {
                    allowReset -> clampedBase
                    idleReset -> clampedBase
                    else -> StakeCalculator.clampStake(effectiveRawStake, config.minStake, config.maxStake)
                }
                val updatedLosses = if (allowReset) 0 else effectiveLosses
                val updatedDeficit = if (allowReset) 0.0 else effectiveDeficit
                val latestAuth = if (!betLive && (allowReset ||
                    kotlin.math.abs(updatedStake - auth.currentStake) > 0.001 ||
                    updatedLosses != auth.consecutiveLosses ||
                    kotlin.math.abs(updatedDeficit - auth.recoveryDeficit) > 0.001)
                ) {
                    val saved = repository.saveAuthoritativeProgression(updatedStake, updatedLosses, updatedDeficit)
                    authoritativeProgressionVersion = saved.version
                    invalidatePreparedStakeState("Stake config/progression updated")
                    saved
                } else {
                    authoritativeProgressionVersion = maxOf(authoritativeProgressionVersion, auth.version)
                    auth
                }
                if (!config.timedAutoCashOutEnabled) {
                    invalidateTimedCashOut("Timed Auto Cashout disabled in settings", markSignatureInvalid = false)
                }
                val currentVerifiedTarget = _state.value.gameAutoCashOutVerifiedTarget
                val currentRequestedTarget = _state.value.gameAutoCashOutRequestedTarget
                val targetChanged = currentRequestedTarget == null ||
                    kotlin.math.abs(currentRequestedTarget - config.gameAutoCashOutTarget) > 0.001 ||
                    (currentVerifiedTarget != null && kotlin.math.abs(currentVerifiedTarget - config.gameAutoCashOutTarget) > 0.001)

                if (!config.gameAutoCashOutEnabled || targetChanged) {
                    autoCashOutManager.invalidate("Game Auto Cash Out target updated", clearSessionFallback = true)
                    _state.update {
                        it.copy(
                            gameAutoCashOutEnabled = config.gameAutoCashOutEnabled,
                            gameAutoCashOutStatus = if (config.gameAutoCashOutEnabled) AutoCashOutConfigStatus.SCAN_REQUIRED else AutoCashOutConfigStatus.NOT_DETECTED,
                            gameAutoCashOutVerifiedTarget = if (config.gameAutoCashOutEnabled) null else it.gameAutoCashOutVerifiedTarget,
                            gameAutoCashOutVerifiedReady = false,
                            gameAutoCashOutRequestedTarget = if (config.gameAutoCashOutEnabled) config.gameAutoCashOutTarget else null
                        )
                    }
                }
                if (config.gameAutoCashOutEnabled && _state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY) {
                    if (!sessionIntentionallyStopped && !repository.isAppExited()) {
                        acoPriorityRequested.set(true)
                        ensureAcoMonitorRunning()
                    }
                    scheduler?.lastScreenMap?.takeIf { it.gameWindowFound }?.let { liveMap ->
                        maybeScheduleProactiveAutoCashOutConfig(
                            map = liveMap,
                            knownConfig = config,
                            preferredBounds = activeTargetBounds() ?: liveMap.betButton?.bounds,
                            ignoreThrottle = true
                        )
                    }
                } else if (!config.gameAutoCashOutEnabled) {
                    acoPriorityRequested.set(false)
                    stopAcoMonitor("Game Auto Cash Out disabled")
                }
                if (!config.continuousRecoveryPinkAbove10x || config.afterLoss == AfterLossMode.KEEP || allowReset) {
                    clearContinuousRecoveryOwner()
                }
                val resolvedRecovery = StakeCalculator.resolveAuthoritativeRecovery(
                    config = config,
                    progression = latestAuth,
                    hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
                )
                snap?.takeIf { !sessionIntentionallyStopped && !repository.isAppExited() && it.sessionActive }?.let { s ->
                    val syncedSnap = s.copy(
                        currentStake = latestAuth.currentStake,
                        consecutiveLosses = latestAuth.consecutiveLosses,
                        recoveryDeficit = latestAuth.recoveryDeficit,
                        handAutoBetEnabled = repository.isHandAutoBetEnabled(),
                        intentionallyStopped = false,
                        baseStake = clampedBase,
                        afterLossMode = config.afterLoss,
                        addAmount = config.addAmount,
                        stopAfterLosses = config.stopAfterLosses,
                        targetMultiplier = safeTarget,
                        autoCashOutEnabled = config.gameAutoCashOutEnabled,
                        autoCashOutTarget = config.gameAutoCashOutTarget,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    activeSessionSnapshot = syncedSnap
                    repository.saveGameSessionSnapshot(syncedSnap)
                }
                val safetyBlockedNow = repository.isStoppedInvalidBalanceOrStake()
                _state.update {
                    it.copy(
                        currentStake = updatedStake,
                        effectiveBaseStake = clampedBase,
                        consecutiveLosses = updatedLosses,
                        recoveryDeficit = updatedDeficit,
                        afterLossMode = config.afterLoss,
                        targetMultiplier = safeTarget,
                        timedAutoCashOutEnabled = config.timedAutoCashOutEnabled,
                        timedAutoCashOutSeconds = config.timedAutoCashOutSeconds,
                        continuousRecoveryEnabled = config.continuousRecoveryPinkAbove10x,
                        isContinuousRecoveryActive = activeContinuousRecoveryOwner != null,
                        continuousRecoveryStrategyId = activeContinuousRecoveryOwner,
                        continuousRecoveryStrategyName = activeContinuousRecoveryName,
                        recoveryStageState = if (!betLive) resolvedRecovery.stage else it.recoveryStageState,
                        isSafetyStopped = safetyBlockedNow,
                        monitorStatusLabel = if (!safetyBlockedNow && it.isSafetyStopped && !it.isRunning) "Idle" else it.monitorStatusLabel,
                        statusLine = if (!safetyBlockedNow && it.isSafetyStopped && !it.isRunning) "Stopped: press Start to watch the game" else it.statusLine
                    )
                }
            }
        }
    }

    suspend fun resetProgressionToBase(): Double {
        initJob?.join()
        return progressionLock.withLock {
            val config = repository.getConfig()
            val base = resolveEffectiveBaseStake(config)
            if (activeBet == null && pendingSettlementBets.isEmpty() && !isBetActionPending) {
                val saved = repository.saveAuthoritativeProgression(base, 0, 0.0)
                authoritativeProgressionVersion = saved.version
                invalidatePreparedStakeState("Progression reset to base")
                clearContinuousRecoveryOwner()
                activeSessionSnapshot?.takeIf { !sessionIntentionallyStopped && !repository.isAppExited() && it.sessionActive }?.let { s ->
                    val updatedSnap = s.copy(
                        currentStake = saved.currentStake,
                        consecutiveLosses = saved.consecutiveLosses,
                        recoveryDeficit = saved.recoveryDeficit,
                        handAutoBetEnabled = repository.isHandAutoBetEnabled(),
                        baseStake = config.baseStake,
                        afterLossMode = config.afterLoss,
                        addAmount = config.addAmount,
                        stopAfterLosses = config.stopAfterLosses,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    activeSessionSnapshot = updatedSnap
                    repository.saveGameSessionSnapshot(updatedSnap)
                }
                _state.update {
                    it.copy(
                        currentStake = base,
                        effectiveBaseStake = base,
                        consecutiveLosses = 0,
                        recoveryDeficit = 0.0,
                        afterLossMode = config.afterLoss,
                        targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
                        timedAutoCashOutEnabled = config.timedAutoCashOutEnabled,
                        timedAutoCashOutSeconds = config.timedAutoCashOutSeconds,
                        continuousRecoveryEnabled = config.continuousRecoveryPinkAbove10x,
                        isContinuousRecoveryActive = false,
                        continuousRecoveryStrategyId = null,
                        continuousRecoveryStrategyName = null,
                        recoveryStageState = RecoveryStageState.NO_RECOVERY_REQUIRED
                    )
                }
                base
            } else {
                val auth = repository.getAuthoritativeProgression(base)
                StakeCalculator.clampStake(auth.currentStake, config.minStake, config.maxStake)
            }
        }
    }

    fun attachAccessibility(driver: AutoTouchDriver, scheduler: ScanScheduler) {
        this.driver = driver
        this.scheduler = scheduler
        driver.screenContextProvider = {
            this@AutomationEngine.scheduler?.lastScreenMap ?: driver.lastScreenContext
        }
        driver.sessionContextProvider = {
            val snap = activeSessionSnapshot
            val game = snap?.gameTitle?.takeIf { it.isNotBlank() } ?: _state.value.gameName
            val active = !repository.isAppExited() &&
                !sessionIntentionallyStopped &&
                (_state.value.isRunning || snap?.sessionActive == true)
            game to active
        }
        val previousAuditListener = driver.onTouchAudit
        driver.onTouchAudit = { ev ->
            previousAuditListener?.invoke(ev)
            val cat = if (ev.decision == TouchAuditDecision.REJECTED_EXIT_GUARD) {
                LogCategory.ERROR
            } else {
                LogCategory.DETECTION
            }
            scope.launch {
                repository.log(cat, ev.toLogSummary(), ev.toLogDetails())
            }
        }
        this.betSequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            timeProvider = { elapsedRealtimeProvider() },
            onLog = { cat, msg, details -> repository.log(cat, msg, details) },
            authoritativeProgressionProvider = {
                val fallbackBase = _state.value.currentStake.takeIf { it > 0.0 } ?: 10.0
                repository.getAuthoritativeProgression(fallbackBase)
            },
            hasContinuousRecoveryOwnerProvider = { activeContinuousRecoveryOwner != null },
            onRecoveryStageChanged = { stage -> transitionRecoveryStage(stage) }
        )
        _state.update { it.copy(serviceConnected = true) }
        reconnectResumeJob?.cancel()
        if (!_state.value.isRunning && !isStarting) {
            reconnectResumeJob = scope.launch {
                initJob?.join()
                if (repository.isStoppedInvalidBalanceOrStake()) {
                    val reason = repository.getStoppedInvalidBalanceReason() ?: "invalid balance or stake"
                    repository.setHandAutoBetEnabled(false)
                    _state.update {
                        it.copy(
                            isRunning = false,
                            isHeartbeatActive = false,
                            isPausedReconnecting = false,
                            isSafetyStopped = true,
                            handAutoBetEnabled = false,
                            monitorStatusLabel = "Safety Stopped",
                            statusLine = "Stopped (Safety): $reason"
                        )
                    }
                    repository.log(LogCategory.ERROR, "Auto-resume blocked: fail-closed safety stop active ($reason)")
                    return@launch
                }
                val snap = activeSessionSnapshot
                val canResume = !sessionIntentionallyStopped &&
                    !repository.isAppExited() &&
                    this@AutomationEngine.scheduler != null &&
                    !_state.value.isRunning &&
                    !isStarting &&
                    (pausedByAccessibilityInterruption ||
                        repository.isHandAutoBetEnabled() ||
                        (snap != null && snap.sessionActive && snap.wasAutomationRunning))
                if (canResume) {
                    val resumeReason = if (pausedByAccessibilityInterruption ||
                        (snap != null && snap.sessionActive && snap.wasAutomationRunning)
                    ) {
                        "Accessibility reconnected — resuming preserved session cleanly"
                    } else {
                        "Accessibility connected with Auto Bet ON — arming live monitoring"
                    }
                    repository.log(LogCategory.DETECTION, resumeReason)
                    start(fromReconnect = true)
                }
            }
        } else if (_state.value.isRunning && !isStarting && !isTestCoroutineScope()) {
            scope.launch {
                ensureHeartbeatAlive("accessibility_reconnected")
            }
        }
    }

    fun onAccessibilityInterrupt(reason: String = "accessibility onInterrupt") {
        invalidatePreparedStakeState("Accessibility interrupt callback: $reason", bumpSessionGeneration = false)
        scope.launch {
            repository.log(
                LogCategory.DETECTION,
                "Accessibility interrupt notification received — preserving active monitoring",
                reason
            )
        }
    }

    fun pauseForAccessibilityInterruption(reason: String = "accessibility interrupted", detached: Boolean = false) {
        val snap = activeSessionSnapshot
        val hasResumableSession = !sessionIntentionallyStopped &&
            !repository.isAppExited() &&
            !repository.isStoppedInvalidBalanceOrStake() &&
            (_state.value.isRunning || (snap != null && snap.sessionActive && snap.wasAutomationRunning))
        if (!hasResumableSession) {
            if (detached) {
                stop(reason)
            }
            return
        }
        reconnectResumeJob?.cancel()
        reconnectResumeJob = null
        startJob?.cancel()
        startJob = null
        scheduler?.stopHeartbeat()
        stopAcoMonitor(reason)
        invalidateTimedCashOut("Paused: $reason", markSignatureInvalid = false)
        invalidatePreparedStakeState("Accessibility paused: $reason", bumpSessionGeneration = true)
        pausedByAccessibilityInterruption = true
        sessionIntentionallyStopped = false
        if (detached) {
            this.scheduler = null
            this.driver = null
            this.betSequence = null
        }
        val defaultBase = snap?.baseStake ?: _state.value.currentStake
        val auth = repository.getAuthoritativeProgression(defaultBase)
        val handAutoBet = repository.isHandAutoBetEnabled()
        val preservedSnap = (snap ?: GameSessionSnapshot(
            sessionActive = true,
            intentionallyStopped = false,
            wasAutomationRunning = true,
            handAutoBetEnabled = handAutoBet,
            currentStake = auth.currentStake,
            consecutiveLosses = auth.consecutiveLosses,
            recoveryDeficit = auth.recoveryDeficit,
            activeBet = activeBet?.toSnapshot(),
            pendingSettlementBet = pendingSettlementBets.firstOrNull()?.toSnapshot(),
            pendingSettlementBets = pendingSettlementBets.map { it.toSnapshot() }
        )).copy(
            sessionActive = true,
            intentionallyStopped = false,
            wasAutomationRunning = true,
            handAutoBetEnabled = handAutoBet,
            currentStake = auth.currentStake,
            consecutiveLosses = auth.consecutiveLosses,
            recoveryDeficit = auth.recoveryDeficit,
            activeBet = activeBet?.toSnapshot(),
            pendingSettlementBet = pendingSettlementBets.firstOrNull()?.toSnapshot(),
            pendingSettlementBets = pendingSettlementBets.map { it.toSnapshot() },
            recoveryState = GameRecoveryState.RECOVERY_PENDING,
            recoveryStatusMessage = "Reconnecting ($reason)",
            updatedAtMs = System.currentTimeMillis()
        )
        activeSessionSnapshot = preservedSnap
        repository.saveGameSessionSnapshot(preservedSnap)
        _state.update {
            it.copy(
                isRunning = false,
                isHeartbeatActive = false,
                isPausedReconnecting = true,
                serviceConnected = if (detached) false else it.serviceConnected,
                monitorStatusLabel = "Reconnecting",
                statusLine = "Paused: $reason (preserving session)",
                recoveryState = GameRecoveryState.RECOVERY_PENDING,
                recoveryStatusMessage = "Reconnecting ($reason)",
                handState = if (activeBet != null) FloatingHandState.LOCKED else FloatingHandState.WAITING,
                handStatusText = if (detached) "Disconnected" else "Reconnecting",
                cashOutHandState = FloatingHandState.WAITING,
                cashOutHandStatusText = if (!it.timedAutoCashOutEnabled) "Off" else if (detached) "Disconnected" else "Paused"
            )
        }
        scope.launch {
            repository.log(LogCategory.DETECTION, "Session paused on $reason — state & recovery preserved")
        }
    }

    fun detachAccessibility() {
        val snap = activeSessionSnapshot
        val shouldPreserve = !sessionIntentionallyStopped &&
            !repository.isAppExited() &&
            !repository.isStoppedInvalidBalanceOrStake() &&
            (_state.value.isRunning || (snap != null && snap.sessionActive && snap.wasAutomationRunning))
        if (shouldPreserve) {
            pauseForAccessibilityInterruption("accessibility detached", detached = true)
            return
        }
        reconnectResumeJob?.cancel()
        reconnectResumeJob = null
        stop("accessibility detached")
        this.scheduler = null
        this.driver = null
        this.betSequence = null
        _state.update {
            it.copy(
                isRunning = false,
                isHeartbeatActive = false,
                isPausedReconnecting = false,
                serviceConnected = false,
                handState = FloatingHandState.WAITING,
                handStatusText = "Disconnected",
                cashOutHandState = FloatingHandState.WAITING,
                cashOutHandStatusText = "Disconnected"
            )
        }
    }

    fun start(fromReconnect: Boolean = false) {
        val currentScheduler = scheduler
        val currentBetSeq = betSequence
        if (currentScheduler == null || currentBetSeq == null) {
            _state.update {
                it.copy(
                    isRunning = false,
                    isHeartbeatActive = false,
                    statusLine = "Error: Accessibility service not connected"
                )
            }
            return
        }
        if (_state.value.isRunning || isStarting) return
        if (fromReconnect && repository.isStoppedInvalidBalanceOrStake()) {
            val stopReason = repository.getStoppedInvalidBalanceReason() ?: "invalid balance or stake"
            repository.setHandAutoBetEnabled(false)
            _state.update {
                it.copy(
                    isRunning = false,
                    isHeartbeatActive = false,
                    isPausedReconnecting = false,
                    isSafetyStopped = true,
                    handAutoBetEnabled = false,
                    monitorStatusLabel = "Safety Stopped",
                    statusLine = "Stopped (Safety): $stopReason"
                )
            }
            scope.launch {
                repository.log(LogCategory.ERROR, "Reconnect resume blocked by fail-closed safety stop: $stopReason")
            }
            return
        }
        isStarting = true
        if (!fromReconnect) {
            repository.setAppExited(false)
            com.example.service.ScreenEarnerAccessibilityService.syncExitedFromRepository(false)
            repository.setStoppedInvalidBalanceOrStake(false, null)
            reconnectResumeJob?.cancel()
            reconnectResumeJob = null
            _state.update { it.copy(isSafetyStopped = false, isPausedReconnecting = false) }
        } else {
            _state.update { it.copy(isPausedReconnecting = false) }
        }
        engineStartedAtMs = currentScheduler.currentTimeMs()
        if (roundEpochCounter == 0L) {
            roundEpochCounter = 1L
        }
        invalidatePreparedStakeState("Session started (fromReconnect=$fromReconnect)", bumpSessionGeneration = true)
        sessionIntentionallyStopped = false
        val wasPausedByInterruption = pausedByAccessibilityInterruption
        pausedByAccessibilityInterruption = false
        reconnectingSyncPending = fromReconnect
        exitAlarmTriggeredForDeparture = false
        stopOwnExitAlarmIfRinging()
        lastRoundCashOutStageOverride = null

        val priorReconnectJob = gameReconnectionJob
        gameReconnectionJob = null
        startJob?.cancel()
        startJob = scope.launch {
            var heartbeatStartedByStart = false
            try {
                initJob?.join()
                if (priorReconnectJob != null) {
                    priorReconnectJob.cancel()
                    priorReconnectJob.join()
                }
                val prevSnapForClear = activeSessionSnapshot ?: repository.getGameSessionSnapshot()
                val resumingFromAccidentalExit = wasPausedByInterruption || (
                    !repository.isAppExited() &&
                        prevSnapForClear != null &&
                        prevSnapForClear.sessionActive &&
                        prevSnapForClear.recoveryState.isInRecoveryFlow
                    )
                val shouldClearPreviousSession = !fromReconnect &&
                    !resumingFromAccidentalExit &&
                    activeBet == null &&
                    pendingSettlementBets.isEmpty()

                var startConfig = StrategyConfig()
                var savedStake = startConfig.baseStake
                var savedLosses = 0
                var savedDeficit = 0.0
                var startAuth = repository.getAuthoritativeProgression(startConfig.baseStake)

                scanMutex.withLock {
                    if (shouldClearPreviousSession) {
                        repository.clearRecordedGameData()
                        liveRecordedMultipliers.clear()
                        liveCrashSamples.clear()
                        lastTimeMatchedSignatures.clear()
                        consumedPatternSignatures.clear()
                        repository.clearConsumedTriggerSignatures()
                        repository.clearConfirmedWinWatermarks()
                        repository.clearOutcomeAppliedSignatures()
                        settledBetSignatures.clear()
                        outcomeAppliedSignatures.clear()
                        roundBetAcceptedSignatures.clear()
                        initialHistoricalCrashKeys.clear()
                        sessionObservedCrashKeys.clear()
                        latestSettledBetEpoch = 0L
                        lastConfirmedWinVersion = 0L
                        lastConfirmedWinEpoch = 0L
                        crashTracker.resetSession()
                        clearPostCashOutRoundLock()
                        lastActiveObservedGameId = null
                        lockedSessionGameId = null
                        lockedSessionGameTitle = null
                        _state.update {
                            it.copy(
                                monitoredCrashCount = 0,
                                recordedMultipliers = emptyList()
                            )
                        }
                    }

                    progressionLock.withLock {
                        startConfig = repository.getConfig()
                        val effectiveBase = resolveEffectiveBaseStake(startConfig)
                        var auth = repository.getAuthoritativeProgression(effectiveBase)
                        val rawLosses = auth.consecutiveLosses
                        val rawDeficit = auth.recoveryDeficit
                        val validRecovery = (rawLosses > 0 || rawDeficit > 0.01) &&
                            startConfig.afterLoss != AfterLossMode.KEEP
                        savedLosses = if (validRecovery) rawLosses else 0
                        savedDeficit = if (validRecovery) rawDeficit else 0.0
                        savedStake = if (validRecovery) {
                            StakeCalculator.clampStake(
                                auth.currentStake.coerceAtLeast(effectiveBase),
                                startConfig.minStake,
                                startConfig.maxStake
                            )
                        } else {
                            effectiveBase
                        }
                        if (auth.version == 0L || kotlin.math.abs(savedStake - auth.currentStake) > 0.001 || savedLosses != rawLosses || kotlin.math.abs(savedDeficit - rawDeficit) > 0.001) {
                            auth = repository.saveAuthoritativeProgression(savedStake, savedLosses, savedDeficit)
                        }
                        authoritativeProgressionVersion = maxOf(authoritativeProgressionVersion, auth.version)
                        startAuth = auth
                        if (validRecovery && startConfig.continuousRecoveryPinkAbove10x) {
                            val savedOwner = repository.getSavedContinuousRecoveryOwner()
                            val resolvedOwner = com.example.data.model.ContinuousRecoveryStrategyId.fromId(savedOwner?.first)
                            if (resolvedOwner != null) {
                                activeContinuousRecoveryOwner = resolvedOwner
                                activeContinuousRecoveryRuleDbId = savedOwner?.second
                                activeContinuousRecoveryName = savedOwner?.third ?: resolvedOwner.displayName
                            } else {
                                clearContinuousRecoveryOwner()
                            }
                        } else {
                            clearContinuousRecoveryOwner()
                        }
                    }

                    initialHistoricalCrashKeys.clear()
                    initialHistoricalCrashKeys.addAll(repository.getCrashRecords().map { it.dedupKey })
                    if (shouldClearPreviousSession) {
                        sessionObservedCrashKeys.clear()
                        crashTracker.resetSession()
                    }
                    if (activeBet == null) {
                        lockedRoundKey = null
                        lockedAtMs = 0L
                        sawCancelOrFlightAfterBet = false
                        sawFlightOrCrashAfterBet = false
                        lastBetSequenceStartEventTimeMs = 0L
                        lastBetTapRoundKey = null
                        lastBetTapAtEventMs = 0L
                        pendingEpochAdvanceOnCleanOpen = false
                        preTapRetryRoundKey = null
                        preTapRetryCount = 0
                        if (!sequenceMutex.isLocked && pendingSettlementBets.isEmpty()) {
                            clearStaleBetActionLocksIfTimedOut(engineStartedAtMs)
                        }
                    }
                }

                val startSafetyError = validateBalanceAndStakeSafety(
                    config = startConfig,
                    proposedStake = savedStake,
                    liveBalance = null,
                    checkBalance = false
                )
                if (startSafetyError != null) {
                    triggerFailClosedSafetyStop(startSafetyError, coroutineContext[kotlinx.coroutines.Job])
                    return@launch
                }

                val startResolvedRecovery = StakeCalculator.resolveAuthoritativeRecovery(
                    config = startConfig,
                    progression = startAuth,
                    hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
                )
                val startRecoveryStage = when {
                    activeBet != null && startResolvedRecovery.isRecoveryActive -> RecoveryStageState.BET_PLACED_WITH_RECOVERY_STAKE
                    pendingSettlementBets.isNotEmpty() && startResolvedRecovery.isRecoveryActive -> RecoveryStageState.OUTCOME_PENDING_VERIFICATION
                    else -> startResolvedRecovery.stage
                }
                val config = startConfig
                if (checkDailyLimitsAndStopIfReached(config)) {
                    return@launch
                }

                val effectiveStartBase = resolveEffectiveBaseStake(config)
                val handAutoBetNow = repository.isHandAutoBetEnabled()
                val prevSession = activeSessionSnapshot ?: repository.getGameSessionSnapshot()
                val carryForwardSession = if (prevSession != null && prevSession.sessionActive && !repository.isAppExited() && prevSession.hasIdentifiedGameAndPlatform) {
                    prevSession.copy(
                        wasAutomationRunning = true,
                        intentionallyStopped = false,
                        handAutoBetEnabled = handAutoBetNow,
                        currentStake = savedStake,
                        consecutiveLosses = savedLosses,
                        recoveryDeficit = savedDeficit,
                        baseStake = effectiveStartBase,
                        afterLossMode = config.afterLoss,
                        addAmount = config.addAmount,
                        stopAfterLosses = config.stopAfterLosses,
                        targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
                        autoCashOutEnabled = config.gameAutoCashOutEnabled,
                        autoCashOutTarget = config.gameAutoCashOutTarget,
                        recoveryState = if (fromReconnect) GameRecoveryState.RECOVERY_PENDING else prevSession.recoveryState,
                        updatedAtMs = engineStartedAtMs
                    )
                } else {
                    GameSessionSnapshot(
                        sessionActive = true,
                        intentionallyStopped = false,
                        wasAutomationRunning = true,
                        handAutoBetEnabled = handAutoBetNow,
                        bettingMode = config.bettingMode,
                        baseStake = effectiveStartBase,
                        currentStake = savedStake,
                        consecutiveLosses = savedLosses,
                        recoveryDeficit = savedDeficit,
                        afterLossMode = config.afterLoss,
                        addAmount = config.addAmount,
                        stopAfterLosses = config.stopAfterLosses,
                        targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
                        autoCashOutEnabled = config.gameAutoCashOutEnabled,
                        autoCashOutTarget = config.gameAutoCashOutTarget,
                        recoveryState = if (fromReconnect) GameRecoveryState.RECOVERY_PENDING else GameRecoveryState.IDLE,
                        updatedAtMs = engineStartedAtMs
                    )
                }
                activeSessionSnapshot = carryForwardSession
                repository.saveGameSessionSnapshot(carryForwardSession)

                val restoredLifecycle = when {
                    activeBet != null -> BetLifecycleState.WAITING_FOR_RESULT
                    pendingSettlementBets.any { it.isTapUncertain && it.roundEpochId >= roundEpochCounter } -> BetLifecycleState.BET_DISPATCHED
                    else -> BetLifecycleState.WAITING_FOR_SIGNAL
                }
                val isTestScope = isTestCoroutineScope()
                _state.update {
                    it.copy(
                        isRunning = true,
                        isHeartbeatActive = isTestScope || currentScheduler.isHeartbeatActive,
                        isPausedReconnecting = false,
                        isSafetyStopped = false,
                        currentStake = savedStake,
                        effectiveBaseStake = effectiveStartBase,
                        consecutiveLosses = savedLosses,
                        recoveryDeficit = savedDeficit,
                        handAutoBetEnabled = handAutoBetNow,
                        monitoredCrashCount = if (shouldClearPreviousSession) 0 else it.monitoredCrashCount,
                        monitorStatusLabel = if (fromReconnect) "Syncing reconnected session" else "Capturing baseline",
                        statusLine = if (fromReconnect) "Reconnecting — syncing game state..." else "Looking at the game...",
                        handState = if (activeBet != null) FloatingHandState.LOCKED else FloatingHandState.WAITING,
                        handStatusText = if (activeBet != null) "Locked" else "Scanning",
                        handAction = BetHandAction.BET,
                        cashOutHandState = FloatingHandState.WAITING,
                        cashOutHandStatusText = if (config.timedAutoCashOutEnabled) "Scanning" else "Off",
                        recoveryState = carryForwardSession.recoveryState,
                        timedAutoCashOutEnabled = config.timedAutoCashOutEnabled,
                        timedAutoCashOutSeconds = config.timedAutoCashOutSeconds,
                        gameAutoCashOutEnabled = config.gameAutoCashOutEnabled,
                        continuousRecoveryEnabled = config.continuousRecoveryPinkAbove10x,
                        isContinuousRecoveryActive = activeContinuousRecoveryOwner != null,
                        continuousRecoveryStrategyId = activeContinuousRecoveryOwner,
                        continuousRecoveryStrategyName = activeContinuousRecoveryName,
                        betLifecycleState = restoredLifecycle,
                        recoveryStageState = startRecoveryStage,
                        roundTransitionStage = if (activeBet != null) {
                            RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT
                        } else {
                            RoundTransitionStage.IDLE
                        }
                    )
                }
                isStarting = false
                repository.log(
                    LogCategory.DETECTION,
                    if (fromReconnect) "BetManager reconnected & resumed" else "BetManager monitoring started",
                    "Current stake ${StakeCalculator.formatStake(savedStake)}"
                )

                // S1 full scan on start (guarded so a transient accessibility glitch right after reconnect
                // never aborts start() before the heartbeat loop starts running).
                val targetPanel = calibratedBetBounds ?: calibratedHandBounds
                try {
                    val firstMap = currentScheduler.runScan(
                        reason = ScanReason.START_S1,
                        preferredBetPanelBounds = targetPanel,
                        preferredCashOutPanelBounds = activeCashOutScanBounds(config.timedAutoCashOutEnabled)
                    )
                    processScreenMap(firstMap, allowAutoBet = false)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    exitAlarmContext?.let { ctx ->
                        com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(ctx, "AutomationEngine.startS1Scan", err)
                    }
                    repository.log(
                        LogCategory.ERROR,
                        "Initial start scan failed — continuing with heartbeat loop",
                        err.message ?: err.javaClass.simpleName
                    )
                }

                if (_state.value.isRunning && !isTestCoroutineScope()) {
                    startConfiguredHeartbeat(currentScheduler, config.scanHeartbeatMs)
                    heartbeatStartedByStart = currentScheduler.isHeartbeatActive
                    if (!heartbeatStartedByStart) {
                        _state.update {
                            it.copy(
                                isRunning = false,
                                isHeartbeatActive = false,
                                monitorStatusLabel = "Error",
                                statusLine = "Error: Failed to start monitoring loop"
                            )
                        }
                    } else if (timerTickJob?.isActive != true) {
                        startPeriodicTimerTick()
                    }
                }
            } finally {
                isStarting = false
                if (!isTestCoroutineScope() &&
                    coroutineContext[kotlinx.coroutines.Job]?.isCancelled == true &&
                    _state.value.isRunning &&
                    !heartbeatStartedByStart &&
                    !sessionIntentionallyStopped &&
                    !pausedByAccessibilityInterruption &&
                    !currentScheduler.isHeartbeatActive
                ) {
                    _state.update {
                        it.copy(
                            isRunning = false,
                            isHeartbeatActive = false,
                            monitorStatusLabel = "Stopped",
                            statusLine = "Stopped: start interrupted"
                        )
                    }
                }
            }
        }
    }

    fun setHandAutoBetEnabled(enabled: Boolean): Boolean {
        if (enabled) {
            if (repository.isStoppedInvalidBalanceOrStake()) {
                val reason = repository.getStoppedInvalidBalanceReason() ?: "invalid balance or stake"
                repository.setHandAutoBetEnabled(false)
                _state.update {
                    it.copy(
                        isRunning = false,
                        isHeartbeatActive = false,
                        isSafetyStopped = true,
                        handAutoBetEnabled = false,
                        monitorStatusLabel = "Safety Stopped",
                        statusLine = "Stopped (Safety): $reason"
                    )
                }
                return false
            }
            if (!_state.value.serviceConnected || scheduler == null || betSequence == null) {
                repository.setHandAutoBetEnabled(false)
                _state.update {
                    it.copy(
                        handAutoBetEnabled = false,
                        statusLine = "Error: Enable Accessibility service before turning Auto ON"
                    )
                }
                return false
            }
        }
        repository.setHandAutoBetEnabled(enabled)
        _state.update { it.copy(handAutoBetEnabled = enabled) }
        activeSessionSnapshot?.takeIf { it.sessionActive }?.let { snap ->
            val updated = snap.copy(
                handAutoBetEnabled = enabled,
                updatedAtMs = System.currentTimeMillis()
            )
            activeSessionSnapshot = updated
            repository.saveGameSessionSnapshot(updated)
        }
        scope.launch {
            repository.log(
                LogCategory.STRATEGY,
                "BET hand Auto Bet ${if (enabled) "enabled" else "disabled"}"
            )
        }
        if (enabled && _state.value.serviceConnected && !_state.value.isRunning && !isStarting) {
            start()
        }
        return true
    }

    fun stop(reason: String = "paused by user") {
        isStarting = false
        cancelActivePreEdit()
        invalidatePreparedStakeState("Engine stopped: $reason", bumpSessionGeneration = true)
        autoCashOutConfigJob?.cancel()
        autoCashOutConfigJob = null
        stopAcoMonitor("Stopped: $reason")
        acoPriorityRequested.set(false)
        acoConfigRunning.set(false)
        setScreenInteractionOwner("IDLE", "stop")
        gameReconnectionJob?.cancel()
        gameReconnectionJob = null
        autoCashOutManager.reset()
        reconnectResumeJob?.cancel()
        reconnectResumeJob = null
        startJob?.cancel()
        startJob = null
        scheduler?.stopHeartbeat()
        invalidateTimedCashOut("Stopped: $reason", markSignatureInvalid = true)
        sessionIntentionallyStopped = true
        pausedByAccessibilityInterruption = false
        reconnectingSyncPending = false
        repository.setHandAutoBetEnabled(false)
        clearPostCashOutRoundLock()
        lockedSessionGameId = null
        lockedSessionGameTitle = null
        lastLoggedRecoveryKey = null
        lastForensicScreenConditionKey = null
        lastBetSequenceStartEventTimeMs = 0L
        lastBetTapRoundKey = null
        lastBetTapAtEventMs = 0L
        preTapRetryRoundKey = null
        preTapRetryCount = 0
        lastDelayedCrashRescanKey = null
        delayedCrashRescanJob?.cancel()
        delayedCrashRescanJob = null
        lastTransientDomRescanKey = null
        transientDomRescanJob?.cancel()
        transientDomRescanJob = null
        exitAlarmTriggeredForDeparture = false
        stopOwnExitAlarmIfRinging()
        val stopAuth = repository.getAuthoritativeProgression(
            _state.value.effectiveBaseStake.takeIf { it.isFinite() && it > 0.0 }
                ?: _state.value.currentStake.takeIf { it.isFinite() && it > 0.0 }
                ?: 10.0
        )
        activeSessionSnapshot = activeSessionSnapshot?.copy(
            sessionActive = false,
            intentionallyStopped = true,
            wasAutomationRunning = false,
            handAutoBetEnabled = false,
            currentStake = stopAuth.currentStake,
            consecutiveLosses = stopAuth.consecutiveLosses,
            recoveryDeficit = stopAuth.recoveryDeficit,
            recoveryState = GameRecoveryState.IDLE,
            recoveryStatusMessage = "",
            gameMissingSinceMs = 0L,
            missingScanCount = 0,
            updatedAtMs = System.currentTimeMillis()
        )?.also { repository.saveGameSessionSnapshot(it) }
        _state.update {
            it.copy(
                isRunning = false,
                isHeartbeatActive = false,
                isPausedReconnecting = false,
                handAutoBetEnabled = false,
                gameAutoCashOutVerifiedReady = false,
                gameAutoCashOutVerifiedTarget = null,
                monitorStatusLabel = "Paused",
                statusLine = "Stopped: $reason",
                handState = if (activeBet != null) FloatingHandState.LOCKED else FloatingHandState.WAITING,
                handStatusText = "Paused",
                handAction = BetHandAction.BET,
                cashOutHandState = FloatingHandState.WAITING,
                cashOutHandStatusText = if (it.timedAutoCashOutEnabled) "Paused" else "Off",
                recoveryState = GameRecoveryState.IDLE,
                recoveryStatusMessage = null,
                betLifecycleState = if (activeBet == null && pendingSettlementBets.isEmpty()) BetLifecycleState.WAITING_FOR_SIGNAL else it.betLifecycleState,
                roundTransitionStage = if (activeBet != null) RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT else RoundTransitionStage.IDLE
            )
        }
        scope.launch {
            repository.log(LogCategory.STRATEGY, "Stopped: $reason")
        }
    }

    fun stopForExit() {
        isStarting = false
        cancelActivePreEdit()
        invalidatePreparedStakeState("Session exited", bumpSessionGeneration = true)
        autoCashOutConfigJob?.cancel()
        autoCashOutConfigJob = null
        stopAcoMonitor("Exited session")
        acoPriorityRequested.set(false)
        acoConfigRunning.set(false)
        setScreenInteractionOwner("IDLE", "exit")
        gameReconnectionJob?.cancel()
        gameReconnectionJob = null
        autoCashOutManager.reset()
        reconnectResumeJob?.cancel()
        reconnectResumeJob = null
        startJob?.cancel()
        startJob = null
        scheduler?.stopHeartbeat()
        timerTickJob?.cancel()
        timerTickJob = null
        invalidateTimedCashOut("Exited session", markSignatureInvalid = true)
        sessionIntentionallyStopped = true
        pausedByAccessibilityInterruption = false
        reconnectingSyncPending = false
        repository.setHandAutoBetEnabled(false)
        repository.setAppExited(true)
        com.example.service.ScreenEarnerAccessibilityService.syncExitedFromRepository(true)
        clearPostCashOutRoundLock()
        lastActiveObservedGameId = null
        lockedSessionGameId = null
        lockedSessionGameTitle = null
        lastLoggedRecoveryKey = null
        lastForensicScreenConditionKey = null
        exitAlarmTriggeredForDeparture = false
        activeExitAlarmTitle = null
        AlarmAudioController.stopAlarm(resolvedExitAlarmContext())
        clearContinuousRecoveryOwner()
        val exitAuth = repository.getAuthoritativeProgression(
            _state.value.effectiveBaseStake.takeIf { it.isFinite() && it > 0.0 }
                ?: _state.value.currentStake.takeIf { it.isFinite() && it > 0.0 }
                ?: 10.0
        )
        activeSessionSnapshot = activeSessionSnapshot?.copy(
            sessionActive = false,
            intentionallyStopped = true,
            wasAutomationRunning = false,
            handAutoBetEnabled = false,
            currentStake = exitAuth.currentStake,
            consecutiveLosses = exitAuth.consecutiveLosses,
            recoveryDeficit = exitAuth.recoveryDeficit,
            recoveryState = GameRecoveryState.IDLE,
            recoveryStatusMessage = "",
            activeBet = null,
            pendingSettlementBet = null,
            pendingSettlementBets = emptyList(),
            pendingCreatedAtMs = 0L,
            updatedAtMs = System.currentTimeMillis()
        )?.also { repository.saveGameSessionSnapshot(it) }
        isBetActionPending = false
        betActionPendingSinceMs = 0L
        isBetExecutionQueuedOrRunning = false
        betExecutionQueuedSinceMs = 0L
        releaseBetLock(clearTapTracking = true)
        pendingSettlementBets.clear()
        betAttemptLedger.clear()
        lastAttemptSweepLogKey = null
        lastBetSequenceStartEventTimeMs = 0L
        lastBetTapRoundKey = null
        lastBetTapAtEventMs = 0L
        preTapRetryRoundKey = null
        preTapRetryCount = 0
        lastDelayedCrashRescanKey = null
        delayedCrashRescanJob?.cancel()
        delayedCrashRescanJob = null
        lastTransientDomRescanKey = null
        transientDomRescanJob?.cancel()
        transientDomRescanJob = null
        lastUnverifiedLogSignature = null
        crashTracker.resetSession()
        patternAlertManager?.clearNotifications()
        liveRecordedMultipliers.clear()
        liveCrashSamples.clear()
        lastTimeMatchedSignatures.clear()
        liveMultiplierSequenceCounter = 0L
        lastCompletedRoundEpochId = 0L
        roundBetAcceptedSignatures.clear()
        initialHistoricalCrashKeys.clear()
        sessionObservedCrashKeys.clear()
        _state.update {
            it.copy(
                isRunning = false,
                isHeartbeatActive = false,
                isPausedReconnecting = false,
                isSafetyStopped = false,
                handAutoBetEnabled = false,
                monitorStatusLabel = "Exited",
                statusLine = "Exited",
                handState = FloatingHandState.WAITING,
                handStatusText = "Exited",
                handAction = BetHandAction.BET,
                cashOutHandState = FloatingHandState.WAITING,
                cashOutHandStatusText = if (it.timedAutoCashOutEnabled) "Exited" else "Off",
                cashOutHandStage = CashOutHandStage.ROUND_ENDED_OR_CANCELLED,
                isAlarmActive = false,
                activeAlarmTitle = null,
                recoveryState = GameRecoveryState.IDLE,
                recoveryStatusMessage = null,
                isContinuousRecoveryActive = false,
                continuousRecoveryStrategyId = null,
                continuousRecoveryStrategyName = null,
                betLifecycleState = BetLifecycleState.WAITING_FOR_SIGNAL,
                betLifecycleHistory = emptyList(),
                recoveryStageState = RecoveryStageState.NO_RECOVERY_REQUIRED,
                roundTransitionStage = RoundTransitionStage.IDLE
            )
        }
    }

    /** Restarts the background time-schedule tick (stopped on exit) and clears exit locks when the app is launched again. */
    fun resumeAfterLaunch(clearExitedFlag: Boolean = true) {
        if (!clearExitedFlag && repository.isAppExited()) {
            return
        }
        if (clearExitedFlag) {
            repository.setAppExited(false)
            com.example.service.ScreenEarnerAccessibilityService.syncExitedFromRepository(false)
        }
        sessionIntentionallyStopped = false
        lastAutoCashOutConfigAttemptMs = 0L
        lastObservedGameWindowFound = false
        lastObservedGameIdentity = null
        startPeriodicTimerTick()
        scope.launch {
            ensureHeartbeatAlive("resume_after_launch")
            val cfg = repository.getConfig()
            if (cfg.gameAutoCashOutEnabled && !repository.isAppExited()) {
                advanceSessionGenerationAndResetAco(
                    reason = "App launched/resumed — re-verifying Auto Cash Out",
                    clearScreenContext = true,
                    nextStatus = AutoCashOutConfigStatus.SCAN_REQUIRED
                )
                acoPriorityRequested.set(true)
                _state.update {
                    it.copy(
                        gameAutoCashOutEnabled = true,
                        gameAutoCashOutRequestedTarget = cfg.gameAutoCashOutTarget
                    )
                }
                ensureAcoMonitorRunning()
                scheduler?.lastScreenMap?.takeIf { it.gameWindowFound }?.let { liveMap ->
                    maybeScheduleProactiveAutoCashOutConfig(
                        map = liveMap,
                        knownConfig = cfg,
                        preferredBounds = activeTargetBounds() ?: liveMap.betButton?.bounds,
                        ignoreThrottle = true
                    )
                }
            }
        }
    }

    /**
     * Full stop + wipe of the play session (called on EXIT and when the app is closed):
     * cancels monitoring, heartbeat, timers, alarms and notifications, clears session history and progression,
     * and resets UI state to a clean launch state while keeping user settings and strategies.
     */
    suspend fun resetForNewSession() {
        stopForExit()
        scanMutex.withLock {
            progressionLock.withLock {
                activeBet = null
                pendingSettlementBets.clear()
                lockedRoundKey = null
                lockedAtMs = 0L
                sawCancelOrFlightAfterBet = false
                sawFlightOrCrashAfterBet = false
                lastBetSequenceStartEventTimeMs = 0L
                lastBetTapRoundKey = null
                lastBetTapAtEventMs = 0L
                lastPersistedCrashTsMs = 0L
                preTapRetryRoundKey = null
                preTapRetryCount = 0
                lastDelayedCrashRescanKey = null
                delayedCrashRescanJob?.cancel()
                delayedCrashRescanJob = null
                driver?.clearDebounceGroup("bet")
                isBetActionPending = false
                isCashOutActionPending = false
                previousPhase = GamePhase.UNKNOWN
                lastNonFlightLiveMultiplier = null
                roundCounter = repository.getMaxStoredRoundNumber("R-").toLong()
                roundEpochCounter = 0L
                pendingEpochAdvanceOnCleanOpen = false
                lastCompletedRoundEpochId = 0L
                latestConfirmedBetEpoch = 0L
                latestSettledBetEpoch = 0L
                lastConfirmedWinVersion = 0L
                lastConfirmedWinEpoch = 0L
                liveMultiplierSequenceCounter = 0L
                activeSessionSnapshot = null
                sessionIntentionallyStopped = false
                pausedByAccessibilityInterruption = false
                reconnectingSyncPending = false
                lastActiveObservedGameId = null
                lockedSessionGameId = null
                lockedSessionGameTitle = null
                lastLoggedRecoveryKey = null
                lastUnverifiedLogSignature = null
                noBetCounter = repository.getMaxStoredRoundNumber("NB-").toLong()
                lastNoBetRecordedRoundKey = null
                exitAlarmTriggeredForDeparture = false
                activeExitAlarmTitle = null
                clearContinuousRecoveryOwner()
                resetTimedCashOutState()
                liveRecordedMultipliers.clear()
                liveCrashSamples.clear()
                lastTimeMatchedSignatures.clear()
                consumedPatternSignatures.clear()
                settledBetSignatures.clear()
                outcomeAppliedSignatures.clear()
                roundBetAcceptedSignatures.clear()
                initialHistoricalCrashKeys.clear()
                sessionObservedCrashKeys.clear()
                crashTracker.resetSession()
                calibratedBetBounds = null
                calibratedHandBounds = null
                calibratedCashOutBounds = null
                calibratedCashOutHandBounds = null
                runCatching { patternAlertManager?.clearNotifications() }
                runCatching { AlarmAudioController.stopAlarm() }
                repository.clearSessionData()
                val cfg = repository.getConfig()
                val effectiveBase = resolveEffectiveBaseStake(cfg)
                val connected = _state.value.serviceConnected
                _state.value = EngineUiState(
                    serviceConnected = connected,
                    statusLine = "Stopped: press Start to watch the game",
                    currentStake = effectiveBase,
                    effectiveBaseStake = effectiveBase,
                    afterLossMode = cfg.afterLoss,
                    targetMultiplier = cfg.cashOutTarget.coerceAtLeast(1.01),
                    timedAutoCashOutEnabled = cfg.timedAutoCashOutEnabled,
                    timedAutoCashOutSeconds = cfg.timedAutoCashOutSeconds,
                    continuousRecoveryEnabled = cfg.continuousRecoveryPinkAbove10x,
                    betTargetSummary = "Drag BET hand onto game Bet button",
                    cashOutTargetSummary = "Drag CASHOUT hand onto game Cash Out button"
                )
            }
        }
    }

    suspend fun clearHistory(): Boolean {
        initJob?.join()
        if (hasActiveBetLock() || isBetExecutionQueuedOrRunning) {
            repository.log(LogCategory.SKIP, "Clear History blocked: active or pending bet present")
            return false
        }
        return sequenceMutex.withLock {
            scanMutex.withLock {
                progressionLock.withLock {
                    if (activeBet != null || pendingSettlementBets.isNotEmpty() || isBetActionPending || isBetExecutionQueuedOrRunning) {
                        repository.log(LogCategory.SKIP, "Clear History blocked: active or pending bet present")
                        return@withLock false
                    }
                    repository.clearHistoryData()
                    liveRecordedMultipliers.clear()
                    liveCrashSamples.clear()
                    lastTimeMatchedSignatures.clear()
                    consumedPatternSignatures.clear()
                    initialHistoricalCrashKeys.clear()
                    sessionObservedCrashKeys.clear()
                    liveMultiplierSequenceCounter = 0L
                    lastPersistedCrashTsMs = 0L
                    crashTracker.resetSession()
                    _state.update {
                        it.copy(
                            monitoredCrashCount = 0,
                            recordedMultipliers = emptyList(),
                            latestCrashMultiplier = null,
                            lastRoundId = null,
                            patternProgress = PatternProgress(),
                            patternSignalStage = PatternSignalStage.NONE,
                            isPatternMatched = false,
                            activeStrategyName = null,
                            statusLine = if (it.isRunning) it.statusLine else "History cleared"
                        )
                    }
                    repository.log(
                        LogCategory.STRATEGY,
                        "History cleared cleanly (today's profit, strategies, and progression preserved)"
                    )
                    true
                }
            }
        }
    }

    suspend fun restartSession(): Boolean {
        initJob?.join()
        if (hasActiveBetLock() || isBetExecutionQueuedOrRunning) {
            repository.log(LogCategory.SKIP, "Restart Session blocked: active or pending bet present")
            return false
        }
        stop("session restarted")
        return sequenceMutex.withLock {
            scanMutex.withLock {
                progressionLock.withLock {
                    if (activeBet != null || pendingSettlementBets.isNotEmpty() || isBetActionPending || isBetExecutionQueuedOrRunning) {
                        repository.log(LogCategory.SKIP, "Restart Session blocked: active or pending bet present")
                        return@withLock false
                    }
                    cancelActivePreEdit()
                    invalidatePreparedStakeState("Session restarted", bumpSessionGeneration = true)
                    repository.clearHistoryData()
                    repository.clearGameSessionSnapshot()
                    repository.clearConsumedTriggerSignatures()
                    clearContinuousRecoveryOwner()
                    resetTimedCashOutState()
                    clearPostCashOutRoundLock()
                    liveRecordedMultipliers.clear()
                    liveCrashSamples.clear()
                    lastTimeMatchedSignatures.clear()
                    consumedPatternSignatures.clear()
                    settledBetSignatures.clear()
                    outcomeAppliedSignatures.clear()
                    roundBetAcceptedSignatures.clear()
                    initialHistoricalCrashKeys.clear()
                    sessionObservedCrashKeys.clear()
                    crashTracker.resetSession()
                    activeSessionSnapshot = null
                    lockedRoundKey = null
                    lockedAtMs = 0L
                    sawCancelOrFlightAfterBet = false
                    sawFlightOrCrashAfterBet = false
                    lastBetSequenceStartEventTimeMs = 0L
                    lastBetTapRoundKey = null
                    lastBetTapAtEventMs = 0L
                    lastPersistedCrashTsMs = 0L
                    preTapRetryRoundKey = null
                    preTapRetryCount = 0
                    previousPhase = GamePhase.UNKNOWN
                    lastNonFlightLiveMultiplier = null
                    roundCounter = repository.getMaxStoredRoundNumber("R-").toLong()
                    roundEpochCounter = 0L
                    pendingEpochAdvanceOnCleanOpen = false
                    lastCompletedRoundEpochId = 0L
                    latestConfirmedBetEpoch = 0L
                    latestSettledBetEpoch = 0L
                    lastConfirmedWinVersion = 0L
                    lastConfirmedWinEpoch = 0L
                    liveMultiplierSequenceCounter = 0L
                    sessionIntentionallyStopped = false
                    pausedByAccessibilityInterruption = false
                    reconnectingSyncPending = false
                    lastActiveObservedGameId = null
                    lockedSessionGameId = null
                    lockedSessionGameTitle = null
                    lastLoggedRecoveryKey = null
                    lastForensicScreenConditionKey = null
                    lastUnverifiedLogSignature = null
                    noBetCounter = repository.getMaxStoredRoundNumber("NB-").toLong()
                    lastNoBetRecordedRoundKey = null
                    exitAlarmTriggeredForDeparture = false
                    activeExitAlarmTitle = null
                    runCatching { patternAlertManager?.clearNotifications() }
                    runCatching { AlarmAudioController.stopAlarm(resolvedExitAlarmContext()) }

                    val cfg = repository.getConfig()
                    val initialBase = if (cfg.autoBalanceBaseStakeEnabled) {
                        val calc = StakeCalculator.calculatePercentageBaseStake(cfg.startingBalance, cfg.baseStakePercentage)
                        val minPermitted = cfg.minPermittedBaseStake.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
                        StakeCalculator.clampStake(calc.coerceAtLeast(minPermitted), cfg.minStake, cfg.maxStake)
                    } else {
                        StakeCalculator.clampStake(cfg.baseStake, cfg.minStake, cfg.maxStake)
                    }
                    val savedAuth = repository.saveAuthoritativeProgression(initialBase, 0, 0.0)
                    authoritativeProgressionVersion = savedAuth.version
                    repository.clearConfirmedWinWatermarks()
                    repository.clearOutcomeAppliedSignatures()
                    repository.saveCurrentCalculatedBaseStake(initialBase)
                    repository.resetTrackedSessionBalanceToStarting(cfg.startingBalance)
                    lastObservedBalanceTimestampMs = 0L
                    repository.setStoppedInvalidBalanceOrStake(false, null)

                    val prevUi = _state.value
                    _state.value = EngineUiState(
                        isRunning = false,
                        isHeartbeatActive = false,
                        isPausedReconnecting = false,
                        isSafetyStopped = false,
                        serviceConnected = prevUi.serviceConnected,
                        statusLine = "Session restarted — press Start to monitor",
                        currentStake = initialBase,
                        effectiveBaseStake = initialBase,
                        consecutiveLosses = 0,
                        recoveryDeficit = 0.0,
                        afterLossMode = cfg.afterLoss,
                        targetMultiplier = cfg.cashOutTarget.coerceAtLeast(1.01),
                        handAutoBetEnabled = repository.isHandAutoBetEnabled(),
                        betTargetDetected = prevUi.betTargetDetected,
                        betTargetSummary = prevUi.betTargetSummary,
                        cashOutTargetDetected = prevUi.cashOutTargetDetected,
                        cashOutTargetSummary = prevUi.cashOutTargetSummary,
                        timedAutoCashOutEnabled = cfg.timedAutoCashOutEnabled,
                        timedAutoCashOutSeconds = cfg.timedAutoCashOutSeconds,
                        continuousRecoveryEnabled = cfg.continuousRecoveryPinkAbove10x
                    )
                    repository.log(
                        LogCategory.STRATEGY,
                        "Session restarted cleanly",
                        "baseStake=${StakeCalculator.formatStake(initialBase)}, startingBalance=${StakeCalculator.formatStake(cfg.startingBalance)}"
                    )
                    true
                }
            }
        }
    }

    private fun releaseBetLock(clearTapTracking: Boolean = false) {
        val sigToClear = activeBet?.roundSignature ?: lockedRoundKey
        invalidateTimedCashOut("Bet lock released", markSignatureInvalid = true)
        activeBet = null
        lockedRoundKey = null
        lockedAtMs = 0L
        if (clearTapTracking) {
            if (!sigToClear.isNullOrBlank()) {
                roundBetAcceptedSignatures.remove(sigToClear)
            }
            lastBetTapRoundKey = null
            lastBetTapAtEventMs = 0L
        }
        sawCancelOrFlightAfterBet = false
        sawFlightOrCrashAfterBet = false
        driver?.clearDebounceGroup("bet")
        val curLifecycle = _state.value.betLifecycleState
        if (pendingSettlementBets.isEmpty() &&
            curLifecycle != BetLifecycleState.WAITING_FOR_SIGNAL &&
            !isBetActionPending
        ) {
            transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
        }
    }

    /**
     * Clears leftover ghost lock state (lockedRoundKey, lastBetTapRoundKey, accepted signature,
     * disproved/stale uncertain tap entries, or stuck lifecycle) when the live game screen
     * unambiguously shows no active running bet. Preserves real active bets, Cancel/Cash Out
     * buttons, in-flight rounds, and genuinely pending/deducted settlements.
     */
    private fun clearGhostBetLockIfIdle(
        map: ScreenMap,
        nowMs: Long,
        isManualTap: Boolean = false,
        preferredBetBounds: RectBounds? = null,
        forceCleanOpenOverride: Boolean = false
    ): Boolean {
        if (!map.gameWindowFound) return false
        if (activeBet != null || isBetActionPending) return false
        if (map.cancelButton != null || map.cashOutButton != null || map.liveMultiplier != null) return false
        if (map.phase != GamePhase.BETTING_OPEN) return false
        val betBtnLower = map.betButton?.primaryText()?.trim()?.lowercase().orEmpty()
        if (betBtnLower.contains("cancel") || betBtnLower.contains("cash")) return false

        val roundKey = computeRoundKey(map)
        val idleTargetReady = map.betButton?.isEnabled == true ||
            (map.betButton == null && (activeTargetBounds() != null || (preferredBetBounds != null && !preferredBetBounds.isEmpty)))
        val currentPendingForRound = pendingSettlementBets.filter {
            it.roundSignature == roundKey &&
                it.roundSignature !in settledBetSignatures &&
                it.roundSignature !in outcomeAppliedSignatures
        }
        val disprovedOrExpiredUncertain = currentPendingForRound.filter { pending ->
            val liveBal = map.balance ?: pending.latestObservedBalance
            val exactStakeDeducted = pending.balanceBeforeBet != null && liveBal != null &&
                kotlin.math.abs((pending.balanceBeforeBet - pending.stake) - liveBal) <= 0.05
            val balanceLooksDeducted = pending.balanceDeductedConfirmed ||
                pending.balanceAfterConfirm != null ||
                exactStakeDeducted
            val hasObservedOutcome = pending.observedCashOutMultiplier != null ||
                pending.observedWinAmount != null ||
                pending.observedCrashMultiplier != null ||
                isSignatureCashedOut(pending.roundSignature)
            if (!pending.isTapUncertain ||
                balanceLooksDeducted ||
                hasObservedOutcome ||
                (!idleTargetReady && !forceCleanOpenOverride)
            ) {
                false
            } else {
                val ageMs = when {
                    pending.createdAtMs <= 0L && pending.placedAtMs <= 0L -> Long.MAX_VALUE
                    else -> maxOf(
                        if (pending.createdAtMs > 0L) elapsedSinceTimestamp(pending.createdAtMs, nowMs) else 0L,
                        if (pending.placedAtMs > 0L) elapsedSinceTimestamp(pending.placedAtMs, System.currentTimeMillis()) else 0L
                    )
                }
                ageMs >= 800L || isManualTap || forceCleanOpenOverride
            }
        }
        val hasRealPendingForRound = currentPendingForRound.any { it !in disprovedOrExpiredUncertain }
        if (hasRealPendingForRound) return false

        val curLifecycle = _state.value.betLifecycleState
        val lifecycleStuck = curLifecycle in setOf(
            BetLifecycleState.BET_REQUESTED,
            BetLifecycleState.BET_DISPATCHED,
            BetLifecycleState.BET_CONFIRMED,
            BetLifecycleState.WAITING_FOR_RESULT,
            BetLifecycleState.SIGNAL_CONFIRMED
        )
        val hasStaleKey = lockedRoundKey != null ||
            lastBetTapRoundKey == roundKey ||
            roundKey in roundBetAcceptedSignatures ||
            disprovedOrExpiredUncertain.isNotEmpty()
        if (!lifecycleStuck && !hasStaleKey) return false

        val lockAgeMs = elapsedSinceTimestamp(lockedAtMs, nowMs)
        val tapAgeMs = elapsedSinceTimestamp(lastBetTapAtEventMs, nowMs)
        val canClearNow = isManualTap ||
            forceCleanOpenOverride ||
            disprovedOrExpiredUncertain.isNotEmpty() ||
            (lockedRoundKey != null && lockedRoundKey != roundKey) ||
            (lockedRoundKey == null && lastBetTapRoundKey == null) ||
            (lockedRoundKey != null && lockAgeMs >= 800L) ||
            (lastBetTapRoundKey == roundKey && tapAgeMs >= 800L) ||
            (idleTargetReady && lockAgeMs >= 800L && tapAgeMs >= 800L)
        if (!canClearNow) return false

        if (disprovedOrExpiredUncertain.isNotEmpty()) {
            disprovedOrExpiredUncertain.forEach { removePendingBet(it.roundSignature) }
        }
        lockedRoundKey = null
        lockedAtMs = 0L
        lastBetTapRoundKey = null
        lastBetTapAtEventMs = 0L
        roundBetAcceptedSignatures.remove(roundKey)
        if (lifecycleStuck) {
            transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
        }
        return true
    }

    private fun hasFlightOrCashOutIndicators(map: ScreenMap): Boolean =
        map.phase == GamePhase.IN_FLIGHT ||
            map.liveMultiplier != null ||
            map.cashOutButton != null ||
            map.cancelButton != null

    private fun clearPostCashOutRoundLock() {
        postCashOutFlightActive = false
        postCashOutRoundEndedConfirmed = false
        postCashOutRoundEndedAwaitingOpen = false
        postCashOutRoundEpochId = 0L
        postCashOutConsecutiveCleanOpenScans = 0
        lastCashedOutRoundSignature = null
        consecutiveCleanOpenIdleScans = 0
        consecutiveCleanOpenIdleRoundKey = ""
    }

    private fun armPostCashOutRoundLock(
        roundSignature: String,
        roundEpochId: Long,
        roundEndedNow: Boolean,
        isBettingOpenNow: Boolean = false
    ) {
        lastCashedOutRoundSignature = roundSignature
        postCashOutRoundEpochId = maxOf(postCashOutRoundEpochId, roundEpochId)
        postCashOutConsecutiveCleanOpenScans = 0
        if (roundEndedNow) {
            postCashOutFlightActive = false
            postCashOutRoundEndedConfirmed = true
            postCashOutRoundEndedAwaitingOpen = !isBettingOpenNow
        } else {
            postCashOutFlightActive = true
            postCashOutRoundEndedConfirmed = false
            postCashOutRoundEndedAwaitingOpen = false
        }
    }

    private fun resolveAdapterAndIdentity(
        map: ScreenMap,
        updateLockIfGameWindow: Boolean = true
    ): Triple<GameAdapter, String, String> {
        val fallbackId = lockedSessionGameId ?: activeSessionSnapshot?.gameId
        val fallbackTitle = lockedSessionGameTitle ?: activeSessionSnapshot?.gameTitle
        val adapter = GameAdapterRegistry.resolveForScreenMap(
            map = map,
            lockedGameId = fallbackId,
            lockedGameTitle = fallbackTitle
        )
        val resolvedId = adapter.gameId.takeIf { it.isNotBlank() } ?: "unknown"
        val resolvedTitle = when {
            !GameAdapterRegistry.isGenericGameIdentity(adapter.gameId, adapter.displayedGameName) &&
                adapter.displayedGameName.isNotBlank() -> adapter.displayedGameName
            !fallbackTitle.isNullOrBlank() &&
                !GameAdapterRegistry.isGenericGameIdentity(fallbackId, fallbackTitle) -> fallbackTitle
            adapter.displayedGameName.isNotBlank() &&
                !adapter.displayedGameName.equals("Unknown", ignoreCase = true) -> adapter.displayedGameName
            map.gameName.isNotBlank() -> map.gameName
            else -> activeSessionSnapshot?.gameTitle?.ifBlank { null } ?: "Aviator"
        }
        if (updateLockIfGameWindow && map.gameWindowFound && !GameAdapterRegistry.isGenericGameIdentity(resolvedId, resolvedTitle)) {
            lockedSessionGameId = resolvedId
            lockedSessionGameTitle = resolvedTitle
        }
        return Triple(adapter, resolvedId, resolvedTitle)
    }

    private fun resolveSessionGameIdentity(
        map: ScreenMap,
        updateLockIfGameWindow: Boolean = true
    ): Pair<String, String> {
        val (_, id, title) = resolveAdapterAndIdentity(map, updateLockIfGameWindow)
        return id to title
    }

    private fun resolveScreenGameId(map: ScreenMap): String =
        resolveSessionGameIdentity(map, updateLockIfGameWindow = false).first

    private fun betMatchesScreenGame(bet: ActiveBetRecord, screenGameId: String): Boolean {
        if (bet.gameId.isBlank() || bet.gameId.equals("unknown", ignoreCase = true)) return true
        if (screenGameId.isBlank() || screenGameId.equals("unknown", ignoreCase = true)) return true
        return bet.gameId.equals(screenGameId, ignoreCase = true)
    }

    private fun transitionBetLifecycle(next: BetLifecycleState) {
        _state.update { cur ->
            val current = cur.betLifecycleState
            if (current == next) return@update cur
            val allowed = when (current) {
                BetLifecycleState.WAITING_FOR_SIGNAL ->
                    next == BetLifecycleState.SIGNAL_CONFIRMED || next == BetLifecycleState.BET_REQUESTED
                BetLifecycleState.SIGNAL_CONFIRMED ->
                    next == BetLifecycleState.BET_REQUESTED || next == BetLifecycleState.WAITING_FOR_SIGNAL
                BetLifecycleState.BET_REQUESTED ->
                    next == BetLifecycleState.BET_DISPATCHED || next == BetLifecycleState.BET_CONFIRMED || next == BetLifecycleState.WAITING_FOR_SIGNAL
                BetLifecycleState.BET_DISPATCHED ->
                    next == BetLifecycleState.BET_CONFIRMED || next == BetLifecycleState.SETTLED || next == BetLifecycleState.WAITING_FOR_SIGNAL
                BetLifecycleState.BET_CONFIRMED ->
                    next == BetLifecycleState.WAITING_FOR_RESULT || next == BetLifecycleState.SETTLED || next == BetLifecycleState.WAITING_FOR_SIGNAL
                BetLifecycleState.WAITING_FOR_RESULT ->
                    next == BetLifecycleState.SETTLED || next == BetLifecycleState.WAITING_FOR_SIGNAL
                BetLifecycleState.SETTLED ->
                    next == BetLifecycleState.WAITING_FOR_SIGNAL
            }
            if (!allowed) return@update cur
            val nextHistory = (cur.betLifecycleHistory + next).takeLast(32)
            cur.copy(betLifecycleState = next, betLifecycleHistory = nextHistory)
        }
    }

    private fun isBetAlreadyCashedOut(
        bet: ActiveBetRecord,
        map: ScreenMap
    ): Boolean {
        val betIsCurrentActive = activeBet?.roundSignature == bet.roundSignature
        val currentScreenGameId = resolveScreenGameId(map)
        val canClaimLiveBanners = if (betIsCurrentActive) {
            map.phase != GamePhase.UNKNOWN &&
                map.cashOutButton == null &&
                map.cancelButton == null &&
                (sawFlightOrCrashAfterBet || map.phase == GamePhase.IN_FLIGHT || map.phase == GamePhase.CRASHED)
        } else {
            val activeClaims = activeBet != null &&
                (sawFlightOrCrashAfterBet || map.phase == GamePhase.IN_FLIGHT || map.phase == GamePhase.CRASHED)
            !activeClaims && bet.canClaimScreenBanner &&
                pendingSettlementBets.lastOrNull {
                    it.canClaimScreenBanner && betMatchesScreenGame(it, currentScreenGameId)
                }?.roundSignature == bet.roundSignature
        }
        val executedCashOut = isSignatureCashedOut(bet.roundSignature)
        val hasCashOutMarker = bet.observedCashOutMultiplier != null ||
            bet.observedWinAmount != null ||
            executedCashOut ||
            (canClaimLiveBanners && (map.cashedOutMultiplier != null || map.winBannerAmount != null))
        if (hasCashOutMarker) return true

        val allowBalCheck = if (betIsCurrentActive) {
            sawFlightOrCrashAfterBet ||
                map.phase == GamePhase.IN_FLIGHT ||
                map.phase == GamePhase.CRASHED ||
                pendingSettlementBets.isEmpty()
        } else {
            true
        }
        if (!allowBalCheck) return false
        val obsBal = map.balance ?: bet.latestObservedBalance ?: return false
        val balAfter = bet.balanceAfterConfirm
        if (balAfter != null && (obsBal - balAfter) >= bet.stake * 1.01) return true
        val balBefore = bet.balanceBeforeBet
        if (balBefore != null && (obsBal - balBefore) > 0.05) return true
        return false
    }

    /**
     * Releases leftover activeBet / lockedRoundKey when the live game UI or phase transition
     * confirms no bet is currently active (e.g., Cancel is gone & Bet is enabled in BETTING_OPEN,
     * plane flew & returned to BETTING_OPEN without a readable crash text, or fallback timeout).
     * Preserves any just-finished activeBet in [pendingSettlementBet] so if the game ribbon
     * updates 1 scan later, the loss/win still settles cleanly for Double / Add / Keep progression.
     */
    private fun clearStaleBetLockIfNeeded(
        map: ScreenMap,
        nowMs: Long = System.currentTimeMillis(),
        forceRecoveredCheck: Boolean = false,
        pendingTimestampMs: Long = nowMs
    ): Boolean {
        val lifecycleNeedsHeal = activeBet == null &&
            lockedRoundKey == null &&
            _state.value.betLifecycleState in setOf(
                BetLifecycleState.BET_CONFIRMED,
                BetLifecycleState.WAITING_FOR_RESULT
            ) &&
            !isBetActionPending &&
            map.cancelButton == null &&
            map.cashOutButton == null &&
            map.phase == GamePhase.BETTING_OPEN
        if (activeBet == null && lockedRoundKey == null && !lifecycleNeedsHeal) return false
        // Never release or expire a live bet lock while off the game screen or recovering
        if (!map.gameWindowFound) return false
        val currentScreenGameId = resolveScreenGameId(map)
        val liveActive = activeBet
        if (liveActive != null && !betMatchesScreenGame(liveActive, currentScreenGameId)) {
            return false
        }

        if (map.phase == GamePhase.IN_FLIGHT || map.phase == GamePhase.CRASHED) {
            sawFlightOrCrashAfterBet = true
            sawCancelOrFlightAfterBet = true
        } else if (map.cancelButton != null) {
            sawCancelOrFlightAfterBet = true
        }
        // If Cancel button is actively visible for the panel, the bet is genuinely still active.
        if (map.cancelButton != null) return false

        val alreadyCashedOut = liveActive != null &&
            isBetAlreadyCashedOut(liveActive, map) &&
            map.cashOutButton == null
        val refTs = activeBet?.placedAtMs ?: lockedAtMs
        val elapsedMs = elapsedSinceTimestamp(refTs, nowMs)
        val noLiveFlightOrCashOut = map.liveMultiplier == null && map.cashOutButton == null
        val transitionedToNewBetting = map.phase == GamePhase.BETTING_OPEN &&
            noLiveFlightOrCashOut &&
            (previousPhase == GamePhase.IN_FLIGHT || previousPhase == GamePhase.CRASHED)
        val betBtnLower = map.betButton?.primaryText()?.trim()?.lowercase().orEmpty()
        val betBtnLooksLikeActualBet = map.betButton?.isEnabled == true &&
            !betBtnLower.contains("cancel") &&
            !betBtnLower.contains("cash")
        val hasUncertainRecentPending = activeBet == null &&
            lockedRoundKey != null &&
            elapsedMs < 800L &&
            pendingSettlementBets.any {
                it.isTapUncertain &&
                    it.roundSignature == lockedRoundKey &&
                    it.roundSignature !in settledBetSignatures &&
                    it.roundSignature !in outcomeAppliedSignatures
            }
        val openBetButtonProvesIdle = !hasUncertainRecentPending &&
            map.phase == GamePhase.BETTING_OPEN &&
            noLiveFlightOrCashOut &&
            betBtnLooksLikeActualBet &&
            (activeBet == null || sawFlightOrCrashAfterBet || alreadyCashedOut || forceRecoveredCheck || elapsedMs >= 2_500L)
        val canvasFallbackCleared = !hasUncertainRecentPending &&
            map.betButton == null &&
            map.phase != GamePhase.IN_FLIGHT &&
            noLiveFlightOrCashOut &&
            ((activeBet == null || ((sawFlightOrCrashAfterBet || alreadyCashedOut) && map.phase == GamePhase.BETTING_OPEN)) || elapsedMs >= 6_000L)

        if (transitionedToNewBetting || openBetButtonProvesIdle || canvasFallbackCleared) {
            val currentActive = activeBet
            if (currentActive != null) {
                if (currentActive.roundEpochId > 0L) {
                    lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, currentActive.roundEpochId)
                }
                if (sawCancelOrFlightAfterBet || transitionedToNewBetting || forceRecoveredCheck || elapsedMs >= 1_500L) {
                    val waitForCrashRead = !alreadyCashedOut && (
                        transitionedToNewBetting ||
                            forceRecoveredCheck ||
                            sawFlightOrCrashAfterBet ||
                            sawCancelOrFlightAfterBet ||
                            (openBetButtonProvesIdle && elapsedMs >= 2_500L)
                        )
                    upsertPendingBet(
                        currentActive.copy(
                            createdAtMs = pendingTimestampMs,
                            awaitingDelayedCrashRead = waitForCrashRead,
                            canClaimScreenBanner = true
                        )
                    )
                }
            } else if (roundEpochCounter > 0L && (transitionedToNewBetting || forceRecoveredCheck || sawFlightOrCrashAfterBet || (openBetButtonProvesIdle && elapsedMs >= 2_500L))) {
                lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, roundEpochCounter)
            }
            val clearTap = activeBet == null && map.cancelButton == null && map.cashOutButton == null
            if (!clearTap && !sawFlightOrCrashAfterBet && !transitionedToNewBetting && !forceRecoveredCheck) {
                lastBetTapRoundKey = computeRoundKey(map)
                lastBetTapAtEventMs = pendingTimestampMs
            }
            releaseBetLock(clearTapTracking = clearTap)
            return true
        }
        return false
    }

    suspend fun handleScreenEvent(map: ScreenMap) {
        initJob?.join()
        startJob?.join()
        processScreenMap(map, allowAutoBet = _state.value.isRunning)
    }

    /**
     * Called when user drags the floating BET hand over the game screen and drops it.
     * Scans accessibility nodes under [handBounds] to detect the game's Bet button,
     * saves calibration (or falls back to hand coordinates over active game windows),
     * and executes the verified Edit Stake & Bet real touch click.
     */
    fun onBetHandDraggedAndDropped(
        handBounds: RectBounds,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val currentDriver = driver
        val currentScheduler = scheduler
        if (!_state.value.serviceConnected || currentDriver == null || currentScheduler == null) {
            onResult?.invoke(false, "Enable BetManager Accessibility Service first")
            return
        }

        scope.launch {
            try {
                initJob?.join()
                startJob?.join()
                val detected = currentDriver.detectBetTargetAt(handBounds)
                if (detected == null) {
                    val hasExternalSurface = currentDriver.hasExternalWindowAt(handBounds)
                    if (!hasExternalSurface) {
                        repository.log(
                            LogCategory.SKIP,
                            "No Bet button under BET hand",
                            "Dropped at ${handBounds.centerX.toInt()},${handBounds.centerY.toInt()}"
                        )
                        _state.update {
                            it.copy(
                                betTargetDetected = (calibratedBetBounds ?: calibratedHandBounds) != null,
                                betTargetSummary = "No Bet button under hand — drag over Bet button"
                            )
                        }
                        onResult?.invoke(false, "Drag BET hand directly over the game Bet button")
                        return@launch
                    }

                    // Canvas / WebView surface without exposed button node: calibrate exact drop coordinates
                    calibratedHandBounds = handBounds
                    calibratedBetBounds = handBounds
                    repository.saveCalibratedHandBounds(handBounds.left, handBounds.top, handBounds.right, handBounds.bottom)
                    repository.saveCalibratedBetBounds(handBounds.left, handBounds.top, handBounds.right, handBounds.bottom)
                    repository.log(
                        LogCategory.DETECTION,
                        "BET hand coordinate target calibrated",
                        "Center=${handBounds.centerX.toInt()},${handBounds.centerY.toInt()}"
                    )

                    val freshMap = currentScheduler.runScan(ScanReason.PRE_BET_S2, handBounds)
                    processScreenMap(freshMap, allowAutoBet = false)
                    _state.update {
                        it.copy(
                            betTargetDetected = true,
                            betTargetSummary = "Hand target calibrated (${handBounds.centerX.toInt()}, ${handBounds.centerY.toInt()})"
                        )
                    }

                    if (activeBet != null || freshMap.cancelButton != null) {
                        onResult?.invoke(false, "Hand calibrated — round bet already active")
                        return@launch
                    }
                    if (freshMap.phase == GamePhase.IN_FLIGHT) {
                        onResult?.invoke(true, "Hand calibrated — waiting for next round")
                        return@launch
                    }

                    executeDirectCoordinateOrButtonClick(
                        betButton = null,
                        fallbackBounds = handBounds,
                        map = freshMap,
                        strategyName = "BET Hand Drag",
                        onResult = onResult
                    )
                    return@launch
                }

                calibratedBetBounds = detected.betButton.bounds
                calibratedHandBounds = handBounds
                repository.saveCalibratedBetBounds(
                    detected.betButton.bounds.left,
                    detected.betButton.bounds.top,
                    detected.betButton.bounds.right,
                    detected.betButton.bounds.bottom
                )
                repository.saveCalibratedHandBounds(handBounds.left, handBounds.top, handBounds.right, handBounds.bottom)
                repository.log(
                    LogCategory.DETECTION,
                    detected.matchReason,
                    "Panel ${detected.panelIndex} bounds=${detected.betButton.bounds}"
                )

                val freshMap = currentScheduler.runScan(ScanReason.PRE_BET_S2, detected.betButton.bounds)
                processScreenMap(freshMap, allowAutoBet = false)

                _state.update {
                    it.copy(
                        betTargetDetected = true,
                        betTargetSummary = detected.matchReason
                    )
                }

                if (activeBet != null || freshMap.cancelButton != null) {
                    onResult?.invoke(false, "Bet button detected — round bet already active")
                    return@launch
                }

                if (freshMap.phase == GamePhase.IN_FLIGHT || freshMap.betButton?.isEnabled == false) {
                    onResult?.invoke(true, "Bet button detected — waiting for betting window")
                    return@launch
                }

                if (freshMap.stakeField != null && freshMap.phase == GamePhase.BETTING_OPEN) {
                    executeBetForMap(
                        map = freshMap,
                        manualOverrideDecision = StrategyDecision(true, "BET Hand Drag", detected.matchReason),
                        isManualTrigger = true,
                        preferredBetBounds = detected.betButton.bounds,
                        onResult = onResult
                    )
                } else {
                    executeDirectCoordinateOrButtonClick(
                        betButton = freshMap.betButton ?: detected.betButton,
                        fallbackBounds = handBounds,
                        map = freshMap,
                        strategyName = "BET Hand Drag",
                        onResult = onResult
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("BetManagerEngine", "BET hand drag error", e)
                runCatching {
                    repository.log(LogCategory.ERROR, "BET hand action interrupted", e.message ?: "Accessibility read error")
                }
                _state.update { it.copy(statusLine = "Bet interrupted — tap BET to retry") }
                onResult?.invoke(false, "Bet interrupted — please try again")
            }
        }
    }

    /**
     * Triggered when user manually taps the floating BET hand.
     * Enforces the verified BetSequence when Bet + Stake box are exposed, or real coordinate tap
     * on the calibrated hand target when the game renders on Canvas without an editable node.
     */
    fun triggerManualHandBet(onResult: ((Boolean, String) -> Unit)? = null) {
        if (!_state.value.serviceConnected) {
            onResult?.invoke(false, "Accessibility service not connected")
            return
        }
        scope.launch {
            try {
                initJob?.join()
                startJob?.join()
                val manualSignalAtMs = executionClockMs()
                val targetBounds = calibratedBetBounds ?: calibratedHandBounds
                val map = scheduler?.runScan(ScanReason.PRE_BET_S2, targetBounds)
                    ?: return@launch

                processScreenMap(map, allowAutoBet = false)

                val manualNowMs = map.timestampMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                val manualCfg = repository.getConfig()
                if (manualCfg.gameAutoCashOutEnabled && _state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY) {
                    maybeScheduleProactiveAutoCashOutConfig(
                        map = map,
                        knownConfig = manualCfg,
                        preferredBounds = targetBounds ?: map.betButton?.bounds,
                        ignoreThrottle = true
                    )
                }
                clearStaleBetActionLocksIfTimedOut(manualNowMs)
                clearGhostBetLockIfIdle(map, manualNowMs, isManualTap = true)

                val roundKey = computeRoundKey(map)
                val hardBlocked = hasHardBetBlock(
                    map = map,
                    config = manualCfg,
                    roundKey = roundKey,
                    checkAco = false
                )
                if (!hardBlocked) {
                    lockedRoundKey = null
                    lockedAtMs = 0L
                    lastBetTapRoundKey = null
                    lastBetTapAtEventMs = 0L
                    roundBetAcceptedSignatures.remove(roundKey)
                }
                if (activeBet != null || map.cancelButton != null || map.cashOutButton != null || hasConfirmedPendingBetForRound(roundKey, map)) {
                    val msg = "Bet already active for current round"
                    repository.log(LogCategory.SKIP, "Floating BET hand locked: $msg")
                    onResult?.invoke(false, msg)
                    return@launch
                }

                if (map.phase == GamePhase.BETTING_OPEN &&
                    map.cancelButton == null &&
                    map.cashOutButton == null &&
                    map.liveMultiplier == null &&
                    (map.betButton?.isEnabled == true || targetBounds != null)
                ) {
                    postCashOutFlightActive = false
                    postCashOutRoundEndedAwaitingOpen = false
                    postCashOutConsecutiveCleanOpenScans = 0
                    lastCashedOutRoundSignature = null
                }
                if (postCashOutFlightActive || map.liveMultiplier != null || (postCashOutRoundEndedAwaitingOpen && map.phase != GamePhase.BETTING_OPEN)) {
                    val msg = if (postCashOutFlightActive || map.liveMultiplier != null) {
                        "Post-cashout plane still in flight — wait for round end"
                    } else {
                        "Round ended — wait for next betting window"
                    }
                    repository.log(LogCategory.SKIP, "Floating BET hand locked: $msg")
                    onResult?.invoke(false, msg)
                    return@launch
                }

                if (map.phase == GamePhase.IN_FLIGHT) {
                    onResult?.invoke(false, "Plane in flight — wait for next betting window")
                    return@launch
                }

                if (map.betButton != null && map.stakeField != null && map.phase == GamePhase.BETTING_OPEN) {
                    executeBetForMap(
                        map = map,
                        manualOverrideDecision = StrategyDecision(true, "Manual BET Hand", "Floating BET hand tapped"),
                        isManualTrigger = true,
                        preferredBetBounds = targetBounds,
                        signalDetectedAtMs = manualSignalAtMs,
                        executionRequestedAtMs = executionClockMs(),
                        onResult = onResult
                    )
                } else if (map.betButton != null && map.betButton.isEnabled) {
                    executeDirectCoordinateOrButtonClick(
                        betButton = map.betButton,
                        fallbackBounds = targetBounds ?: map.betButton.bounds,
                        map = map,
                        strategyName = "Manual BET Hand",
                        signalDetectedAtMs = manualSignalAtMs,
                        onResult = onResult
                    )
                } else if (targetBounds != null) {
                    executeDirectCoordinateOrButtonClick(
                        betButton = null,
                        fallbackBounds = targetBounds,
                        map = map,
                        strategyName = "Manual BET Hand",
                        signalDetectedAtMs = manualSignalAtMs,
                        onResult = onResult
                    )
                } else {
                    executeBetForMap(
                        map = map,
                        manualOverrideDecision = StrategyDecision(true, "Manual BET Hand", "Floating BET hand tapped"),
                        isManualTrigger = true,
                        preferredBetBounds = targetBounds,
                        signalDetectedAtMs = manualSignalAtMs,
                        executionRequestedAtMs = executionClockMs(),
                        onResult = onResult
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("BetManagerEngine", "Manual BET hand tap error", e)
                runCatching {
                    repository.log(LogCategory.ERROR, "Manual BET action interrupted", e.message ?: "Accessibility read error")
                }
                _state.update { it.copy(statusLine = "Bet interrupted — tap BET to retry") }
                onResult?.invoke(false, "Bet interrupted — please try again")
            }
        }
    }

    /**
     * Called when user drags the floating CASHOUT hand over the game screen and drops it.
     * Calibrates onto the game's Cash Out button (or Canvas coordinates without tapping Bet during betting).
     * Never changes BET hand state or triggers a bet.
     */
    fun onCashOutHandDraggedAndDropped(
        handBounds: RectBounds,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val currentDriver = driver
        val currentScheduler = scheduler
        if (!_state.value.serviceConnected || currentDriver == null || currentScheduler == null) {
            onResult?.invoke(false, "Enable BetManager Accessibility Service first")
            return
        }
        scope.launch {
            initJob?.join()
            if (repository.getConfig().gameAutoCashOutEnabled) {
                onResult?.invoke(false, "Game Auto Cash Out is enabled in settings — Cash Out hand is disabled")
                return@launch
            }
            startJob?.join()
            val detected = currentDriver.detectCashOutTargetAt(handBounds)
            if (detected == null) {
                val hasExternalSurface = currentDriver.hasExternalWindowAt(handBounds)
                if (!hasExternalSurface) {
                    repository.log(
                        LogCategory.SKIP,
                        "No Cash Out button under CASHOUT hand",
                        "Dropped at ${handBounds.centerX.toInt()},${handBounds.centerY.toInt()}"
                    )
                    _state.update {
                        it.copy(
                            cashOutTargetDetected = activeCashOutTargetBounds() != null,
                            cashOutTargetSummary = "No Cash Out button under hand — drag over Cash Out"
                        )
                    }
                    onResult?.invoke(false, "Drag CASHOUT hand directly over the game Cash Out button")
                    return@launch
                }

                val freshMap = currentScheduler.runScan(ScanReason.PRE_BET_S2, null, handBounds)
                processScreenMap(freshMap, allowAutoBet = false)
                val protectedOverlap = listOfNotNull(
                    freshMap.betButton?.bounds,
                    freshMap.stakeField?.bounds,
                    freshMap.autoTabButton?.bounds,
                    freshMap.autoCashOutSwitchTarget?.bounds,
                    freshMap.autoCashOutTargetField?.bounds,
                    calibratedBetBounds
                ).any { !it.isEmpty && it.overlaps(handBounds) }
                if (protectedOverlap) {
                    repository.log(LogCategory.SKIP, "Cash Out hand rejected: overlaps betting or Auto Cash Out control")
                    onResult?.invoke(false, "Cash Out hand cannot overlap Bet, Stake, or Auto Cash Out controls")
                    return@launch
                }
                // Canvas / WebView or pre-flight drop: calibrate exact drop coordinates ONLY (never click blindly)
                calibratedCashOutHandBounds = handBounds
                calibratedCashOutBounds = handBounds
                repository.saveCalibratedCashOutHandBounds(handBounds.left, handBounds.top, handBounds.right, handBounds.bottom)
                repository.saveCalibratedCashOutBounds(handBounds.left, handBounds.top, handBounds.right, handBounds.bottom)
                repository.log(
                    LogCategory.DETECTION,
                    "CASHOUT hand coordinate target calibrated",
                    "Center=${handBounds.centerX.toInt()},${handBounds.centerY.toInt()}"
                )
                _state.update {
                    it.copy(
                        cashOutTargetDetected = true,
                        cashOutTargetSummary = "Cash Out target calibrated (${handBounds.centerX.toInt()}, ${handBounds.centerY.toInt()})"
                    )
                }

                onResult?.invoke(
                    true,
                    if (freshMap.phase == GamePhase.IN_FLIGHT) {
                        "Cash Out hand calibrated — tap to Cash Out"
                    } else {
                        "Cash Out hand calibrated — waiting for flight"
                    }
                )
                return@launch
            }

            val freshMap = currentScheduler.runScan(ScanReason.PRE_BET_S2, null, detected.cashOutButton.bounds)
            processScreenMap(freshMap, allowAutoBet = false)
            val protectedOverlap = listOfNotNull(
                freshMap.betButton?.bounds,
                freshMap.stakeField?.bounds,
                freshMap.autoTabButton?.bounds,
                freshMap.autoCashOutSwitchTarget?.bounds,
                freshMap.autoCashOutTargetField?.bounds,
                calibratedBetBounds
            ).any { !it.isEmpty && it.overlaps(detected.cashOutButton.bounds) }
            if (protectedOverlap) {
                repository.log(LogCategory.SKIP, "Cash Out hand rejected: overlaps betting or Auto Cash Out control")
                onResult?.invoke(false, "Cash Out hand cannot overlap Bet, Stake, or Auto Cash Out controls")
                return@launch
            }
            calibratedCashOutBounds = detected.cashOutButton.bounds
            calibratedCashOutHandBounds = handBounds
            repository.saveCalibratedCashOutBounds(
                detected.cashOutButton.bounds.left,
                detected.cashOutButton.bounds.top,
                detected.cashOutButton.bounds.right,
                detected.cashOutButton.bounds.bottom
            )
            repository.saveCalibratedCashOutHandBounds(handBounds.left, handBounds.top, handBounds.right, handBounds.bottom)
            repository.log(
                LogCategory.DETECTION,
                detected.matchReason,
                "Panel ${detected.panelIndex} bounds=${detected.cashOutButton.bounds}"
            )
            _state.update {
                it.copy(
                    cashOutTargetDetected = true,
                    cashOutTargetSummary = detected.matchReason
                )
            }

            val notAlreadyCashedOut = freshMap.cashedOutMultiplier == null &&
                freshMap.winBannerAmount == null &&
                activeBet?.observedCashOutMultiplier == null &&
                activeBet?.observedWinAmount == null
            if ((freshMap.phase == GamePhase.IN_FLIGHT || freshMap.cashOutButton != null) &&
                freshMap.phase != GamePhase.CRASHED &&
                notAlreadyCashedOut
            ) {
                executeManualCashOutForMap(
                    map = freshMap,
                    fallbackBounds = detected.cashOutButton.bounds,
                    onResult = onResult
                )
            } else {
                onResult?.invoke(true, "${detected.matchReason} calibrated")
            }
        }
    }

    /**
     * Triggered when user manually taps the floating CASHOUT hand.
     * Operates exclusively on cashOutMutex without touching sequenceMutex or BET hand actions.
     */
    fun triggerManualHandCashOut(onResult: ((Boolean, String) -> Unit)? = null) {
        if (!_state.value.serviceConnected) {
            onResult?.invoke(false, "Accessibility service not connected")
            return
        }
        scope.launch {
            try {
                initJob?.join()
                if (repository.getConfig().gameAutoCashOutEnabled) {
                    onResult?.invoke(false, "Game Auto Cash Out is enabled in settings — manual cashout hand tap disabled")
                    return@launch
                }
                startJob?.join()
                val targetBounds = activeCashOutTargetBounds()
                val map = scheduler?.runScan(ScanReason.PRE_BET_S2, null, targetBounds)
                    ?: return@launch
                processScreenMap(map, allowAutoBet = false)
                executeManualCashOutForMap(
                    map = map,
                    fallbackBounds = targetBounds,
                    onResult = onResult
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("BetManagerEngine", "Manual CASHOUT hand tap error", e)
                onResult?.invoke(false, "Cash Out interrupted — please try again")
            }
        }
    }

    private suspend fun executeManualCashOutForMap(
        map: ScreenMap,
        fallbackBounds: RectBounds?,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val currentDriver = driver ?: return
        val config = repository.getConfig()

        if (!cashOutMutex.tryLock()) {
            onResult?.invoke(false, "Cash Out already in progress")
            return
        }

        try {
            if (isCashOutActionPending) {
                onResult?.invoke(false, "Cash Out already in progress")
                return
            }
            val currentBet = activeBet
            val cashOutBtn = map.cashOutButton?.takeIf {
                it.isVisible && it.isEnabled && !it.bounds.isEmpty &&
                    (it.isClickable || it.className.contains("Button", ignoreCase = true))
            }
            if (map.phase == GamePhase.CRASHED && cashOutBtn == null) {
                onResult?.invoke(false, "Round already crashed")
                return
            }
            val alreadyCashedOut = map.cashedOutMultiplier != null ||
                map.winBannerAmount != null ||
                currentBet?.observedCashOutMultiplier != null ||
                currentBet?.observedWinAmount != null
            val betAlreadyExecutedCashOut = cashOutBtn == null &&
                currentBet != null &&
                isSignatureCashedOut(currentBet.roundSignature)
            if (alreadyCashedOut || betAlreadyExecutedCashOut) {
                onResult?.invoke(false, "Bet already cashed out")
                return
            }
            val overlapsBetOrCancel = fallbackBounds != null && !fallbackBounds.isEmpty && (
                map.betButton?.bounds?.overlaps(fallbackBounds) == true ||
                    map.cancelButton?.bounds?.overlaps(fallbackBounds) == true ||
                    map.stakeField?.bounds?.overlaps(fallbackBounds) == true ||
                    map.autoTabButton?.bounds?.overlaps(fallbackBounds) == true ||
                    map.autoCashOutSwitchTarget?.bounds?.overlaps(fallbackBounds) == true ||
                    map.autoCashOutTargetField?.bounds?.overlaps(fallbackBounds) == true ||
                    calibratedBetBounds?.let { !it.isEmpty && it.overlaps(fallbackBounds) } == true
                )
            val coordinateFallback = if (
                cashOutBtn == null &&
                fallbackBounds != null &&
                !fallbackBounds.isEmpty &&
                !overlapsBetOrCancel &&
                (map.gameWindowFound || currentDriver.hasExternalWindowAt(fallbackBounds))
            ) {
                fallbackBounds
            } else {
                null
            }
            if (cashOutBtn == null && coordinateFallback == null) {
                val reason = when {
                    overlapsBetOrCancel -> "Cash Out target overlaps Bet/Cancel — wait for flight"
                    fallbackBounds != null && !fallbackBounds.isEmpty -> "Open game window before tapping Cash Out"
                    else -> "Drag CASHOUT hand over game Cash Out button first"
                }
                onResult?.invoke(false, reason)
                return
            }

            invalidateTimedCashOut("Manual cashout triggered via CASHOUT hand", markSignatureInvalid = true)
            isCashOutActionPending = true
            var executedSuccessfully = false
            try {
                _state.update {
                    it.copy(
                        cashOutHandState = FloatingHandState.LOCKED,
                        cashOutHandStatusText = "Cashing Out"
                    )
                }
                val clickResult = currentDriver.clickCalibratedCashOut(
                    target = cashOutBtn,
                    fallbackBounds = coordinateFallback,
                    sourceFunction = "AutomationEngine.executeManualCashOutForMap"
                )
                val multLabel = map.liveMultiplier?.let { "${StakeCalculator.formatStake(it)}x" } ?: "in-flight"
                if (clickResult.isProceedable) {
                    executedSuccessfully = true
                    markManualCashOutExecuted(currentBet?.roundSignature)
                    repository.log(
                        LogCategory.BET,
                        "Manual Cash Out requested via CASHOUT hand",
                        "Multiplier=$multLabel · method=${clickResult.outcome}"
                    )
                    _state.update {
                        it.copy(
                            statusLine = "Cash Out requested ($multLabel)",
                            cashOutHandStage = CashOutHandStage.CASHOUT_EXECUTED
                        )
                    }
                    onResult?.invoke(true, "Cash Out requested")
                } else {
                    repository.log(
                        LogCategory.SKIP,
                        "Manual Cash Out rejected: ${clickResult.reason}",
                        "Multiplier=$multLabel"
                    )
                    onResult?.invoke(false, clickResult.reason)
                }
            } finally {
                isCashOutActionPending = false
                _state.update {
                    it.copy(
                        cashOutHandState = if (it.phase == GamePhase.IN_FLIGHT) FloatingHandState.LOCKED else FloatingHandState.WAITING,
                        cashOutHandStatusText = if (executedSuccessfully) "Cash Out executed" else if (it.phase == GamePhase.IN_FLIGHT) "Requested" else "Waiting",
                        cashOutHandStage = if (executedSuccessfully) CashOutHandStage.CASHOUT_EXECUTED else it.cashOutHandStage
                    )
                }
            }
        } finally {
            cashOutMutex.unlock()
        }
    }

    suspend fun processScreenMap(map: ScreenMap, allowAutoBet: Boolean) {
        val pendingStart = startJob
        if (isStarting && pendingStart != null && pendingStart.isActive &&
            kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job] !== pendingStart
        ) {
            pendingStart.join()
        }
        val postAction: PostScanAction = scanMutex.withLock {
        driver?.lastScreenContext = map
        val nowMs = map.timestampMs.takeIf { it > 0L } ?: scheduler?.currentTimeMs() ?: System.currentTimeMillis()
        if (engineStartedAtMs == 0L || (map.timestampMs > 0L && engineStartedAtMs > map.timestampMs)) {
            engineStartedAtMs = nowMs
        }
        val eventTimeMs = nowMs
        val config = repository.getConfig()
        val rules = repository.getRules()

        // Capture identified platform/game into persistent session snapshot as soon as the active game is seen
        val currentlyRunning = _state.value.isRunning
        if (!sessionIntentionallyStopped) {
            val currentSnap = activeSessionSnapshot
            val isActualGameActive = map.gameWindowFound &&
                map.platformScreenType !in setOf(
                    PlatformScreenType.GAME_LOBBY,
                    PlatformScreenType.PLATFORM_HOME,
                    PlatformScreenType.LOGIN_SCREEN
                )
            if ((currentSnap == null || !currentSnap.hasIdentifiedGameAndPlatform) && isActualGameActive) {
                val identified = buildUpdatedSessionSnapshot(
                    base = currentSnap,
                    map = map,
                    config = config,
                    eventTimeMs = eventTimeMs,
                    recoveryState = GameRecoveryState.SESSION_ACTIVE
                )
                activeSessionSnapshot = identified
                repository.saveGameSessionSnapshot(identified)
            }
        }

        val recoveryEval = if (!sessionIntentionallyStopped &&
            !repository.isAppExited() &&
            activeSessionSnapshot?.let { it.sessionActive && it.hasIdentifiedGameAndPlatform } == true
        ) {
            recoveryManager.evaluate(
                saved = activeSessionSnapshot,
                map = map,
                isRunning = currentlyRunning,
                driver = driver,
                eventTimeMs = eventTimeMs
            ).also { eval ->
                eval.updatedSnapshot?.let { updated ->
                    val synced = syncSessionFields(updated, config, map, eventTimeMs)
                    if (synced != activeSessionSnapshot) {
                        activeSessionSnapshot = synced
                        repository.saveGameSessionSnapshot(synced)
                    }
                }
                if (!eval.logMessage.isNullOrBlank()) {
                    val key = "${eval.recoveryState.name}:${eval.logMessage}"
                    if (key != lastLoggedRecoveryKey) {
                        lastLoggedRecoveryKey = key
                        repository.log(eval.logCategory, eval.logMessage)
                    }
                }
            }
        } else {
            null
        }

        if (recoveryEval?.recoveryState == GameRecoveryState.SESSION_ACTIVE) {
            gameReconnectionJob?.cancel()
            gameReconnectionJob = null
        }

        if (recoveryEval != null && recoveryEval.recoveryState.isInRecoveryFlow) {
            invalidatePreparedStakeState(
                "Game recovery/exit boundary (${recoveryEval.recoveryState.name})",
                bumpSessionGeneration = true
            )
        }

        if (currentlyRunning && !sessionIntentionallyStopped) {
            logForensicScreenTransition(map, recoveryEval)
        }

        // Separate accidental game-exit warning alarm (rings through AlarmAudioController even if other alarms/notifications are OFF)
        val snapForExitCheck = activeSessionSnapshot
        if (currentlyRunning &&
            !sessionIntentionallyStopped &&
            !repository.isAppExited() &&
            snapForExitCheck != null &&
            snapForExitCheck.sessionActive &&
            snapForExitCheck.hasIdentifiedGameAndPlatform
        ) {
            val samePlatformValidGame = map.gameWindowFound &&
                recoveryManager.isSameBettingPlatform(snapForExitCheck, map) &&
                !recoveryManager.isWrongGameActive(snapForExitCheck, map) &&
                recoveryEval?.recoveryState == GameRecoveryState.SESSION_ACTIVE
            if (samePlatformValidGame) {
                exitAlarmTriggeredForDeparture = false
                stopOwnExitAlarmIfRinging()
            } else if (repository.isGameExitAlarmEnabled()) {
                val isOwnApp = (!ownAppPackageName.isNullOrBlank() && map.packageName == ownAppPackageName) ||
                    map.packageName == resolvedExitAlarmContext()?.packageName ||
                    map.packageName.contains("betmanager", ignoreCase = true)
                val isLauncherExit = AccessibilityController.isLauncherPackage(map.packageName)
                val isIgnoredPkg = AccessibilityController.isIgnoredSystemPackage(map.packageName, ownAppPackageName.orEmpty()) &&
                    !isLauncherExit
                val missingElapsedMs = if (snapForExitCheck.gameMissingSinceMs > 0L) {
                    (nowMs - snapForExitCheck.gameMissingSinceMs).coerceAtLeast(0L)
                } else {
                    0L
                }
                val isTransientLoading = (map.platformScreenType == com.example.service.PlatformScreenType.LOADING_OR_ERROR ||
                    map.packageName.isBlank() ||
                    (!map.gameWindowFound && map.packageName.equals(snapForExitCheck.platformPackage, ignoreCase = true) &&
                        map.platformScreenType != com.example.service.PlatformScreenType.GAME_LOBBY &&
                        map.platformScreenType != com.example.service.PlatformScreenType.PLATFORM_HOME)) &&
                    missingElapsedMs < GameSessionRecoveryManager.LOADING_GRACE_MS
                val isSamePlatformExit = recoveryManager.isSameBettingPlatform(snapForExitCheck, map) &&
                    recoveryEval?.recoveryState == GameRecoveryState.GAME_MISSING &&
                    !map.hasImeWindow &&
                    driver?.hasImeWindow() != true &&
                    !isTransientLoading
                val isExternalExit = !map.gameWindowFound &&
                    recoveryEval?.recoveryState == GameRecoveryState.GAME_MISSING &&
                    map.packageName.isNotBlank() &&
                    !isOwnApp &&
                    !isIgnoredPkg &&
                    !map.hasImeWindow &&
                    driver?.hasImeWindow() != true &&
                    !isTransientLoading &&
                    snapForExitCheck.missingScanCount >= 2 &&
                    missingElapsedMs >= 1_000L &&
                    !recoveryManager.isSameBettingPlatform(snapForExitCheck, map)
                if ((isSamePlatformExit || isExternalExit) && !exitAlarmTriggeredForDeparture) {
                    exitAlarmTriggeredForDeparture = true
                    lastObservedGameWindowFound = false
                    lastObservedGameIdentity = null
                    advanceSessionGenerationAndResetAco(
                        reason = "Game screen departed / backgrounded",
                        clearScreenContext = true,
                        nextStatus = AutoCashOutConfigStatus.NOT_DETECTED
                    )
                    val audits = driver?.getRecentTouchAudits().orEmpty()
                    val recentAudit = audits.lastOrNull { audit ->
                        audit.decision == TouchAuditDecision.DISPATCHED &&
                            (nowMs - audit.timestampMs) in 0L..3000L &&
                            audit.actionType != TouchActionType.BET_TAP &&
                            audit.actionType != TouchActionType.CASHOUT_TAP &&
                            audit.actionType != TouchActionType.FIELD_FOCUS_TAP &&
                            audit.actionType != TouchActionType.AUTO_CASHOUT_CONTROL
                    }
                    val viewport = map.viewportBounds
                    val normX = if (recentAudit != null && recentAudit.tapX != null && viewport != null && viewport.width > 0) {
                        (recentAudit.tapX - viewport.left) / viewport.width.toFloat()
                    } else -1f
                    val normY = if (recentAudit != null && recentAudit.tapY != null && viewport != null && viewport.height > 0) {
                        (recentAudit.tapY - viewport.top) / viewport.height.toFloat()
                    } else -1f

                    if (normX >= 0f && normY >= 0f && snapForExitCheck.suspectedExitNormX < 0f) {
                        val updatedSnap = snapForExitCheck.copy(
                            suspectedExitNormX = normX,
                            suspectedExitNormY = normY,
                            suspectedExitGameId = snapForExitCheck.gameId
                        )
                        activeSessionSnapshot = updatedSnap
                        repository.saveGameSessionSnapshot(updatedSnap)
                    }

                    val title = "Left game screen - ${snapForExitCheck.gameTitle}"
                    activeExitAlarmTitle = title
                    AlarmAudioController.startAlarm(
                        context = resolvedExitAlarmContext(),
                        settings = repository.getNotificationSettings(),
                        title = title,
                        nowMs = nowMs,
                        bypassAlarmProfileGates = true
                    )
                    repository.log(
                        LogCategory.DETECTION,
                        title,
                        "Game-exit warning alarm triggered (screenType=${map.platformScreenType.name}, state=${recoveryEval?.recoveryState?.name ?: "EXTERNAL"})"
                    )
                }
            }
        }

        val effectiveGameValid = !(recoveryEval?.pauseCrashTracking ?: false)
        val currentScreenGameId = resolveSessionGameIdentity(
            map = map,
            updateLockIfGameWindow = effectiveGameValid
        ).first
        if (effectiveGameValid && map.gameWindowFound) {
            if (lastActiveObservedGameId != null && !lastActiveObservedGameId.equals(currentScreenGameId, ignoreCase = true)) {
                liveRecordedMultipliers.clear()
                liveCrashSamples.clear()
                lastTimeMatchedSignatures.clear()
                liveMultiplierSequenceCounter = 0L
                crashTracker.resetSession()
                clearPostCashOutRoundLock()
                previousPhase = GamePhase.UNKNOWN
                lastNonFlightLiveMultiplier = null
                lastBetTapRoundKey = null
                if (activeBet == null) {
                    lockedRoundKey = null
                }
                roundEpochCounter++
                pendingEpochAdvanceOnCleanOpen = false
                invalidatePreparedStakeState(
                    "Game switched ($lastActiveObservedGameId -> $currentScreenGameId)",
                    bumpSessionGeneration = true
                )
            }
            lastActiveObservedGameId = currentScreenGameId
        }
        if (effectiveGameValid) {
            // If an uncertain tap in the current round subsequently exposes Cancel/Cash Out or exact balance deduction, promote to activeBet
            if (activeBet == null) {
                val currentEpochUncertainIdx = pendingSettlementBets.indexOfLast {
                    it.roundEpochId == roundEpochCounter &&
                        it.isTapUncertain &&
                        betMatchesScreenGame(it, currentScreenGameId)
                }
                if (currentEpochUncertainIdx >= 0) {
                    val candidate = pendingSettlementBets[currentEpochUncertainIdx]
                    val conflictingOpenBet = map.phase == GamePhase.BETTING_OPEN &&
                        map.betButton?.isEnabled == true &&
                        map.cancelButton == null
                    val btnConfirms = map.cancelButton != null ||
                        (map.cashOutButton != null && !conflictingOpenBet)
                    val balDeducted = candidate.balanceBeforeBet != null && map.balance != null &&
                        kotlin.math.abs((candidate.balanceBeforeBet - candidate.stake) - map.balance) <= 0.05 &&
                        (map.phase == GamePhase.IN_FLIGHT || map.betButton == null)
                    if (btnConfirms || balDeducted) {
                        val promoted = pendingSettlementBets.removeAt(currentEpochUncertainIdx).copy(
                            isTapUncertain = false,
                            balanceAfterConfirm = map.balance ?: candidate.balanceAfterConfirm,
                            balanceDeductedConfirmed = balDeducted || candidate.balanceDeductedConfirmed
                        )
                        activeBet = promoted
                        latestConfirmedBetEpoch = maxOf(latestConfirmedBetEpoch, promoted.roundEpochId)
                        lockedRoundKey = promoted.roundSignature
                        transitionBetLifecycle(BetLifecycleState.BET_CONFIRMED)
                        transitionBetLifecycle(BetLifecycleState.WAITING_FOR_RESULT)
                    }
                }
            }

            // Once a subsequent round actually enters flight or crashes, older pending bets stop claiming delayed banners/crashes
            if ((map.phase == GamePhase.IN_FLIGHT || map.phase == GamePhase.CRASHED) && pendingSettlementBets.isNotEmpty()) {
                for (i in pendingSettlementBets.indices) {
                    val p = pendingSettlementBets[i]
                    if (p.roundEpochId < roundEpochCounter && betMatchesScreenGame(p, currentScreenGameId)) {
                        pendingSettlementBets[i] = p.copy(
                            awaitingDelayedCrashRead = false,
                            canClaimScreenBanner = false
                        )
                    }
                }
            }

            val currentActive = activeBet?.takeIf { betMatchesScreenGame(it, currentScreenGameId) }
            val activeCanClaimOutcomeBanners = currentActive != null &&
                map.phase != GamePhase.UNKNOWN &&
                map.cashOutButton == null &&
                map.cancelButton == null &&
                (sawFlightOrCrashAfterBet || map.phase == GamePhase.IN_FLIGHT || map.phase == GamePhase.CRASHED)
            if (currentActive != null) {
                activeBet = enrichBetWithScreenEvidence(
                    bet = currentActive,
                    map = map,
                    allowOutcomeBanners = activeCanClaimOutcomeBanners,
                    allowBalance = true
                )
            }

            if (pendingSettlementBets.isNotEmpty()) {
                val pendingSnapshot = pendingSettlementBets.toList()
                val latestBannerClaimIdx = if (!activeCanClaimOutcomeBanners) {
                    pendingSnapshot.indexOfLast {
                        it.canClaimScreenBanner && betMatchesScreenGame(it, currentScreenGameId)
                    }
                } else {
                    -1
                }
                for (i in pendingSnapshot.indices) {
                    val pendingItem = pendingSnapshot[i]
                    if (!betMatchesScreenGame(pendingItem, currentScreenGameId)) continue
                    val allowBannersForPending = i == latestBannerClaimIdx
                    val isLatestPending = i == pendingSnapshot.lastIndex
                    val hasNewerConfirmedBet = pendingItem.roundEpochId < latestConfirmedBetEpoch
                    val allowBalForPending = activeBet == null &&
                        !hasNewerConfirmedBet &&
                        pendingItem.roundEpochId >= (roundEpochCounter - 1L) &&
                        (isLatestPending || pendingSnapshot.size == 1)
                    val enrichedPending = enrichBetWithScreenEvidence(
                        bet = pendingItem,
                        map = map,
                        allowOutcomeBanners = allowBannersForPending,
                        allowBalance = allowBalForPending
                    ) ?: continue
                    val liveIdx = pendingSettlementBets.indexOfFirst { it.roundSignature == pendingItem.roundSignature }
                    if (liveIdx >= 0) {
                        runCatching { pendingSettlementBets[liveIdx] = enrichedPending }
                    }
                }
            }
        }

        if (pendingSettlementBets.isNotEmpty() && map.gameWindowFound && effectiveGameValid) {
            val snapshotList = pendingSettlementBets.filter { betMatchesScreenGame(it, currentScreenGameId) }
            var anySettled = false
            for (pending in snapshotList) {
                val hasBalanceWinEvidence = (pending.balanceAfterConfirm != null && pending.latestObservedBalance != null &&
                    (pending.latestObservedBalance - pending.balanceAfterConfirm) >= pending.stake * 1.01) ||
                    (pending.balanceBeforeBet != null && pending.latestObservedBalance != null &&
                        (pending.latestObservedBalance - pending.balanceBeforeBet) > 0.05)
                val hasBalanceLossWithCrash = pending.observedCrashMultiplier != null &&
                    pending.latestObservedBalance != null
                val pendingAgeMs = if (pending.createdAtMs > 0L) elapsedSinceTimestamp(pending.createdAtMs, eventTimeMs) else 0L
                val hasEndedRoundBalanceLoss = pending.observedCrashMultiplier == null &&
                    pending.balanceBeforeBet != null &&
                    pending.latestObservedBalance != null &&
                    kotlin.math.abs((pending.balanceBeforeBet - pending.stake) - pending.latestObservedBalance) <= stakeDeductionTolerance(pending.stake) &&
                    (!pending.isTapUncertain || pending.roundEpochId < roundEpochCounter) &&
                    map.phase != GamePhase.IN_FLIGHT &&
                    (!pending.awaitingDelayedCrashRead || pendingAgeMs >= 2_000L) &&
                    pendingAgeMs >= 0L
                val hasDisprovedUncertainBalance = pending.isTapUncertain &&
                    pending.observedCrashMultiplier != null &&
                    pending.balanceBeforeBet != null &&
                    pending.latestObservedBalance != null &&
                    !pending.balanceDeductedConfirmed &&
                    pending.balanceAfterConfirm == null &&
                    pending.observedCashOutMultiplier == null &&
                    pending.observedWinAmount == null &&
                    map.cancelButton == null &&
                    map.cashOutButton == null &&
                    map.phase != GamePhase.IN_FLIGHT &&
                    kotlin.math.abs(pending.latestObservedBalance - pending.balanceBeforeBet) <= 0.05
                val hasDirectEvidence = pending.observedCashOutMultiplier != null ||
                    pending.observedWinAmount != null ||
                    hasBalanceWinEvidence ||
                    hasBalanceLossWithCrash ||
                    hasEndedRoundBalanceLoss ||
                    hasDisprovedUncertainBalance
                val timedOut = pending.createdAtMs > 0L && elapsedSinceTimestamp(pending.createdAtMs, eventTimeMs) > 4_000L
                val idleTargetReady = map.betButton?.isEnabled == true ||
                    (map.betButton == null && activeTargetBounds() != null)
                val unconfirmedIdleOpenTimedOut = map.phase == GamePhase.BETTING_OPEN &&
                    idleTargetReady &&
                    pending.createdAtMs > 0L &&
                    maxOf(
                        elapsedSinceTimestamp(pending.createdAtMs, eventTimeMs),
                        if (pending.placedAtMs > 0L) elapsedSinceTimestamp(pending.placedAtMs, System.currentTimeMillis()) else 0L
                    ) >= 800L
                val noProofOfAcceptance = !pending.balanceDeductedConfirmed &&
                    pending.balanceAfterConfirm == null &&
                    pending.observedCashOutMultiplier == null &&
                    pending.observedWinAmount == null &&
                    map.cancelButton == null &&
                    map.cashOutButton == null &&
                    map.phase != GamePhase.IN_FLIGHT
                val staleUnconfirmedNoBet = noProofOfAcceptance &&
                    (pending.roundEpochId < roundEpochCounter || timedOut || (pending.isTapUncertain && unconfirmedIdleOpenTimedOut) || (map.phase == GamePhase.BETTING_OPEN && idleTargetReady && timedOut))
                if (hasDirectEvidence) {
                    val settled = settleWithoutCrashRead(
                        bet = pending,
                        config = config,
                        latestMap = map,
                        allowNoBetOnUnconfirmedTimeout = false
                    )
                    if (settled) {
                        if (pending.roundEpochId > 0L) {
                            lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, pending.roundEpochId)
                        }
                        removePendingBet(pending.roundSignature)
                        anySettled = true
                    }
                } else if (staleUnconfirmedNoBet) {
                    if (pending.roundEpochId > 0L) {
                        lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, pending.roundEpochId)
                    }
                    if (lockedRoundKey == pending.roundSignature && activeBet == null) {
                        lockedRoundKey = null
                        lockedAtMs = 0L
                    }
                    if (lastBetTapRoundKey == pending.roundSignature) {
                        lastBetTapRoundKey = null
                        lastBetTapAtEventMs = 0L
                    }
                    roundBetAcceptedSignatures.remove(pending.roundSignature)
                    settledBetSignatures.add(pending.roundSignature)
                    removePendingBet(pending.roundSignature)
                    recordNoBetAttempt(
                        roundKey = pending.roundSignature,
                        reason = "Unconfirmed attempt timed out without acceptance proof — resolved as NO_BET",
                        crashMult = pending.observedCrashMultiplier,
                        targetMult = pending.targetMultiplier.coerceAtLeast(1.01),
                        siteUrl = map.siteUrl,
                        timestampMs = eventTimeMs,
                        explicitRoundId = repository.getMappedRoundId(pending.roundSignature)
                    )
                    if (activeBet == null && pendingSettlementBets.isEmpty() && !isBetActionPending &&
                        _state.value.betLifecycleState != BetLifecycleState.WAITING_FOR_SIGNAL
                    ) {
                        transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                    }
                    repository.log(
                        LogCategory.SKIP,
                        "Cleared stale unconfirmed bet lock",
                        "No cancel button or deduction observed for ${pending.roundSignature}; resolved deterministically as NO_BET"
                    )
                    anySettled = true
                }
            }
            if (anySettled) {
                persistSnapshotAfterChange(config, map, eventTimeMs)
            }
        }

        val crashUpdate = if (effectiveGameValid && map.gameWindowFound) {
            if (recoveryEval?.justRecoveredGame == true) {
                crashTracker.reAnchorBaselineOnResume()
            }
            crashTracker.onScreenSnapshot(map, eventTimeMs)
        } else {
            CrashMonitorUpdate(
                newCrashMultipliers = emptyList(),
                status = crashTracker.status,
                monitoredCrashCount = crashTracker.monitoredCrashCount,
                latestCrashMultiplier = crashTracker.latestCrashMultiplier,
                summary = recoveryEval?.statusMessage ?: "Paused"
            )
        }

        if (crashUpdate.diagnosticEvent != null) {
            repository.log(LogCategory.DETECTION, "Crash History Re-anchored", crashUpdate.diagnosticEvent)
        }

        // Only append newly confirmed live crashes (no bulk-importing pre-existing ribbon history)
        val wasRunningBeforeCrash = _state.value.isRunning
        val lastNewIdx = crashUpdate.newCrashMultipliers.lastIndex
        crashUpdate.newCrashMultipliers.forEachIndexed { idx, crashMult ->
            val orderIndex = liveMultiplierSequenceCounter
            liveRecordedMultipliers.add(0, crashMult)
            liveMultiplierSequenceCounter++
            while (liveRecordedMultipliers.size > 50) {
                liveRecordedMultipliers.removeAt(liveRecordedMultipliers.size - 1)
            }
            val (adapter, resolvedCrashGameId, resolvedCrashGameTitle) = resolveAdapterAndIdentity(
                map = map,
                updateLockIfGameWindow = effectiveGameValid
            )
            val sampledHex = map.ribbonChipColors.getOrNull(idx)
            val (colorHex, colorCat, isPixelVerified) = adapter.detectMultiplierColor(
                pixelSampleHex = sampledHex,
                multiplier = crashMult,
                lowThreshold = config.lowThreshold,
                bigThreshold = config.bigThreshold
            )
            val ts = maxOf(nowMs + idx, lastPersistedCrashTsMs + 1L)
            lastPersistedCrashTsMs = ts
            val dedupKey = CrashRecord.buildDedupKey(
                gameId = resolvedCrashGameId,
                roundIdentifier = null,
                crashTimestamp = ts,
                multiplier = crashMult,
                sequenceIndex = idx
            )
            sessionObservedCrashKeys.add(dedupKey)
            liveCrashSamples.add(
                0,
                LiveCrashSample(
                    orderIndex = orderIndex,
                    multiplier = crashMult,
                    timestampMs = ts,
                    gameId = resolvedCrashGameId,
                    detectedColorHex = colorHex,
                    colorCategory = colorCat,
                    isPixelColorVerified = isPixelVerified,
                    roundId = "M-$orderIndex",
                    dedupKey = dedupKey
                )
            )
            while (liveCrashSamples.size > 50) {
                liveCrashSamples.removeAt(liveCrashSamples.size - 1)
            }
            repository.insertConfirmedCrashIfAbsent(
                crashRecord = CrashRecord(
                    gameId = resolvedCrashGameId,
                    gameName = resolvedCrashGameTitle,
                    multiplier = crashMult,
                    detectedColorHex = colorHex,
                    colorCategory = colorCat,
                    isPixelColorVerified = isPixelVerified,
                    crashTimestamp = ts,
                    hourStartTimestamp = CalendarHourUtils.hourStartFor(ts),
                    sourcePackage = map.packageName,
                    dedupKey = dedupKey
                ),
                multiplierRecord = MultiplierRecord(
                    gameId = resolvedCrashGameId,
                    multiplier = crashMult,
                    crashTimestamp = ts,
                    observationTimestampMs = ts,
                    platform = map.siteUrl.ifBlank { resolvedCrashGameTitle },
                    dedupKey = dedupKey,
                    sequenceIndex = idx
                )
            )
            recordCurrentCrashAndSettle(
                crashMult = crashMult,
                siteUrl = map.siteUrl,
                config = config,
                latestMap = map,
                recordTimestampMs = System.currentTimeMillis(),
                settleBet = idx == lastNewIdx
            )
        }

        // If the active bet was already cashed out (mid-flight or post-round without crash chip),
        // settle verified win immediately or release the BET hand lock while keeping payout verification pending.
        if (effectiveGameValid && map.gameWindowFound) {
            val currentActiveAfterCrash = activeBet?.takeIf { betMatchesScreenGame(it, currentScreenGameId) }
            if (currentActiveAfterCrash != null &&
                isBetAlreadyCashedOut(currentActiveAfterCrash, map) &&
                map.cashOutButton == null &&
                map.cancelButton == null
            ) {
                val settledNow = settleWithoutCrashRead(
                    bet = currentActiveAfterCrash,
                    config = config,
                    latestMap = map
                )
                if (currentActiveAfterCrash.roundEpochId > 0L) {
                    lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, currentActiveAfterCrash.roundEpochId)
                }
                if (settledNow) {
                    removePendingBet(currentActiveAfterCrash.roundSignature)
                } else {
                    upsertPendingBet(
                        currentActiveAfterCrash.copy(
                            createdAtMs = eventTimeMs,
                            awaitingDelayedCrashRead = false,
                            canClaimScreenBanner = true
                        )
                    )
                }
                val roundEndedNow = effectiveGameValid &&
                    !hasFlightOrCashOutIndicators(map) && (
                        (map.phase == GamePhase.CRASHED) ||
                            crashUpdate.newCrashMultipliers.isNotEmpty() ||
                            crashUpdate.roundCrashConfirmed
                        )
                armPostCashOutRoundLock(
                    roundSignature = currentActiveAfterCrash.roundSignature,
                    roundEpochId = currentActiveAfterCrash.roundEpochId,
                    roundEndedNow = roundEndedNow,
                    isBettingOpenNow = (map.phase == GamePhase.BETTING_OPEN && !hasFlightOrCashOutIndicators(map))
                )
                releaseBetLock()
                persistSnapshotAfterChange(config, map, eventTimeMs)
            }
        }

        // Run PatternDetectionEngine for alert notifications, occurrence records, and clock schedule tracking;
        // single authoritative bet/progress decision flows exclusively through StrategyEvaluator.evaluateUnified().
        repository.refreshDayBounds(nowMs)
        val customStrategies = repository.getCustomStrategies()
            .sortedWith(compareBy<com.example.data.model.CustomPatternStrategy>({ it.sortOrder }, { it.id }))
        val allCrashRecords = if (customStrategies.isNotEmpty()) repository.getCrashRecords() else emptyList()
        var updatedCustomStrategies = customStrategies
        val timeMatchedSignatures = mutableMapOf<Long, String>()
        if (customStrategies.isNotEmpty()) {
            try {
                val activeGameId = currentScreenGameId
                val stratById = customStrategies.associateBy { it.id }
                val crashBatch = if (allCrashRecords.isNotEmpty()) {
                    patternDetectionEngine.evaluateStrategiesOnCrashRecords(
                        strategies = customStrategies,
                        crashRecords = allCrashRecords,
                        lowThreshold = config.lowThreshold,
                        bigThreshold = config.bigThreshold,
                        nowMs = nowMs,
                        activeGameId = activeGameId
                    )
                } else {
                    CrashPatternEvaluationBatch(customStrategies, emptyList(), emptyList())
                }
                val timeBatch = patternDetectionEngine.evaluateTimeSchedulesTick(
                    strategies = crashBatch.updatedStrategies,
                    crashRecords = allCrashRecords,
                    bigThreshold = config.bigThreshold,
                    nowMs = nowMs,
                    activeGameId = activeGameId
                )

                updatedCustomStrategies = timeBatch.updatedStrategies
                    .sortedWith(compareBy<com.example.data.model.CustomPatternStrategy>({ it.sortOrder }, { it.id }))
                updatedCustomStrategies.forEach { upd ->
                    val orig = stratById[upd.id]
                    if (orig == null || orig != upd) {
                        repository.updateCustomStrategy(upd)
                    }
                    val sig = upd.lastTriggeredOccurrenceKey.orEmpty()
                    if (upd.isEnabled && upd.currentlyReached && sig.startsWith("specTime_") && upd.lastNotifiedAtMs >= engineStartedAtMs) {
                        timeMatchedSignatures[upd.id] = sig
                    }
                }
                val allOccs = crashBatch.newOccurrences + timeBatch.newOccurrences
                if (allOccs.isNotEmpty()) {
                    repository.recordPatternOccurrences(allOccs)
                }
                val allEvents = (crashBatch.events + timeBatch.events)
                    .sortedWith(compareBy({ it.strategy.sortOrder }, { it.strategy.id }, { it.timestampMs }))
                if (allEvents.isNotEmpty()) {
                    val notifSettings = repository.getNotificationSettings()
                    allEvents.forEach { ev ->
                        strategyNotificationManager?.dispatchPatternAlert(ev, notifSettings, nowMs)
                        if (ev.notificationType == StrategyNotificationType.STRATEGY_REACHED &&
                            ev.strategy.isEnabled &&
                            ev.occurrenceKey.startsWith("specTime_")
                        ) {
                            timeMatchedSignatures[ev.strategy.id] = ev.occurrenceKey
                        }
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (err: Throwable) {
                exitAlarmContext?.let { ctx ->
                    com.example.diagnostics.AppDiagnostics.recordNonFatalCrash(ctx, "AutomationEngine.patternDetection", err)
                }
                repository.log(
                    LogCategory.ERROR,
                    "Pattern recognition pass failed",
                    err.message ?: err.javaClass.simpleName
                )
            }
        }
        lastTimeMatchedSignatures.clear()
        lastTimeMatchedSignatures.putAll(timeMatchedSignatures)

        val flightOrCashOutPresent = hasFlightOrCashOutIndicators(map)
        val betBtnLowerForPhase = map.betButton?.primaryText()?.trim()?.lowercase().orEmpty()
        val betBtnCleanForPhase = map.betButton == null ||
            (!betBtnLowerForPhase.contains("cancel") && !betBtnLowerForPhase.contains("cash"))
        val hasActivePostCashOutBannerResidue = !postCashOutRoundEndedConfirmed &&
            (map.cashedOutMultiplier != null || map.winBannerAmount != null)
        val isCleanUnambiguousOpen = effectiveGameValid &&
            map.gameWindowFound &&
            map.phase == GamePhase.BETTING_OPEN &&
            !flightOrCashOutPresent &&
            betBtnCleanForPhase

        var unlockedFromPostCashOutTransition = false
        if (postCashOutFlightActive) {
            val confirmedCrashEnded = effectiveGameValid && map.gameWindowFound && !flightOrCashOutPresent && (
                map.phase == GamePhase.CRASHED ||
                    crashUpdate.newCrashMultipliers.isNotEmpty() ||
                    crashUpdate.roundCrashConfirmed
                )
            val idleOpenTargetPresent = map.betButton?.isEnabled == true ||
                (map.betButton == null && activeTargetBounds() != null)
            if (confirmedCrashEnded) {
                postCashOutFlightActive = false
                postCashOutRoundEndedConfirmed = true
                postCashOutConsecutiveCleanOpenScans = 0
                if (isCleanUnambiguousOpen) {
                    postCashOutRoundEndedAwaitingOpen = false
                    unlockedFromPostCashOutTransition = true
                    lastCashedOutRoundSignature = null
                } else {
                    postCashOutRoundEndedAwaitingOpen = true
                }
            } else if (isCleanUnambiguousOpen && idleOpenTargetPresent) {
                // Bet button is live and unambiguous with no cancel/cashout/live multiplier: unlock immediately (no multi-scan wait).
                postCashOutFlightActive = false
                postCashOutRoundEndedConfirmed = true
                postCashOutRoundEndedAwaitingOpen = false
                postCashOutConsecutiveCleanOpenScans = 0
                unlockedFromPostCashOutTransition = true
                lastCashedOutRoundSignature = null
            } else if (isCleanUnambiguousOpen && activeBet == null) {
                postCashOutConsecutiveCleanOpenScans++
                if (postCashOutConsecutiveCleanOpenScans >= 2) {
                    postCashOutFlightActive = false
                    postCashOutRoundEndedConfirmed = true
                    postCashOutRoundEndedAwaitingOpen = false
                    postCashOutConsecutiveCleanOpenScans = 0
                    unlockedFromPostCashOutTransition = true
                    lastCashedOutRoundSignature = null
                }
            } else {
                postCashOutConsecutiveCleanOpenScans = 0
            }
        } else if (postCashOutRoundEndedAwaitingOpen) {
            if (isCleanUnambiguousOpen) {
                postCashOutRoundEndedAwaitingOpen = false
                postCashOutConsecutiveCleanOpenScans = 0
                unlockedFromPostCashOutTransition = true
                lastCashedOutRoundSignature = null
            }
        }

        // Release stale bet/round locks whenever live UI or phase confirms no bet is active
        val roundSettledViaCrashInOpenPhase = effectiveGameValid &&
            isCleanUnambiguousOpen &&
            activeBet == null &&
            (crashUpdate.newCrashMultipliers.isNotEmpty() || crashUpdate.roundCrashConfirmed)
        val transitionedToNewBettingRound = effectiveGameValid &&
            isCleanUnambiguousOpen &&
            (previousPhase == GamePhase.IN_FLIGHT ||
                previousPhase == GamePhase.CRASHED ||
                pendingEpochAdvanceOnCleanOpen ||
                roundSettledViaCrashInOpenPhase ||
                unlockedFromPostCashOutTransition)
        var recoveredRoundEnded = false
        if (!(recoveryEval?.suppressStaleBetClear ?: false)) {
            val hadActiveBeforeClear = activeBet != null
            val movedToPending = clearStaleBetLockIfNeeded(
                map = map,
                nowMs = nowMs,
                forceRecoveredCheck = recoveryEval?.justRecoveredGame == true,
                pendingTimestampMs = eventTimeMs
            )
            recoveredRoundEnded = movedToPending && recoveryEval?.justRecoveredGame == true && hadActiveBeforeClear
            if (movedToPending) {
                persistSnapshotAfterChange(config, map, eventTimeMs)
            }
            if (recoveryEval?.justRecoveredGame == true && pendingSettlementBets.isNotEmpty()) {
                val snapList = pendingSettlementBets.toList()
                var anyRecoveredSettled = false
                for (recoveredPending in snapList) {
                    val preCheckOutcome = resolveVerifiedOutcome(
                        bet = recoveredPending,
                        crashMult = 0.0,
                        latestMap = map,
                        crashKnown = false,
                        timedAutoCashOutEnabled = recoveredPending.timedAutoCashOutEnabledAtBet ?: config.timedAutoCashOutEnabled,
                        gameAutoCashOutEnabled = config.gameAutoCashOutEnabled
                    )
                    if (preCheckOutcome.won != null) {
                        if (settleWithoutCrashRead(recoveredPending, config, map)) {
                            if (recoveredPending.roundEpochId > 0L) {
                                lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, recoveredPending.roundEpochId)
                            }
                            removePendingBet(recoveredPending.roundSignature)
                            anyRecoveredSettled = true
                        }
                    }
                }
                if (anyRecoveredSettled) {
                    persistSnapshotAfterChange(config, map, eventTimeMs)
                }
            }
        }
        if (clearStaleBetActionLocksIfTimedOut(eventTimeMs)) {
            repository.log(
                LogCategory.DETECTION,
                "Cleared stale bet action lock during screen scan",
                "eventTimeMs=$eventTimeMs timeoutMs=$BET_ACTION_LOCK_TIMEOUT_MS"
            )
        }
        clearGhostBetLockIfIdle(map, eventTimeMs, isManualTap = false)
        reconcileTimedCashOutForMap(
            map = map,
            config = config,
            recoveryEval = recoveryEval,
            crashUpdate = crashUpdate
        )

        val blockPrematureEpochAdvance = postCashOutFlightActive || postCashOutRoundEndedAwaitingOpen
        val sawFlightOrCrashThisScan = effectiveGameValid && (
            map.phase == GamePhase.IN_FLIGHT ||
                map.phase == GamePhase.CRASHED ||
                crashUpdate.newCrashMultipliers.isNotEmpty() ||
                crashUpdate.roundCrashConfirmed
            )
        if (roundEpochCounter == 0L && effectiveGameValid) {
            roundEpochCounter = 1L
            pendingEpochAdvanceOnCleanOpen = false
        } else if (!blockPrematureEpochAdvance && effectiveGameValid && isCleanUnambiguousOpen &&
            (roundEpochCounter <= lastCompletedRoundEpochId ||
                pendingEpochAdvanceOnCleanOpen ||
                transitionedToNewBettingRound ||
                recoveredRoundEnded ||
                unlockedFromPostCashOutTransition)
        ) {
            roundEpochCounter = maxOf(roundEpochCounter + 1L, lastCompletedRoundEpochId + 1L)
            pendingEpochAdvanceOnCleanOpen = false
        } else if (sawFlightOrCrashThisScan || recoveredRoundEnded || unlockedFromPostCashOutTransition) {
            pendingEpochAdvanceOnCleanOpen = true
        }
        if (activeBet == null &&
            !isBetActionPending &&
            !isBetExecutionQueuedOrRunning &&
            betPriorityRequests.get() == 0 &&
            pendingSettlementBets.none { it.isTapUncertain && it.roundEpochId >= roundEpochCounter }
        ) {
            val curLifecycle = _state.value.betLifecycleState
            if (curLifecycle != BetLifecycleState.WAITING_FOR_SIGNAL) {
                transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
            }
        }

        if (effectiveGameValid) {
            if (!postCashOutFlightActive || map.phase != GamePhase.BETTING_OPEN) {
                previousPhase = map.phase
            }
            if (map.phase != GamePhase.IN_FLIGHT) {
                lastNonFlightLiveMultiplier = map.liveMultiplier
            }
        }

        val scanStartElapsedMs = executionClockMs()
        val (_, resolvedSessionTitle) = resolveSessionGameIdentity(map, updateLockIfGameWindow = false)
        val rawUnifiedEval = StrategyEvaluator.evaluateUnified(
            config = config,
            rules = rules,
            customStrategies = updatedCustomStrategies,
            liveSamplesNewestFirst = liveCrashSamples.toList(),
            consumedSignatures = consumedPatternSignatures,
            sessionGameId = currentScreenGameId,
            sessionGameTitle = resolvedSessionTitle,
            nowMs = nowMs,
            timeMatchedSignatures = timeMatchedSignatures,
            continuousRecoveryOwnerName = if (activeContinuousRecoveryOwner != null) {
                activeContinuousRecoveryName ?: activeContinuousRecoveryOwner?.displayName
            } else null
        )
        if (crashUpdate.newCrashMultipliers.isNotEmpty() &&
            effectiveGameValid &&
            map.gameWindowFound &&
            config.bettingMode == BettingMode.USE_STRATEGY_RULES &&
            rawUnifiedEval.allProgress.isNotEmpty() &&
            consumedPatternSignatures.isNotEmpty()
        ) {
            val activeSignaturesNow = rawUnifiedEval.allProgress
                .filter { it.isMatched && it.triggerSignature.isNotBlank() }
                .map { it.triggerSignature }
                .toSet() + timeMatchedSignatures.values.filter { it.isNotBlank() }
            if (consumedPatternSignatures.retainAll(activeSignaturesNow)) {
                repository.replaceConsumedTriggerSignatures(consumedPatternSignatures)
                repository.log(
                    LogCategory.STRATEGY,
                    "Cleared expired consumed signature(s) after pattern change",
                    "remaining=${consumedPatternSignatures.size}"
                )
            }
        }
        val effectiveDecision = if (
            rawUnifiedEval.decision.shouldBet &&
            config.continuousRecoveryPinkAbove10x &&
            config.bettingMode == BettingMode.USE_STRATEGY_RULES &&
            config.afterLoss != AfterLossMode.KEEP &&
            activeContinuousRecoveryOwner != null
        ) {
            rawUnifiedEval.decision.copy(isContinuousRecovery = true)
        } else {
            rawUnifiedEval.decision
        }
        val evalResult = rawUnifiedEval.copy(decision = effectiveDecision)
        val decision = evalResult.decision
        val signalQualifiedAtElapsedMs = if (decision.shouldBet) executionClockMs() else 0L
        val signalWinningCustom = if (decision.shouldBet) evalResult.winningCustomStrategy else null
        val signalSourceType = when {
            config.bettingMode == BettingMode.BET_EVERY_ROUND -> StrategySignalSourceType.BET_EVERY_ROUND
            signalWinningCustom != null -> {
                if (signalWinningCustom.strategyGroup == com.example.data.model.StrategyGroup.TIME_INTERVAL ||
                    signalWinningCustom.strategyMode == com.example.data.model.StrategyMode.STRATEGY_B_BIG_INTERVALS
                ) {
                    StrategySignalSourceType.CUSTOM_TIME_WAIT
                } else {
                    StrategySignalSourceType.CUSTOM_MULTIPLIER_PATTERN
                }
            }
            decision.isContinuousRecovery -> StrategySignalSourceType.CONTINUOUS_RECOVERY
            else -> StrategySignalSourceType.LEGACY_RULE
        }
        val currentRoundKey = computeRoundKey(map)
        val sequenceSummary = liveRecordedMultipliers.take(8)
            .joinToString(", ") { "${StakeCalculator.formatStake(it)}x" }
            .ifBlank { "none" }
        val signalOwnership = if (decision.shouldBet) {
            val stratName = decision.triggeredRuleName?.takeIf { it.isNotBlank() }
                ?: evalResult.primaryProgress.ruleName.takeIf { it.isNotBlank() }
                ?: signalSourceType.name
            val stratId = when {
                signalWinningCustom != null -> "custom:${signalWinningCustom.id}"
                decision.strategyDbId != null -> "strategy:${decision.strategyDbId}"
                else -> "${signalSourceType.name}:$stratName"
            }
            StrategySignalOwnership(
                gameId = currentScreenGameId,
                sessionGeneration = preparationSessionGeneration.get(),
                roundKey = currentRoundKey,
                roundEpochId = roundEpochCounter,
                strategyIdentity = stratId,
                strategyName = stratName,
                sourceType = signalSourceType,
                signalCreatedAtMs = nowMs,
                triggerSignature = evalResult.primaryProgress.triggerSignature,
                triggerConditions = decision.reason,
                sequenceSummary = sequenceSummary,
                strategyDbId = decision.strategyDbId ?: signalWinningCustom?.id,
                canonicalStrategyId = decision.canonicalStrategyId
            )
        } else {
            null
        }

        // Dispatch pattern alerts: High Signal (time to bet alarm) or Pre-Signal (approaching warning)
        patternAlertManager?.processPatternProgress(
            progress = evalResult.primaryProgress,
            gameSite = map.siteUrl.ifBlank { map.gameName }
        )

        // Pattern signatures are ONLY consumed after a confirmed accepted bet (never in IN_FLIGHT or on uncertain taps).
        val calibratedTarget = calibratedBetBounds ?: calibratedHandBounds
        val calibratedCashOutTarget = activeCashOutTargetBounds()
        val betButtonReady = isCleanUnambiguousOpen &&
            (map.betButton?.isEnabled == true || calibratedTarget != null)
        val currentRoundUnsettledLock = hasConfirmedPendingBetForRound(currentRoundKey, map)
        val handState = when {
            activeBet != null || map.cancelButton != null || currentRoundUnsettledLock -> FloatingHandState.LOCKED
            postCashOutFlightActive || postCashOutRoundEndedAwaitingOpen -> FloatingHandState.LOCKED
            betButtonReady && (decision.shouldBet || !_state.value.isRunning) -> FloatingHandState.READY
            else -> FloatingHandState.WAITING
        }
        val handStatusText = when {
            postCashOutFlightActive -> "Cashed out · In flight"
            postCashOutRoundEndedAwaitingOpen -> "Round ended · Wait open"
            handState == FloatingHandState.LOCKED -> "Locked"
            handState == FloatingHandState.READY -> if (evalResult.primaryProgress.isMatched) "Pattern Ready" else if (calibratedTarget != null) "Target Ready" else "Ready to Bet"
            else -> "Waiting"
        }

        val activeBetRef = activeBet
        if (!isCashOutActionPending && (
                (activeBetRef == null && map.phase == GamePhase.BETTING_OPEN) ||
                    (activeBetRef != null && !isSignatureCashedOut(activeBetRef.roundSignature))
                )
        ) {
            lastRoundCashOutStageOverride = null
        }
        val alreadyCashedOut = (activeBetRef != null || map.phase != GamePhase.BETTING_OPEN) && (
            (map.cashOutButton == null && map.cancelButton == null &&
                (map.cashedOutMultiplier != null || map.winBannerAmount != null)) ||
                activeBetRef?.observedCashOutMultiplier != null ||
                activeBetRef?.observedWinAmount != null ||
                (activeBetRef != null && isSignatureCashedOut(activeBetRef.roundSignature))
            )
        val cashOutHandStage = computeCashOutHandStage(
            activeBet = activeBetRef,
            map = map,
            alreadyCashedOut = alreadyCashedOut
        )
        val cashOutOverlapsBet = calibratedCashOutTarget != null &&
            map.betButton?.bounds?.overlaps(calibratedCashOutTarget) == true
        val cashOutReady = map.gameWindowFound &&
            !alreadyCashedOut &&
            cashOutHandStage != CashOutHandStage.CASHOUT_EXECUTED &&
            (map.cashOutButton?.isEnabled == true ||
                (map.phase == GamePhase.IN_FLIGHT && calibratedCashOutTarget != null && !cashOutOverlapsBet))
        val cashOutHandState = when {
            isCashOutActionPending -> FloatingHandState.LOCKED
            cashOutHandStage == CashOutHandStage.CASHOUT_EXECUTED -> FloatingHandState.LOCKED
            cashOutReady -> FloatingHandState.READY
            else -> FloatingHandState.WAITING
        }
        val cashOutHandStatusText = if (!config.timedAutoCashOutEnabled) {
            "Off"
        } else {
            when (cashOutHandStage) {
                CashOutHandStage.WAITING_FOR_CONFIRMED_BET -> if (calibratedCashOutTarget != null) "Waiting for bet" else "Waiting"
                CashOutHandStage.WAITING_FOR_ACTIVE_FLIGHT -> "Bet placed · Wait flight"
                CashOutHandStage.WAITING_FOR_MOVING_MULTIPLIER -> "Wait moving mult"
                CashOutHandStage.COUNTDOWN_RUNNING -> "Countdown ${formatTimedSeconds(config.timedAutoCashOutSeconds)}s"
                CashOutHandStage.RETRY_PENDING -> "Retrying Cash Out"
                CashOutHandStage.CASHOUT_EXECUTED -> if (isCashOutActionPending) "Cashing Out" else "Cash Out executed"
                CashOutHandStage.ROUND_ENDED_OR_CANCELLED -> "Round ended / cancelled"
            }
        }

        val monitorLabel = when (crashUpdate.status) {
            CrashMonitorStatus.IDLE -> if (_state.value.isRunning) "Scanning" else "Idle"
            CrashMonitorStatus.BASELINE_CAPTURED -> "Baseline set (${crashUpdate.monitoredCrashCount} new)"
            CrashMonitorStatus.TRACKING_LIVE -> "Live (${crashUpdate.monitoredCrashCount} crashes)"
        }

        var (authoritativeStake, authoritativeLosses, authoritativeDeficit) =
            resolveSyncedProgressionForScreenMap(config, currentlyRunning)
        if (effectiveGameValid && map.gameWindowFound) {
            evaluateLiveBalanceAndRecalculateIfEligible(
                map = map,
                config = config,
                hasActiveRecovery = authoritativeLosses > 0 ||
                    authoritativeDeficit > 0.01 ||
                    activeContinuousRecoveryOwner != null
            )
            val refreshed = resolveSyncedProgressionForScreenMap(config, currentlyRunning)
            authoritativeStake = refreshed.first
            authoritativeLosses = refreshed.second
            authoritativeDeficit = refreshed.third
        }

        val liveFieldStakeVal = map.stakeField?.primaryText()?.let { AccessibilityController.parseNumericValue(it) }
        val liveFieldMatchesAuth = liveFieldStakeVal != null &&
            kotlin.math.abs(liveFieldStakeVal - authoritativeStake) <= config.stakeTolerance
        val preparedStakeValidNow = map.stakeField?.let { sf ->
            driver?.validatePreparedStake(
                expectedValue = authoritativeStake,
                tolerance = config.stakeTolerance,
                expectedProgressionVersion = authoritativeProgressionVersion,
                expectedGameId = currentScreenGameId,
                expectedPackageName = map.packageName,
                expectedSessionGeneration = preparationSessionGeneration.get(),
                liveField = sf
            )?.valid == true
        } == true
        val computedRoundTransitionStage = when {
            activeBet != null || isBetActionPending || isBetExecutionQueuedOrRunning || map.cancelButton != null || currentRoundUnsettledLock ->
                RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT
            postCashOutFlightActive ->
                RoundTransitionStage.CASHED_OUT_PLANE_IN_FLIGHT
            postCashOutRoundEndedAwaitingOpen || (map.gameWindowFound && map.phase == GamePhase.CRASHED && !flightOrCashOutPresent) ->
                RoundTransitionStage.ROUND_ENDED_AWAITING_BETTING_OPEN
            isCleanUnambiguousOpen ->
                if (preparedStakeValidNow || (liveFieldMatchesAuth && driver?.hasImeWindow() != true)) {
                    RoundTransitionStage.BETTING_OPEN_STAKE_VERIFIED
                } else {
                    RoundTransitionStage.BETTING_OPEN_STAKE_UNVERIFIED
                }
            else -> RoundTransitionStage.IDLE
        }

        // Session-generation-bound game entry / exit tracking (Invariants C4, C5, C7):
        // Every lobby/loading/departure -> game transition or game switch bumps session generation,
        // cancels stale ACO jobs, and invalidates prior READY/session-fallback state before evaluating.
        var resetAcoForNewEntry = false
        if (!map.gameWindowFound || !effectiveGameValid) {
            if (lastObservedGameWindowFound) {
                lastObservedGameWindowFound = false
                lastObservedGameIdentity = null
                advanceSessionGenerationAndResetAco(
                    reason = if (!effectiveGameValid) {
                        "Wrong game or departed — Auto Cash Out verification cleared"
                    } else {
                        "Game screen not visible / departed"
                    },
                    clearScreenContext = true,
                    nextStatus = AutoCashOutConfigStatus.NOT_DETECTED
                )
            }
        } else {
            val isNewGameEntry = !lastObservedGameWindowFound ||
                (lastObservedGameIdentity != null && !lastObservedGameIdentity.equals(currentScreenGameId, ignoreCase = true)) ||
                recoveryEval?.justRecoveredGame == true
            if (isNewGameEntry) {
                resetAcoForNewEntry = true
                lastObservedGameWindowFound = true
                lastObservedGameIdentity = currentScreenGameId
                advanceSessionGenerationAndResetAco(
                    reason = if (recoveryEval?.justRecoveredGame == true) {
                        "Game reconnected — re-verifying Auto Cash Out"
                    } else {
                        "Game entry detected — verifying Auto Cash Out"
                    },
                    clearScreenContext = false,
                    nextStatus = AutoCashOutConfigStatus.SCAN_REQUIRED
                )
            }
            if (!_state.value.isRunning &&
                !isStarting &&
                !sessionIntentionallyStopped &&
                !repository.isAppExited() &&
                !repository.isStoppedInvalidBalanceOrStake() &&
                activeSessionSnapshot?.wasAutomationRunning == true &&
                activeSessionSnapshot?.sessionActive == true
            ) {
                repository.log(LogCategory.DETECTION, "Game returned successfully — auto-resuming engine session")
                start(fromReconnect = true)
            }
        }
        val currentSessionGenForScan = preparationSessionGeneration.get()
        val acoOutcome = autoCashOutManager.evaluateLiveScan(
            config = config,
            scan = map,
            preferredBounds = calibratedTarget ?: map.betButton?.bounds,
            nowMs = eventTimeMs,
            calibratedRois = repository.getAllNormalizedRois(),
            overlayBounds = overlayBoundsProvider(),
            autoTabSwitchEnabled = repository.isAutoTabSwitchEnabled(),
            currentOrientation = currentOrientationProvider(),
            sessionGeneration = currentSessionGenForScan
        )
        val acoSnap = acoOutcome.snapshot
        acoOutcome.notice?.let { notice ->
            scope.launch {
                dispatchAutoCashOutNotice(notice, acoSnap.gameId.ifBlank { null }, eventTimeMs)
            }
        }

        _state.update {
            val (_, resolvedDisplayTitle) = resolveSessionGameIdentity(map, updateLockIfGameWindow = false)
            val lockedTitle = lockedSessionGameTitle
            val snapSnapshot = activeSessionSnapshot
            val displayGameName = if (!map.gameWindowFound && !lockedTitle.isNullOrBlank()) {
                lockedTitle
            } else if (!map.gameWindowFound && !snapSnapshot?.gameTitle.isNullOrBlank()) {
                snapSnapshot?.gameTitle ?: resolvedDisplayTitle
            } else {
                resolvedDisplayTitle
            }
            val displaySiteUrl = if (!map.gameWindowFound && !snapSnapshot?.siteName.isNullOrBlank()) {
                snapSnapshot?.siteName ?: map.siteUrl
            } else {
                map.siteUrl
            }
            val nextRecoveryState = recoveryEval?.recoveryState ?: it.recoveryState
            val nextRecoveryMsg = recoveryEval?.statusMessage
            val nextStatusLine = when {
                !it.isRunning && (it.statusLine.startsWith("Stopped:") || it.statusLine.startsWith("Stopped (Safety):")) -> it.statusLine
                wasRunningBeforeCrash && !it.isRunning && it.statusLine.startsWith("Stopped:") -> it.statusLine
                !nextRecoveryMsg.isNullOrBlank() -> nextRecoveryMsg
                else -> buildStatusLine(map, decision, crashUpdate, config, acoSnap, evalResult.primaryProgress)
            }
            val validLiveBalance = validBalanceObservation(map.balance)
            val balanceIsFresh = validLiveBalance != null &&
                (map.timestampMs <= 0L || lastObservedBalanceTimestampMs <= 0L || map.timestampMs >= lastObservedBalanceTimestampMs)
            if (balanceIsFresh && map.timestampMs > 0L) {
                lastObservedBalanceTimestampMs = map.timestampMs
            }
            it.copy(
                gameName = displayGameName,
                siteUrl = displaySiteUrl,
                balance = if (balanceIsFresh) validLiveBalance else it.balance,
                currency = map.currency,
                currentStake = authoritativeStake,
                effectiveBaseStake = resolveEffectiveBaseStake(config),
                consecutiveLosses = authoritativeLosses,
                recoveryDeficit = authoritativeDeficit,
                afterLossMode = config.afterLoss,
                targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
                phase = map.phase,
                liveMultiplier = map.liveMultiplier,
                latestCrashMultiplier = crashUpdate.latestCrashMultiplier ?: it.latestCrashMultiplier,
                monitoredCrashCount = crashUpdate.monitoredCrashCount,
                monitorStatusLabel = when {
                    it.isSafetyStopped -> "Safety Stopped"
                    it.isPausedReconnecting && !it.isRunning -> "Reconnecting"
                    !it.isRunning && (it.monitorStatusLabel == "Paused" || it.monitorStatusLabel == "Exited" || it.monitorStatusLabel == "Error") -> it.monitorStatusLabel
                    else -> monitorLabel
                },
                isHeartbeatActive = if (it.isRunning) {
                    if (isTestCoroutineScope()) true else (scheduler?.isHeartbeatActive == true)
                } else {
                    false
                },
                handState = handState,
                handStatusText = handStatusText,
                cashOutTargetDetected = calibratedCashOutTarget != null,
                cashOutHandState = cashOutHandState,
                cashOutHandStatusText = cashOutHandStatusText,
                cashOutHandStage = cashOutHandStage,
                lastRoundId = if (crashUpdate.newCrashMultipliers.isNotEmpty()) {
                    "R-$roundCounter"
                } else {
                    it.lastRoundId
                },
                recordedMultipliers = liveRecordedMultipliers.toList(),
                patternProgress = evalResult.primaryProgress,
                patternSignalStage = evalResult.primaryProgress.signalStage,
                isPatternMatched = evalResult.primaryProgress.isMatched && !evalResult.primaryProgress.isConsumed,
                activeStrategyName = evalResult.primaryProgress.ruleName,
                recoveryState = nextRecoveryState,
                recoveryStatusMessage = nextRecoveryMsg,
                timedAutoCashOutEnabled = config.timedAutoCashOutEnabled,
                timedAutoCashOutSeconds = config.timedAutoCashOutSeconds,
                continuousRecoveryEnabled = config.continuousRecoveryPinkAbove10x,
                isContinuousRecoveryActive = activeContinuousRecoveryOwner != null,
                continuousRecoveryStrategyId = activeContinuousRecoveryOwner,
                continuousRecoveryStrategyName = activeContinuousRecoveryName,
                roundTransitionStage = computedRoundTransitionStage,
                gameAutoCashOutEnabled = config.gameAutoCashOutEnabled,
                gameAutoCashOutState = acoSnap.detectedState,
                gameAutoCashOutTarget = acoSnap.verifiedTarget ?: map.autoCashOutTarget,
                gameAutoCashOutStatus = acoSnap.status,
                gameAutoCashOutVerifiedTarget = if (acoSnap.status == AutoCashOutConfigStatus.READY) acoSnap.verifiedTarget else null,
                gameAutoCashOutVerifiedReady = acoSnap.status == AutoCashOutConfigStatus.READY &&
                    acoSnap.detectedState == SwitchState.ON &&
                    AutoCashOutEnforcer.targetsMatch(acoSnap.verifiedTarget, config.gameAutoCashOutTarget) &&
                    acoSnap.sessionGeneration == currentSessionGenForScan,
                gameAutoCashOutRequestedTarget = acoSnap.requestedTarget,
                gameAutoCashOutMessage = acoSnap.lastResultMessage,
                gameAutoCashOutWarning = acoSnap.warningMessage,
                gameAutoCashOutSource = acoSnap.evidenceSource,
                gameAutoCashOutConfidence = acoSnap.confidence,
                gameAutoCashOutSessionGeneration = acoSnap.sessionGeneration,
                lastScanAtMs = System.currentTimeMillis(),
                statusLine = nextStatusLine
            )
        }

        val justRecoveredWithAco = recoveryEval?.justRecoveredGame == true && config.gameAutoCashOutEnabled
        val acoStillReadyAfterEntry = _state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY ||
            autoCashOutManager.currentSnapshot()?.status == AutoCashOutConfigStatus.READY
        val needAcoInvalidation = when {
            justRecoveredWithAco && acoStillReadyAfterEntry -> true
            resetAcoForNewEntry -> false
            else -> (!map.gameWindowFound || !effectiveGameValid) && acoStillReadyAfterEntry
        }
        if (needAcoInvalidation) {
            if (justRecoveredWithAco) {
                lastAutoCashOutConfigAttemptMs = 0L
            }
            autoCashOutManager.invalidate(
                reason = when {
                    recoveryEval?.justRecoveredGame == true -> "Game reconnected — re-verifying Auto Cash Out"
                    !effectiveGameValid -> "Wrong game or departed — Auto Cash Out verification cleared"
                    else -> "Game screen not visible / departed"
                },
                clearSessionFallback = true
            )
            _state.update {
                it.copy(
                    gameAutoCashOutStatus = if (recoveryEval?.justRecoveredGame == true) {
                        AutoCashOutConfigStatus.SCAN_REQUIRED
                    } else {
                        AutoCashOutConfigStatus.NOT_DETECTED
                    },
                    gameAutoCashOutVerifiedTarget = null,
                    gameAutoCashOutVerifiedReady = false
                )
            }
        }

        if (map.gameWindowFound && config.gameAutoCashOutEnabled) {
            consecutiveMonitorGameAbsentScans = 0
            // Single idempotent owner: restart the persistent monitor whenever the game is visible again
            // (game returned, service reconnected, session returned, or app resumed).
            ensureAcoMonitorRunning()
            val acoVerifiedNow = acoSnap.status == AutoCashOutConfigStatus.READY &&
                AutoCashOutEnforcer.targetsMatch(acoSnap.verifiedTarget, config.gameAutoCashOutTarget) &&
                acoSnap.detectedState == SwitchState.ON &&
                acoSnap.sessionGeneration == currentSessionGenForScan &&
                recoveryEval?.justRecoveredGame != true
            if (currentlyRunning && effectiveGameValid) {
                scheduler?.setMode(ScanMode.LIVE)
            }
            if (acoVerifiedNow) {
                scheduler?.setMode(ScanMode.LIVE)
                val staleAcoJob = autoCashOutConfigJob
                if (staleAcoJob?.isActive == true) {
                    staleAcoJob.cancel()
                    autoCashOutConfigJob = null
                }
                if (acoPriorityRequested.compareAndSet(true, false)) {
                    repository.log(LogCategory.STAKE, "ACO_VERIFY_RESULT", "ACO verified READY (${acoSnap.verifiedTarget}x); releasing priority to normal betting")
                }
            } else {
                if (!currentlyRunning) {
                    scheduler?.setMode(ScanMode.SETUP)
                }
                acoPriorityRequested.set(true)
            }
        } else if (!config.gameAutoCashOutEnabled) {
            scheduler?.setMode(ScanMode.LIVE)
            acoPriorityRequested.set(false)
            stopAcoMonitor("Game Auto Cash Out disabled in settings")
        } else if (!map.gameWindowFound && !map.treeEmpty) {
            consecutiveMonitorGameAbsentScans++
            // Keep monitoring ownership even with no game on screen; only configuration is paused.
            ensureAcoMonitorRunning()
            suspendAcoMonitorForMissingGame(consecutiveMonitorGameAbsentScans)
        }

        if (currentlyRunning && !sessionIntentionallyStopped && map.gameWindowFound && effectiveGameValid) {
            persistSnapshotAfterChange(config, map, eventTimeMs)
        }

        val roundKey = currentRoundKey
        onObservedRoundKeyChanged(roundKey)
        if (map.phase == GamePhase.IN_FLIGHT || map.phase == GamePhase.CRASHED ||
            (lastBetTapRoundKey != null && lastBetTapRoundKey != roundKey)
        ) {
            lastBetTapRoundKey = null
            lastBetTapAtEventMs = 0L
        }
        val betButtonLower = map.betButton?.primaryText()?.trim()?.lowercase().orEmpty()
        val betButtonLooksClean = map.betButton == null ||
            (!betButtonLower.contains("cancel") && !betButtonLower.contains("cash"))
        val wasReconnectingSync = reconnectingSyncPending
        if (effectiveGameValid && map.gameWindowFound && reconnectingSyncPending) {
            reconnectingSyncPending = false
        }
        val allowByRecovery = !(recoveryEval?.blockAutoBet ?: false) &&
            !((recoveryEval?.justRecoveredGame ?: false) && map.phase != GamePhase.BETTING_OPEN) &&
            !wasReconnectingSync
        val delayedCrashPending = pendingSettlementBets.lastOrNull { pending ->
            val hasCashOutOrWinEvidence = pending.observedCashOutMultiplier != null ||
                pending.observedWinAmount != null ||
                isBetAlreadyCashedOut(pending, map)
            val needsDelayedHold = pending.awaitingDelayedCrashRead ||
                hasCashOutOrWinEvidence ||
                pending.roundEpochId >= (roundEpochCounter - 1L)
            val holdWindowMs = if (hasCashOutOrWinEvidence) 4_000L else 2_000L
            !pending.isTapUncertain &&
                pending.roundSignature !in settledBetSignatures &&
                pending.roundSignature !in outcomeAppliedSignatures &&
                needsDelayedHold &&
                betMatchesScreenGame(pending, currentScreenGameId) &&
                pending.createdAtMs > 0L &&
                (eventTimeMs - pending.createdAtMs) in 0L until holdWindowMs
        }
        val awaitingConfirmedDelayedCrash = delayedCrashPending != null
        if (!awaitingConfirmedDelayedCrash) {
            lastDelayedCrashRescanKey = null
            val currentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            if (delayedCrashRescanJob != null && delayedCrashRescanJob !== currentJob) {
                delayedCrashRescanJob?.cancel()
            }
            delayedCrashRescanJob = null
        }
        sweepExpiredBetAttempts(eventTimeMs)
        // Evict stale already-settled/outcome-applied records before evaluating unresolved-bet gate.
        val prunedSettledCount = pruneSettledPendingBets()
        if (prunedSettledCount > 0) {
            repository.log(
                LogCategory.DETECTION,
                "Pruned $prunedSettledCount already-settled pending bet record(s)",
                "round=$roundKey game=$currentScreenGameId"
            )
        }
        // Auto-bet gated on running state, recovery readiness, distinct open round, no active/pending bet for THIS round,
        // brief delayed-crash hold (<2s) for just-finished confirmed bets so losses double before the next bet, and pattern matched.
        // Unresolved pending settlements from earlier rounds never block betting in a new eligible round.
        if (clearStaleBetActionLocksIfTimedOut(eventTimeMs)) {
            repository.log(
                LogCategory.DETECTION,
                "Cleared stale bet action lock during screen scan",
                "eventTimeMs=$eventTimeMs timeoutMs=$BET_ACTION_LOCK_TIMEOUT_MS"
            )
        }
        val hasConfirmedPendingPreCheck = hasConfirmedPendingBetForRound(roundKey, map)
        val hasRealRunningPreCheck = activeBet != null ||
            map.cancelButton != null ||
            map.cashOutButton != null ||
            hasConfirmedPendingPreCheck
        val cleanIdleNoRealBetNow = effectiveGameValid &&
            map.gameWindowFound &&
            map.phase == GamePhase.BETTING_OPEN &&
            !flightOrCashOutPresent &&
            betButtonLooksClean &&
            !hasRealRunningPreCheck &&
            !isBetActionPending &&
            !isBetExecutionQueuedOrRunning
        if (cleanIdleNoRealBetNow) {
            if (consecutiveCleanOpenIdleRoundKey == roundKey) {
                consecutiveCleanOpenIdleScans++
            } else {
                consecutiveCleanOpenIdleRoundKey = roundKey
                consecutiveCleanOpenIdleScans = 1
            }
        } else {
            consecutiveCleanOpenIdleRoundKey = ""
            consecutiveCleanOpenIdleScans = 0
        }
        val forceClearCleanOpen = cleanIdleNoRealBetNow && consecutiveCleanOpenIdleScans >= 2
        if (forceClearCleanOpen) {
            postCashOutFlightActive = false
            postCashOutRoundEndedConfirmed = false
            postCashOutRoundEndedAwaitingOpen = false
            postCashOutConsecutiveCleanOpenScans = 0
            lastCashedOutRoundSignature = null
        }
        clearGhostBetLockIfIdle(
            map = map,
            nowMs = eventTimeMs,
            isManualTap = false,
            forceCleanOpenOverride = forceClearCleanOpen
        )
        val hasConfirmedPendingCurrentRound = hasConfirmedPendingBetForRound(roundKey, map)
        val hasRealRunningBetOnScreen = activeBet != null ||
            map.cancelButton != null ||
            map.cashOutButton != null ||
            hasConfirmedPendingCurrentRound
        if (!hasRealRunningBetOnScreen &&
            map.phase == GamePhase.BETTING_OPEN &&
            !flightOrCashOutPresent &&
            betButtonLooksClean &&
            !isBetActionPending &&
            !isBetExecutionQueuedOrRunning
        ) {
            val tapAgeMs = elapsedSinceTimestamp(lastBetTapAtEventMs, eventTimeMs)
            val lockAgeMs = elapsedSinceTimestamp(lockedAtMs, eventTimeMs)
            if (lockedRoundKey == roundKey && (forceClearCleanOpen || lockedAtMs <= 0L || lockAgeMs >= 800L)) {
                lockedRoundKey = null
                lockedAtMs = 0L
            }
            if (lastBetTapRoundKey == roundKey && (forceClearCleanOpen || lastBetTapAtEventMs <= 0L || tapAgeMs >= 800L)) {
                lastBetTapRoundKey = null
                lastBetTapAtEventMs = 0L
                roundBetAcceptedSignatures.remove(roundKey)
            }
        }
        if (!decision.shouldBet &&
            allowAutoBet &&
            currentlyRunning &&
            effectiveGameValid &&
            map.gameWindowFound &&
            map.phase == GamePhase.BETTING_OPEN &&
            !hasRealRunningBetOnScreen &&
            !isBetActionPending &&
            !isBetExecutionQueuedOrRunning
        ) {
            val blockedRules = evalResult.allProgress.filter {
                (it.isMatched && it.isConsumed) ||
                    it.statusText.startsWith("Cooldown:", ignoreCase = true)
            }
            if (blockedRules.isNotEmpty()) {
                val primaryBlocked = blockedRules.first()
                val skipKey = "$roundKey|${primaryBlocked.ruleName}|${primaryBlocked.triggerSignature}|${primaryBlocked.statusText}"
                val logNowMs = System.currentTimeMillis()
                if (skipKey != lastConsumedOrCooldownLogKey || (logNowMs - lastConsumedOrCooldownLogAtMs) >= 1_500L) {
                    lastConsumedOrCooldownLogKey = skipKey
                    lastConsumedOrCooldownLogAtMs = logNowMs
                    val reasonDesc = if (primaryBlocked.isConsumed) {
                        "already consumed (${primaryBlocked.triggerSignature}) — ${primaryBlocked.statusText}"
                    } else {
                        primaryBlocked.statusText
                    }
                    repository.log(
                        LogCategory.SKIP,
                        "Signal skipped (${primaryBlocked.ruleName})",
                        "round=$roundKey reason=$reasonDesc"
                    )
                }
            }
        }
        val isStalePreBetScan = (lastBetSequenceStartEventTimeMs > 0L && eventTimeMs < lastBetSequenceStartEventTimeMs) ||
            (lastBetTapAtEventMs > 0L && eventTimeMs < lastBetTapAtEventMs)
        val alreadyTappedInRound = lastBetTapRoundKey == roundKey && map.phase == GamePhase.BETTING_OPEN
        val hasPendingForCurrentRound = hasConfirmedPendingCurrentRound
        val acoReadyForCurrentSession = !config.gameAutoCashOutEnabled || (
            acoOutcome.isReadyToBet &&
                acoSnap.status == AutoCashOutConfigStatus.READY &&
                acoSnap.sessionGeneration == currentSessionGenForScan &&
                acoSnap.detectedState == SwitchState.ON &&
                AutoCashOutEnforcer.targetsMatch(acoSnap.verifiedTarget, config.gameAutoCashOutTarget)
            )
        val cleanOpenIdleBet = isCleanUnambiguousOpen &&
            (map.betButton?.isEnabled == true || calibratedTarget != null)
        if (cleanOpenIdleBet) {
            postCashOutFlightActive = false
            postCashOutRoundEndedAwaitingOpen = false
            postCashOutConsecutiveCleanOpenScans = 0
            lastCashedOutRoundSignature = null
            if (!hasRealRunningBetOnScreen &&
                !isBetActionPending &&
                !isBetExecutionQueuedOrRunning &&
                lockedRoundKey == null &&
                lastBetTapRoundKey != roundKey
            ) {
                val curLc = _state.value.betLifecycleState
                if (curLc != BetLifecycleState.WAITING_FOR_SIGNAL) {
                    transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                }
            }
        }
        val enteredBettingOpen = map.phase == GamePhase.BETTING_OPEN && previousPhase != GamePhase.BETTING_OPEN
        val hasNewCrashForBurst = crashUpdate.newCrashMultipliers.isNotEmpty() || crashUpdate.roundCrashConfirmed
        val signalBurstActive = currentlyRunning &&
            effectiveGameValid &&
            !hasRealRunningBetOnScreen &&
            (
                hasNewCrashForBurst ||
                    decision.shouldBet ||
                    evalResult.primaryProgress.signalStage == PatternSignalStage.HIGH_SIGNAL ||
                    enteredBettingOpen
                )
        scheduler?.setBurstMode(signalBurstActive)
        val hardBlocked = hasHardBetBlock(
            map = map,
            config = config,
            roundKey = roundKey,
            checkAco = false,
            acoReady = acoReadyForCurrentSession
        )
        if (decision.shouldBet && map.phase == GamePhase.BETTING_OPEN && !hardBlocked) {
            val currentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            if (delayedCrashRescanJob != null && delayedCrashRescanJob !== currentJob) {
                delayedCrashRescanJob?.cancel()
            }
            delayedCrashRescanJob = null
            lastDelayedCrashRescanKey = null
            if (transientDomRescanJob != null && transientDomRescanJob !== currentJob) {
                transientDomRescanJob?.cancel()
            }
            transientDomRescanJob = null
            lastTransientDomRescanKey = null
        }
        val canAutoBet = allowAutoBet &&
            effectiveGameValid &&
            !hardBlocked &&
            allowByRecovery &&
            !isStalePreBetScan &&
            !alreadyTappedInRound &&
            roundKey !in roundBetAcceptedSignatures &&
            (cleanOpenIdleBet || (roundKey != lastCashedOutRoundSignature && !postCashOutFlightActive && !postCashOutRoundEndedAwaitingOpen)) &&
            !flightOrCashOutPresent &&
            _state.value.isRunning &&
            !_state.value.recoveryState.isInRecoveryFlow &&
            _state.value.betLifecycleState == BetLifecycleState.WAITING_FOR_SIGNAL &&
            map.phase == GamePhase.BETTING_OPEN &&
            lockedRoundKey != roundKey &&
            decision.shouldBet

        if (decision.shouldBet && !canAutoBet && allowAutoBet && _state.value.isRunning) {
            val rejectReasons = buildList {
                if (!effectiveGameValid) add("gameIdentityUnverified")
                if (!allowByRecovery) add("recoveryGate")
                if (_state.value.recoveryState.isInRecoveryFlow) add("recoveryFlow=${_state.value.recoveryState}")
                if (isStalePreBetScan) add("stalePreBetScan")
                if (alreadyTappedInRound) add("alreadyTappedInRound")
                if (roundKey in roundBetAcceptedSignatures) add("roundAccepted")
                if (roundKey == lastCashedOutRoundSignature) add("cashedOutRound")
                if (postCashOutFlightActive) add("postCashOutFlightActive")
                if (postCashOutRoundEndedAwaitingOpen) add("postCashOutAwaitingOpen")
                if (flightOrCashOutPresent) add("flightOrCashOutPresent")
                if (!betButtonLooksClean) add("betButtonNotClean")
                if (_state.value.betLifecycleState != BetLifecycleState.WAITING_FOR_SIGNAL) {
                    add("lifecycle=${_state.value.betLifecycleState}")
                }
                if (map.phase != GamePhase.BETTING_OPEN) add("phase=${map.phase}")
                if (map.cancelButton != null) add("cancelButtonVisible")
                if (activeBet != null) add("activeBet")
                if (hasPendingForCurrentRound) add("pendingBetCurrentRound")
                if (isBetActionPending) add("betActionPending")
                if (isBetExecutionQueuedOrRunning) add("betExecutionQueuedOrRunning")
                if (lockedRoundKey == roundKey) add("lockedRoundKey")
            }
            val rejectKey = "$roundKey|${rejectReasons.joinToString(",")}"
            val logNowMs = System.currentTimeMillis()
            if (rejectKey != lastCanAutoBetRejectLogKey || (logNowMs - lastCanAutoBetRejectLogAtMs) >= 1_000L) {
                lastCanAutoBetRejectLogKey = rejectKey
                lastCanAutoBetRejectLogAtMs = logNowMs
                repository.log(
                    LogCategory.DETECTION,
                    "Qualified signal blocked by gate(s)",
                    "round=$roundKey strategy=${decision.triggeredRuleName} reasons=${rejectReasons.joinToString(", ")}"
                )
            }
        }

        if ((recoveryEval?.recoveryState == GameRecoveryState.GAME_MISSING ||
                recoveryEval?.recoveryState == GameRecoveryState.REOPENING_GAME ||
                recoveryEval?.recoveryState == GameRecoveryState.VERIFYING_GAME) &&
            currentlyRunning &&
            !sessionIntentionallyStopped &&
            (!isBetActionPending || !map.gameWindowFound) &&
            (!isBetExecutionQueuedOrRunning || !map.gameWindowFound)
        ) {
            val snapForReconnect = activeSessionSnapshot
            if (snapForReconnect != null) {
                PostScanAction.ReconnectGame(
                    snapshot = snapForReconnect,
                    map = map,
                    eventTimeMs = eventTimeMs
                )
            } else {
                PostScanAction.None
            }
        } else if (canAutoBet && (map.betButton != null || calibratedTarget != null) && (map.stakeField != null || calibratedTarget != null)) {
            val scanSafetyError = validateBalanceAndStakeSafety(
                config = config,
                proposedStake = authoritativeStake,
                liveBalance = map.balance,
                checkBalance = map.gameWindowFound
            )
            if (scanSafetyError != null) {
                PostScanAction.FailClosedSafetyStop(scanSafetyError)
            } else {
                lastTransientDomRescanKey = null
                val currentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                if (transientDomRescanJob != null && transientDomRescanJob !== currentJob) {
                    transientDomRescanJob?.cancel()
                }
                transientDomRescanJob = null
                val currentGenForBet = preparationSessionGeneration.get()
                val syncedSignalOwnership = signalOwnership?.copy(sessionGeneration = currentGenForBet)
                if (syncedSignalOwnership != null) {
                    repository.log(
                        LogCategory.STRATEGY,
                        "Qualified bet signal: ${syncedSignalOwnership.strategyName}",
                        "sourceType=${syncedSignalOwnership.sourceType.name}; game=${syncedSignalOwnership.gameId}; round=${syncedSignalOwnership.roundKey}; conditions=${syncedSignalOwnership.triggerConditions}; seq=${syncedSignalOwnership.sequenceSummary}"
                    )
                }
                val detectedAtMs = scanStartElapsedMs
                val qualifiedAtMs = signalQualifiedAtElapsedMs.takeIf { it > 0L } ?: executionClockMs()
                isBetExecutionQueuedOrRunning = true
                betExecutionQueuedSinceMs = System.currentTimeMillis()
                transitionBetLifecycle(BetLifecycleState.SIGNAL_CONFIRMED)
                val requestedAtMs = requestBetExecutionPriority(
                    expectedGameId = currentScreenGameId,
                    expectedStake = authoritativeStake,
                    expectedProgressionVersion = authoritativeProgressionVersion
                )
                PostScanAction.ExecuteAutoBet(
                    map = map,
                    preferredBetBounds = calibratedTarget ?: map.betButton?.bounds,
                    customDecisionOverride = null,
                    customProgressOverride = null,
                    signalDetectedAtMs = detectedAtMs,
                    signalQualifiedAtMs = qualifiedAtMs,
                    executionRequestedAtMs = requestedAtMs,
                    evaluatedConfig = config,
                    evaluatedRules = rules,
                    evaluatedCustomStrategies = updatedCustomStrategies,
                    evaluatedDecision = decision,
                    evaluatedProgress = evalResult.primaryProgress,
                    evaluatedRoundKey = roundKey,
                    evaluatedGameId = currentScreenGameId,
                    evaluatedRoundEpoch = roundEpochCounter,
                    evaluatedSessionGeneration = currentGenForBet,
                    evaluatedScanSequence = scheduler?.totalScansExecuted ?: 0,
                    evaluatedSignalOwnership = syncedSignalOwnership
                )
            }
        } else if (awaitingConfirmedDelayedCrash &&
            !decision.shouldBet &&
            allowAutoBet &&
            _state.value.isRunning &&
            map.phase == GamePhase.BETTING_OPEN &&
            !isBetActionPending &&
            !isBetExecutionQueuedOrRunning &&
            !isTestCoroutineScope()
        ) {
            val rescanKey = delayedCrashPending.roundSignature
            if (lastDelayedCrashRescanKey != rescanKey || delayedCrashRescanJob?.isActive != true) {
                lastDelayedCrashRescanKey = rescanKey
                delayedCrashRescanJob?.cancel()
                delayedCrashRescanJob = scope.launch {
                    repeat(30) {
                        kotlinx.coroutines.delay(130L)
                        if (!_state.value.isRunning ||
                            activeBet != null ||
                            isBetActionPending ||
                            isBetExecutionQueuedOrRunning ||
                            lastDelayedCrashRescanKey != rescanKey
                        ) {
                            return@launch
                        }
                        val delayedScan = scheduler?.runScan(
                            ScanReason.CONTEXT_CHANGE_S5,
                            calibratedTarget ?: map.betButton?.bounds,
                            activeCashOutScanBounds()
                        )
                        if (delayedScan != null) {
                            processScreenMap(delayedScan, allowAutoBet = true)
                        }
                        if (lastDelayedCrashRescanKey != rescanKey) {
                            return@launch
                        }
                    }
                }
            }
            PostScanAction.None
        } else if (canAutoBet &&
            (map.stakeField == null || (map.betButton == null && calibratedTarget == null)) &&
            !isTestCoroutineScope()
        ) {
            val missingDomKey = "$roundKey|missingDom|${map.betButton != null}|${map.stakeField != null}|${calibratedTarget != null}"
            val logNowMs = System.currentTimeMillis()
            if (missingDomKey != lastCanAutoBetRejectLogKey || (logNowMs - lastCanAutoBetRejectLogAtMs) >= 1_000L) {
                lastCanAutoBetRejectLogKey = missingDomKey
                lastCanAutoBetRejectLogAtMs = logNowMs
                repository.log(
                    LogCategory.SKIP,
                    "Qualified signal waiting for game controls",
                    "round=$roundKey strategy=${decision.triggeredRuleName} betBtn=${map.betButton != null} stakeField=${map.stakeField != null} calibrated=${calibratedTarget != null}"
                )
            }
            if (lastTransientDomRescanKey != roundKey || transientDomRescanJob?.isActive != true) {
                lastTransientDomRescanKey = roundKey
                transientDomRescanJob?.cancel()
                transientDomRescanJob = scope.launch {
                    repeat(3) {
                        kotlinx.coroutines.delay(60L)
                        if (!_state.value.isRunning ||
                            activeBet != null ||
                            isBetActionPending ||
                            isBetExecutionQueuedOrRunning ||
                            lastTransientDomRescanKey != roundKey
                        ) {
                            return@launch
                        }
                        val retryMap = scheduler?.runScan(
                            reason = ScanReason.PRE_BET_S2,
                            preferredBetPanelBounds = calibratedTarget ?: map.betButton?.bounds,
                            preferredCashOutPanelBounds = activeCashOutScanBounds(),
                            skipOcr = false,
                            bypassOcrThrottle = true
                        )
                        if (retryMap != null && retryMap.phase == GamePhase.BETTING_OPEN) {
                            processScreenMap(retryMap, allowAutoBet = true)
                        }
                    }
                }
            }
            PostScanAction.None
        } else if (allowAutoBet &&
            allowByRecovery &&
            effectiveGameValid &&
            !isBetActionPending &&
            !isBetExecutionQueuedOrRunning &&
            betPriorityRequests.get() == 0
        ) {
            PostScanAction.RunBackgroundPreEdit(
                map = map,
                config = config,
                currentScreenGameId = currentScreenGameId,
                betButtonLooksClean = betButtonLooksClean,
                calibratedTarget = calibratedTarget,
                nowMs = nowMs,
                expectedStake = authoritativeStake,
                expectedProgressionVersion = authoritativeProgressionVersion
            )
        } else {
            PostScanAction.None
        }
        } // end scanMutex.withLock

        dispatchPostScanAction(map, postAction)
    }

    private fun onObservedRoundKeyChanged(roundKey: String) {
        if (roundKey != lastObservedRoundKey) {
            lastObservedRoundKey = roundKey
            synchronized(timedStateLock) {
                timedCashOutInvalidatedSignatures.clear()
            }
        }
    }

    private suspend fun dispatchPostScanAction(map: ScreenMap, postAction: PostScanAction) {
        when (postAction) {
            is PostScanAction.FailClosedSafetyStop -> {
                triggerFailClosedSafetyStop(postAction.reason)
            }
            is PostScanAction.ReconnectGame -> {
                cancelActivePreEdit()
                val cancelledAcoJob = autoCashOutConfigJob
                cancelledAcoJob?.cancel()
                autoCashOutConfigJob = null
                scheduleGameReconnection(
                    snapshot = postAction.snapshot,
                    map = postAction.map,
                    eventTimeMs = postAction.eventTimeMs,
                    awaitBeforeLock = cancelledAcoJob
                )
            }
            is PostScanAction.ExecuteAutoBet -> {
                executeBetForMap(
                    map = postAction.map,
                    manualOverrideDecision = null,
                    isManualTrigger = false,
                    preferredBetBounds = postAction.preferredBetBounds,
                    customDecisionOverride = postAction.customDecisionOverride,
                    customProgressOverride = postAction.customProgressOverride,
                    signalDetectedAtMs = postAction.signalDetectedAtMs,
                    signalQualifiedAtMs = postAction.signalQualifiedAtMs,
                    executionRequestedAtMs = postAction.executionRequestedAtMs,
                    priorityAlreadyRequested = true,
                    evaluatedConfig = postAction.evaluatedConfig,
                    evaluatedRules = postAction.evaluatedRules,
                    evaluatedCustomStrategies = postAction.evaluatedCustomStrategies,
                    evaluatedDecision = postAction.evaluatedDecision,
                    evaluatedProgress = postAction.evaluatedProgress,
                    evaluatedRoundKey = postAction.evaluatedRoundKey,
                    evaluatedGameId = postAction.evaluatedGameId,
                    evaluatedRoundEpoch = postAction.evaluatedRoundEpoch,
                    evaluatedSessionGeneration = postAction.evaluatedSessionGeneration,
                    evaluatedScanSequence = postAction.evaluatedScanSequence,
                    evaluatedSignalOwnership = postAction.evaluatedSignalOwnership
                )
            }
            is PostScanAction.RunBackgroundPreEdit -> {
                schedulePreEditStake(postAction)
                if (postAction.config.gameAutoCashOutEnabled && postAction.map.gameWindowFound &&
                    !sessionIntentionallyStopped && !repository.isAppExited()
                ) {
                    ensureAcoMonitorRunning()
                }
                if (_state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY) {
                    maybeScheduleProactiveAutoCashOutConfig(postAction.map, postAction.config, postAction.calibratedTarget)
                }
            }
            PostScanAction.None -> {
                val gameAbsent = !map.gameWindowFound ||
                    _state.value.recoveryState == GameRecoveryState.GAME_MISSING ||
                    _state.value.recoveryState == GameRecoveryState.REOPENING_GAME
                if (gameAbsent) {
                    cancelActivePreEdit()
                    autoCashOutConfigJob?.cancel()
                    autoCashOutConfigJob = null
                    // ACO ownership survives a missing game; only its configuration attempts pause.
                    if (_state.value.gameAutoCashOutEnabled && !sessionIntentionallyStopped && !repository.isAppExited()) {
                        ensureAcoMonitorRunning()
                    }
                } else {
                    if (_state.value.gameAutoCashOutEnabled && map.gameWindowFound &&
                        !sessionIntentionallyStopped && !repository.isAppExited()
                    ) {
                        ensureAcoMonitorRunning()
                    }
                    if (_state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY &&
                        !(map.phase == GamePhase.BETTING_OPEN && _state.value.betLifecycleState != BetLifecycleState.WAITING_FOR_SIGNAL)
                    ) {
                        val bypassThrottleForAco = _state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.SCAN_REQUIRED ||
                            _state.value.recoveryState == GameRecoveryState.RECOVERY_PENDING ||
                            _state.value.recoveryState == GameRecoveryState.VERIFYING_GAME
                        maybeScheduleProactiveAutoCashOutConfig(
                            map = map,
                            knownConfig = null,
                            preferredBounds = activeTargetBounds() ?: map.betButton?.bounds,
                            ignoreThrottle = bypassThrottleForAco
                        )
                    }
                }
            }
        }
    }

    /**
     * Exactly one authoritative ACO monitoring owner per engine session.
     *
     * The owner is persistent: a temporarily missing game only *suspends* configuration attempts,
     * it never terminates the monitor, so ACO resumes on its own when the game returns, the
     * accessibility service reconnects, the session returns, or the app resumes. There is no
     * retry/attempt ceiling. The monitor is only stopped when ACO is disabled, the user
     * explicitly stops/exits the session, or accessibility is genuinely unavailable.
     */
    private fun ensureAcoMonitorRunning() {
        if (isTestCoroutineScope()) return
        if (sessionIntentionallyStopped || repository.isAppExited()) return
        if (driver == null || scheduler == null) return
        if (acoMonitorJob?.isActive == true) return
        acoMonitorSessionGeneration = preparationSessionGeneration.get()
        acoMonitorOperationId = "aco-${acoMonitorSessionGeneration}-${System.currentTimeMillis()}"
        acoMonitorSuspended = false
        val operationId = acoMonitorOperationId
        acoMonitorJob = scope.launch {
            repository.log(
                LogCategory.STAKE,
                "ACO_MONITOR_STARTED",
                "op=$operationId gen=$acoMonitorSessionGeneration intervalMs=$ACO_MONITOR_INTERVAL_MS — persistent Auto Cash Out monitor"
            )
            try {
                while (kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.isActive == true &&
                    !sessionIntentionallyStopped &&
                    !repository.isAppExited() &&
                    driver != null &&
                    scheduler != null
                ) {
                    try {
                        runAcoMonitorIteration()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        repository.log(
                            LogCategory.ERROR,
                            "ACO monitor scan error (continuing)",
                            "op=$operationId ${e.message ?: e::class.java.simpleName}"
                        )
                    }
                    kotlinx.coroutines.delay(
                        if (acoMonitorSuspended) ACO_MONITOR_SUSPENDED_RETRY_MS else ACO_MONITOR_INTERVAL_MS
                    )
                }
            } finally {
                repository.log(
                    LogCategory.STAKE,
                    "ACO_MONITOR_STOPPED",
                    "op=$operationId reason=lifecycle_ended suspended=$acoMonitorSuspended gen=$acoMonitorSessionGeneration"
                )
            }
        }
    }

    private fun stopAcoMonitor(reason: String) {
        val job = acoMonitorJob
        acoMonitorJob = null
        consecutiveMonitorGameAbsentScans = 0
        val operationId = acoMonitorOperationId
        val wasSuspended = acoMonitorSuspended
        acoMonitorSuspended = false
        acoMonitorSuspendedSinceMs = 0L
        if (job?.isActive == true) {
            job.cancel()
            scope.launch {
                repository.log(
                    LogCategory.STAKE,
                    "ACO_MONITOR_STOPPED",
                    "op=$operationId reason=$reason suspended=$wasSuspended gen=$acoMonitorSessionGeneration"
                )
            }
        } else {
            scope.launch {
                repository.log(
                    LogCategory.STAKE,
                    "ACO_MONITOR_STOP_SKIPPED",
                    "op=$operationId reason=$reason (no active monitor job)"
                )
            }
        }
    }

    /**
     * Game temporarily absent: suspend ACO configuration attempts but keep the monitor alive so the
     * game's return is detected automatically. No retry/attempt ceiling is applied.
     */
    private suspend fun suspendAcoMonitorForMissingGame(absentScans: Int) {
        if (!acoMonitorSuspended) {
            acoMonitorSuspended = true
            acoMonitorSuspendedSinceMs = System.currentTimeMillis()
            autoCashOutManager.invalidate(
                "Game temporarily unavailable — Auto Cash Out setup suspended until the game returns",
                clearSessionFallback = true
            )
            _state.update {
                it.copy(
                    gameAutoCashOutStatus = AutoCashOutConfigStatus.SCAN_REQUIRED,
                    gameAutoCashOutVerifiedTarget = null,
                    gameAutoCashOutVerifiedReady = false,
                    gameAutoCashOutMessage = "Game not visible — waiting for the game to return before verifying Auto Cash Out",
                    gameAutoCashOutWarning = null
                )
            }
            repository.log(
                LogCategory.STAKE,
                "ACO_MONITOR_SUSPENDED",
                "op=$acoMonitorOperationId reason=game_absent absentScans=$absentScans retryMs=$ACO_MONITOR_SUSPENDED_RETRY_MS — monitor stays alive, configuration paused"
            )
        } else if (absentScans % 5 == 0) {
            repository.log(
                LogCategory.STAKE,
                "ACO_MONITOR_WAITING",
                "op=$acoMonitorOperationId reason=game_still_absent absentScans=$absentScans suspendedForMs=${System.currentTimeMillis() - acoMonitorSuspendedSinceMs} retryMs=$ACO_MONITOR_SUSPENDED_RETRY_MS"
            )
        }
    }

    suspend fun runAcoMonitorIterationForTest(): Boolean = runAcoMonitorIteration()

    /**
     * Test-only seam: runs one proactive stake pre-edit pass with the given scan and reports whether
     * the IME ended closed. Lets regression tests exercise the real pre-edit path deterministically,
     * including when no strategy pattern has qualified.
     */
    suspend fun runProactiveStakePreEditForTest(map: ScreenMap): Boolean {
        val cfg = repository.getConfig()
        maybePreEditStake(
            map = map,
            config = cfg,
            currentScreenGameId = lastActiveObservedGameId ?: map.gameName.ifBlank { "Aviator" },
            betButtonLooksClean = true,
            calibratedTarget = map.betButton?.bounds,
            nowMs = System.currentTimeMillis()
        )
        return driver?.hasImeWindow() != true
    }

    private suspend fun runAcoMonitorIteration(): Boolean {
        if (sessionIntentionallyStopped || repository.isAppExited()) return false
        val currentDriver = driver ?: return false
        val currentScheduler = scheduler ?: return false
        val liveCfg = repository.getConfig()
        if (!liveCfg.gameAutoCashOutEnabled) {
            acoPriorityRequested.set(false)
            stopAcoMonitor("Game Auto Cash Out disabled")
            return false
        }
        lastAcoMonitorScanAtMs = System.currentTimeMillis()
        val scanBounds = activeTargetBounds()
        val liveMap = currentScheduler.runScan(
            reason = ScanReason.PRE_BET_S2,
            preferredBetPanelBounds = scanBounds,
            bypassOcrThrottle = true
        )
        if (!liveMap.gameWindowFound && !liveMap.treeEmpty &&
            liveMap.autoTabButton == null && liveMap.autoCashOutSwitchTarget == null
        ) {
            consecutiveMonitorGameAbsentScans++
            // Suspend, never stop: the monitor must survive temporary absence and resume by itself.
            suspendAcoMonitorForMissingGame(consecutiveMonitorGameAbsentScans)
            return false
        }
        consecutiveMonitorGameAbsentScans = 0
        if (acoMonitorSuspended) {
            val suspendedForMs = (System.currentTimeMillis() - acoMonitorSuspendedSinceMs).coerceAtLeast(0L)
            acoMonitorSuspended = false
            repository.log(
                LogCategory.STAKE,
                "ACO_MONITOR_RESUMED",
                "op=$acoMonitorOperationId reason=game_visible game=${liveMap.gameName.ifBlank { liveMap.packageName }} " +
                    "suspendedForMs=$suspendedForMs — Auto Cash Out setup resumes automatically"
            )
        }
        val currentGen = preparationSessionGeneration.get()
        acoMonitorSessionGeneration = currentGen
        val check = autoCashOutManager.evaluateLiveScan(
            config = liveCfg,
            scan = liveMap,
            preferredBounds = scanBounds ?: liveMap.betButton?.bounds,
            nowMs = System.currentTimeMillis(),
            calibratedRois = repository.getAllNormalizedRois(),
            overlayBounds = overlayBoundsProvider(),
            autoTabSwitchEnabled = repository.isAutoTabSwitchEnabled(),
            currentOrientation = currentOrientationProvider(),
            sessionGeneration = currentGen
        )
        val snap = check.snapshot
        val targetOk = AutoCashOutEnforcer.targetsMatch(snap.verifiedTarget, liveCfg.gameAutoCashOutTarget)
        // READY is only ever reported from this fresh scan: switch ON + numeric target equal to the
        // requested target + current session generation. config.gameAutoCashOutEnabled alone is never proof.
        val verifiedReadyNow = snap.status == AutoCashOutConfigStatus.READY &&
            snap.detectedState == SwitchState.ON &&
            targetOk &&
            snap.sessionGeneration == currentGen
        _state.update {
            it.copy(
                gameAutoCashOutEnabled = true,
                gameAutoCashOutState = snap.detectedState,
                gameAutoCashOutTarget = snap.verifiedTarget ?: liveMap.autoCashOutTarget,
                gameAutoCashOutStatus = snap.status,
                gameAutoCashOutVerifiedTarget = if (verifiedReadyNow) snap.verifiedTarget else null,
                gameAutoCashOutVerifiedReady = verifiedReadyNow,
                gameAutoCashOutRequestedTarget = liveCfg.gameAutoCashOutTarget,
                gameAutoCashOutMessage = snap.lastResultMessage,
                gameAutoCashOutWarning = snap.warningMessage,
                gameAutoCashOutSource = snap.evidenceSource,
                gameAutoCashOutConfidence = snap.confidence,
                gameAutoCashOutSessionGeneration = snap.sessionGeneration
            )
        }
        if (verifiedReadyNow) {
            acoPriorityRequested.set(false)
            repository.log(
                LogCategory.STAKE,
                "ACO_MONITOR_SCAN",
                "op=$acoMonitorOperationId gen=$currentGen switch=ON requested=${liveCfg.gameAutoCashOutTarget}x " +
                    "actual=${snap.verifiedTarget}x status=READY source=${snap.evidenceSource} — fresh verification, no rewrite/toggle needed"
            )
            return true
        }
        // Switch OFF, target mismatch, missing target, or unverified -> claim ACO priority!
        acoPriorityRequested.set(true)
        repository.log(
            LogCategory.STAKE,
            "ACO_MONITOR_SCAN",
            "op=$acoMonitorOperationId gen=$currentGen switch=${snap.detectedState} " +
                "requested=${liveCfg.gameAutoCashOutTarget}x actual=${liveMap.autoCashOutTarget ?: "unreadable"} " +
                "verifiedTarget=${snap.verifiedTarget ?: "null"} status=${snap.status} reason=${snap.lastResultMessage} " +
                "nextRetryMs=$ACO_MONITOR_INTERVAL_MS"
        )
        if (isBetActionPending || isBetExecutionQueuedOrRunning || isCashOutActionPending) {
            repository.log(
                LogCategory.STAKE,
                "ACO_BLOCKER_DETECTED",
                "owner=$screenInteractionOwner betPending=$isBetActionPending betRunning=$isBetExecutionQueuedOrRunning cashOutPending=$isCashOutActionPending — retrying next tick"
            )
            return false
        }
        if (autoCashOutConfigJob?.isActive == true && activeAutoCashOutJobGeneration == currentGen) {
            return false
        }
        val setupAttempt = acoSetupAttemptCounter.incrementAndGet()
        repository.log(
            LogCategory.STAKE,
            "ACO_SETUP_ATTEMPT",
            "op=$acoMonitorOperationId attempt=$setupAttempt gen=$currentGen switch=${snap.detectedState} " +
                "requested=${liveCfg.gameAutoCashOutTarget}x actual=${liveMap.autoCashOutTarget ?: "unreadable"} " +
                "trigger=monitor"
        )
        val outcome = verifyAndConfigureAutoCashOutWithOutcome(
            knownConfig = liveCfg,
            preferredBounds = scanBounds ?: liveMap.betButton?.bounds,
            triggerPostReadyScan = false,
            initialMap = liveMap,
            yieldToBet = _state.value.isRunning,
            expectedSessionGeneration = currentGen
        )
        repository.log(
            LogCategory.STAKE,
            "ACO_SETUP_RESULT",
            "op=$acoMonitorOperationId attempt=$setupAttempt gen=$currentGen result=$outcome " +
                "switch=${_state.value.gameAutoCashOutState} requested=${liveCfg.gameAutoCashOutTarget}x " +
                "actual=${_state.value.gameAutoCashOutTarget ?: "unreadable"} verified=${_state.value.gameAutoCashOutVerifiedTarget ?: "null"} " +
                "verifiedReady=${_state.value.gameAutoCashOutVerifiedReady} status=${_state.value.gameAutoCashOutStatus}"
        )
        if (outcome == AcoConfigAttemptOutcome.READY) {
            acoPriorityRequested.set(false)
            resumeBettingAfterAcoReady(currentGen)
        }
        return outcome == AcoConfigAttemptOutcome.READY
    }

    private fun maybeScheduleProactiveAutoCashOutConfig(
        map: ScreenMap,
        knownConfig: StrategyConfig?,
        preferredBounds: RectBounds?,
        ignoreThrottle: Boolean = false
    ) {
        if (isTestCoroutineScope()) return
        if (sessionIntentionallyStopped || repository.isAppExited()) return
        // Do NOT skip ACO when isInRecoveryFlow or justRecoveredGame is true as long as game UI is visible.
        if (!map.gameWindowFound && !map.treeEmpty &&
            map.autoTabButton == null && map.autoCashOutSwitchTarget == null
        ) return
        if (knownConfig != null && !knownConfig.gameAutoCashOutEnabled) return
        if (map.gameWindowFound) {
            ensureAcoMonitorRunning()
        }
        if (map.hasImeWindow) return
        val jobSessionGen = preparationSessionGeneration.get()
        val requestedTarget = knownConfig?.gameAutoCashOutTarget ?: _state.value.gameAutoCashOutRequestedTarget
        val verifiedTarget = _state.value.gameAutoCashOutVerifiedTarget
        val verifiedGen = _state.value.gameAutoCashOutSessionGeneration
        val liveDrifted = (verifiedGen != jobSessionGen) ||
            (map.autoCashOutState != SwitchState.UNREADABLE && map.autoCashOutState != SwitchState.ON) ||
            (requestedTarget != null && map.autoCashOutTarget != null &&
                !AutoCashOutEnforcer.targetsMatch(map.autoCashOutTarget, requestedTarget)) ||
            (requestedTarget != null && !AutoCashOutEnforcer.targetsMatch(verifiedTarget, requestedTarget))
        val acoStatus = _state.value.gameAutoCashOutStatus
        if (acoStatus == AutoCashOutConfigStatus.READY && !liveDrifted) {
            acoPriorityRequested.set(false)
            return
        }
        acoPriorityRequested.set(true)
        if (liveDrifted && acoStatus == AutoCashOutConfigStatus.READY) {
            autoCashOutManager.invalidate("Auto Cash Out target or switch state drifted — re-verifying", clearSessionFallback = true)
            _state.update {
                it.copy(
                    gameAutoCashOutStatus = AutoCashOutConfigStatus.SCAN_REQUIRED,
                    gameAutoCashOutVerifiedTarget = null
                )
            }
        }
        if (autoCashOutConfigJob?.isActive == true && activeAutoCashOutJobGeneration == jobSessionGen) return
        if (autoCashOutConfigJob?.isActive == true && activeAutoCashOutJobGeneration != jobSessionGen) {
            autoCashOutConfigJob?.cancel()
            autoCashOutConfigJob = null
        }
        val nowMs = System.currentTimeMillis()
        if (!ignoreThrottle && nowMs - lastAutoCashOutConfigAttemptMs < 250L) return

        lastAutoCashOutConfigAttemptMs = nowMs
        activeAutoCashOutJobGeneration = jobSessionGen
        autoCashOutConfigJob = scope.launch {
            try {
                var attempt = 0
                while (kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.isActive == true &&
                    !sessionIntentionallyStopped &&
                    !repository.isAppExited() &&
                    preparationSessionGeneration.get() == jobSessionGen
                ) {
                    val liveCfg = repository.getConfig()
                    if (!liveCfg.gameAutoCashOutEnabled) {
                        scheduler?.setMode(ScanMode.LIVE)
                        acoPriorityRequested.set(false)
                        break
                    }
                    if (_state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                        _state.value.gameAutoCashOutSessionGeneration == jobSessionGen &&
                        AutoCashOutEnforcer.targetsMatch(_state.value.gameAutoCashOutVerifiedTarget, liveCfg.gameAutoCashOutTarget)
                    ) {
                        scheduler?.setMode(ScanMode.LIVE)
                        acoPriorityRequested.set(false)
                        break
                    }
                    if (isBetActionPending || isBetExecutionQueuedOrRunning || isCashOutActionPending) {
                        repository.log(
                            LogCategory.STAKE,
                            "ACO_BLOCKER_DETECTED",
                            "Waiting for active owner=$screenInteractionOwner (betPending=$isBetActionPending cashOutPending=$isCashOutActionPending)"
                        )
                        kotlinx.coroutines.delay(150L)
                        continue
                    }
                    scheduler?.setMode(if (_state.value.isRunning) ScanMode.LIVE else ScanMode.SETUP)
                    lastAutoCashOutConfigAttemptMs = System.currentTimeMillis()
                    val setupAttempt = acoSetupAttemptCounter.incrementAndGet()
                    repository.log(
                        LogCategory.STAKE,
                        "ACO_SETUP_ATTEMPT",
                        "op=$acoMonitorOperationId attempt=$setupAttempt gen=$jobSessionGen " +
                            "switch=${_state.value.gameAutoCashOutState} requested=${liveCfg.gameAutoCashOutTarget}x " +
                            "actual=${_state.value.gameAutoCashOutTarget ?: "unreadable"} trigger=proactive"
                    )
                    val outcome = verifyAndConfigureAutoCashOutWithOutcome(
                        knownConfig = liveCfg,
                        preferredBounds = preferredBounds ?: activeTargetBounds(),
                        triggerPostReadyScan = false,
                        initialMap = if (attempt == 0) map else null,
                        yieldToBet = _state.value.isRunning,
                        expectedSessionGeneration = jobSessionGen
                    )
                    if (preparationSessionGeneration.get() != jobSessionGen) break
                    if (outcome == AcoConfigAttemptOutcome.LOCK_CONTENDED) {
                        kotlinx.coroutines.delay(120L)
                        continue
                    }
                    attempt++
                    repository.log(
                        LogCategory.STAKE,
                        "ACO_SETUP_RESULT",
                        "op=$acoMonitorOperationId attempt=$setupAttempt gen=$jobSessionGen result=$outcome " +
                            "switch=${_state.value.gameAutoCashOutState} requested=${liveCfg.gameAutoCashOutTarget}x " +
                            "actual=${_state.value.gameAutoCashOutTarget ?: "unreadable"} " +
                            "verified=${_state.value.gameAutoCashOutVerifiedTarget ?: "null"} " +
                            "verifiedReady=${_state.value.gameAutoCashOutVerifiedReady} status=${_state.value.gameAutoCashOutStatus}"
                    )
                    if (outcome == AcoConfigAttemptOutcome.READY ||
                        (_state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                            _state.value.gameAutoCashOutSessionGeneration == jobSessionGen)
                    ) {
                        scheduler?.setMode(ScanMode.LIVE)
                        acoPriorityRequested.set(false)
                        repository.log(
                            LogCategory.STAKE,
                            "ACO_PRIORITY_COMPLETED",
                            "attempts=$attempt gen=$jobSessionGen target=${liveCfg.gameAutoCashOutTarget}x"
                        )
                        resumeBettingAfterAcoReady(jobSessionGen)
                        break
                    }
                    val retryDelayMs = when {
                        _state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.OVERLAY_OCCLUDED -> 350L
                        attempt <= 3 -> 200L
                        else -> 1_000L
                    }
                    repository.log(
                        LogCategory.STAKE,
                        "ACO retry scheduled",
                        "attempt=$attempt gen=$jobSessionGen status=${_state.value.gameAutoCashOutStatus} nextInMs=$retryDelayMs"
                    )
                    kotlinx.coroutines.delay(retryDelayMs)
                }
            } finally {
                if (activeAutoCashOutJobGeneration == jobSessionGen) {
                    activeAutoCashOutJobGeneration = 0L
                }
            }
        }
    }

    private suspend fun resumeBettingAfterAcoReady(expectedSessionGeneration: Long) {
        if (!_state.value.isRunning ||
            sessionIntentionallyStopped ||
            repository.isAppExited() ||
            preparationSessionGeneration.get() != expectedSessionGeneration ||
            isBetActionPending ||
            isBetExecutionQueuedOrRunning ||
            isCashOutActionPending
        ) {
            return
        }
        val currentScheduler = scheduler ?: return
        val freshMap = currentScheduler.runScan(
            reason = ScanReason.PRE_BET_S2,
            preferredBetPanelBounds = activeTargetBounds(),
            preferredCashOutPanelBounds = activeCashOutScanBounds(),
            skipOcr = true
        )
        if (freshMap.gameWindowFound) {
            processScreenMap(freshMap, allowAutoBet = true)
        }
    }

    private enum class AcoConfigAttemptOutcome {
        READY,
        LOCK_CONTENDED,
        FAILED
    }

    fun needsProactiveAutoCashOutScan(): Boolean = _state.value.let {
        it.gameAutoCashOutEnabled && !sessionIntentionallyStopped && !repository.isAppExited()
    }

    fun needsAutoCashOutOcr(): Boolean = _state.value.let {
        it.gameAutoCashOutEnabled && !sessionIntentionallyStopped && !repository.isAppExited() &&
            (it.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY ||
                (System.currentTimeMillis() - lastAcoMonitorScanAtMs) >= ACO_MONITOR_INTERVAL_MS)
    }

    /**
     * Independent Game Auto Cash Out controller entrypoint.
     * Configures and verifies the external game's Auto Cash Out switch and target multiplier
     * without touching betting or cashout hands or waiting for strategy signals.
     */
    suspend fun verifyAndConfigureAutoCashOutNow(
        knownConfig: StrategyConfig? = null,
        preferredBounds: RectBounds? = activeTargetBounds(),
        triggerPostReadyScan: Boolean = false,
        initialMap: ScreenMap? = null,
        yieldToBet: Boolean = false,
        expectedSessionGeneration: Long = preparationSessionGeneration.get()
    ): Boolean = verifyAndConfigureAutoCashOutWithOutcome(
        knownConfig = knownConfig,
        preferredBounds = preferredBounds,
        triggerPostReadyScan = triggerPostReadyScan,
        initialMap = initialMap,
        yieldToBet = yieldToBet,
        expectedSessionGeneration = expectedSessionGeneration
    ) == AcoConfigAttemptOutcome.READY

    private suspend fun verifyAndConfigureAutoCashOutWithOutcome(
        knownConfig: StrategyConfig? = null,
        preferredBounds: RectBounds? = activeTargetBounds(),
        triggerPostReadyScan: Boolean = false,
        initialMap: ScreenMap? = null,
        yieldToBet: Boolean = false,
        expectedSessionGeneration: Long = preparationSessionGeneration.get()
    ): AcoConfigAttemptOutcome {
        val activeDriver = driver ?: return AcoConfigAttemptOutcome.FAILED
        val cfg = knownConfig ?: repository.getConfig()
        if (!cfg.gameAutoCashOutEnabled) return AcoConfigAttemptOutcome.FAILED
        if (preparationSessionGeneration.get() != expectedSessionGeneration) return AcoConfigAttemptOutcome.FAILED
        val currentScheduler = scheduler
        val usePriorityWait = !yieldToBet
        val acoReady = if (!usePriorityWait) {
            if (!sequenceMutex.tryLock()) return AcoConfigAttemptOutcome.LOCK_CONTENDED
            try {
                runAutoCashOutConfigureLocked(activeDriver, currentScheduler, cfg, preferredBounds, initialMap, expectedSessionGeneration)
            } finally {
                sequenceMutex.unlock()
            }
        } else {
            val acquired = kotlinx.coroutines.withTimeoutOrNull(ACO_PRIORITY_WAIT_TIMEOUT_MS) {
                sequenceMutex.withLock {
                    runAutoCashOutConfigureLocked(activeDriver, currentScheduler, cfg, preferredBounds, initialMap, expectedSessionGeneration)
                }
            }
            if (acquired == null) {
                repository.log(
                    LogCategory.STAKE,
                    "ACO_BLOCKER_DETECTED",
                    "sequenceMutex contended past ${ACO_PRIORITY_WAIT_TIMEOUT_MS}ms (owner=$screenInteractionOwner); retrying"
                )
                return AcoConfigAttemptOutcome.LOCK_CONTENDED
            }
            acquired
        }
        // Post-ready scan runs only when explicitly requested.
        if (triggerPostReadyScan &&
            acoReady &&
            _state.value.isRunning &&
            !sessionIntentionallyStopped &&
            preparationSessionGeneration.get() == expectedSessionGeneration &&
            currentScheduler?.isHeartbeatActive == true
        ) {
            val postAcoMap = currentScheduler.runScan(
                reason = ScanReason.PRE_BET_S2,
                preferredBetPanelBounds = preferredBounds ?: activeTargetBounds(),
                preferredCashOutPanelBounds = activeCashOutScanBounds(),
                skipOcr = false
            )
            processScreenMap(postAcoMap, allowAutoBet = true)
        }
        return if (acoReady) AcoConfigAttemptOutcome.READY else AcoConfigAttemptOutcome.FAILED
    }

    private suspend fun runAutoCashOutConfigureLocked(
        activeDriver: AutoTouchDriver,
        currentScheduler: ScanScheduler?,
        cfg: StrategyConfig,
        preferredBounds: RectBounds?,
        initialMap: ScreenMap?,
        sessionGeneration: Long
    ): Boolean {
        if (sessionIntentionallyStopped ||
            repository.isAppExited() ||
            preparationSessionGeneration.get() != sessionGeneration
        ) {
            return false
        }
        if (isBetActionPending || isBetExecutionQueuedOrRunning || isCashOutActionPending) {
            repository.log(
                LogCategory.STAKE,
                "ACO_BLOCKER_DETECTED",
                "Active interaction owner=$screenInteractionOwner — waiting to configure ACO"
            )
            return false
        }
        acoConfigRunning.set(true)
        setScreenInteractionOwner("ACO", "ACO priority granted (gen=$sessionGeneration)")
        try {
            val scanFn: suspend (RectBounds?) -> ScreenMap = { bounds ->
                currentScheduler?.runScan(
                    reason = ScanReason.PRE_BET_S2,
                    preferredBetPanelBounds = bounds,
                    bypassOcrThrottle = true
                ) ?: activeDriver.scanPanel(bounds)
            }
            val checkNow = System.currentTimeMillis()
            val freshInitial = initialMap?.takeIf {
                !it.isStale(checkNow, maxAgeMs = 1_200L) &&
                    (it.gameWindowFound || it.treeEmpty || it.autoTabButton != null || it.autoCashOutSwitchTarget != null)
            }
            var latestMap = freshInitial ?: scanFn(preferredBounds)
            if (!latestMap.gameWindowFound && !latestMap.treeEmpty &&
                latestMap.autoTabButton == null && latestMap.autoCashOutSwitchTarget == null
            ) {
                kotlinx.coroutines.delay(100L)
                latestMap = scanFn(preferredBounds)
            }
            if (preparationSessionGeneration.get() != sessionGeneration) {
                repository.log(LogCategory.STAKE, "ACO_ABORTED_PRECHECK", "gen=${preparationSessionGeneration.get()} expected=$sessionGeneration")
                return false
            }
            if ((!latestMap.gameWindowFound && !latestMap.treeEmpty &&
                    latestMap.autoTabButton == null && latestMap.autoCashOutSwitchTarget == null) ||
                latestMap.hasImeWindow
            ) {
                repository.log(
                    LogCategory.STAKE,
                    "ACO_ABORTED_PRECHECK",
                    "gameFound=${latestMap.gameWindowFound} treeEmpty=${latestMap.treeEmpty} autoTab=${latestMap.autoTabButton != null} sw=${latestMap.autoCashOutSwitchTarget != null} ime=${latestMap.hasImeWindow}"
                )
                return false
            }
            // Do not tap ACO controls over an active in-flight cashout button while a bet is airborne.
            if (activeBet != null && latestMap.cashOutButton != null) {
                repository.log(LogCategory.STAKE, "ACO_BLOCKER_DETECTED", "Active airborne bet with live Cash Out — retrying after round")
                return false
            }
            repository.log(
                LogCategory.STAKE,
                "ACO_CONFIG_ATTEMPT",
                "switch=${latestMap.autoCashOutState} target=${latestMap.autoCashOutTarget ?: "null"} req=${cfg.gameAutoCashOutTarget}x gen=$sessionGeneration"
            )
            val acoOutcome = autoCashOutManager.ensureConfiguredAndVerified(
                config = cfg,
                scan = latestMap,
                preferredBounds = preferredBounds,
                driver = activeDriver,
                scanWithPanel = scanFn,
                nowMs = System.currentTimeMillis(),
                calibratedRois = repository.getAllNormalizedRois(),
                overlayBounds = overlayBoundsProvider(),
                autoTabSwitchEnabled = repository.isAutoTabSwitchEnabled(),
                currentOrientation = currentOrientationProvider(),
                overlayController = overlayController,
                sessionGeneration = sessionGeneration,
                isSessionCurrent = {
                    preparationSessionGeneration.get() == sessionGeneration &&
                        !sessionIntentionallyStopped &&
                        !isBetExecutionQueuedOrRunning &&
                        !isBetActionPending &&
                        betPriorityRequests.get() == 0
                },
                onLog = { cat, title, details -> repository.log(cat, title, details) }
            )
            if (preparationSessionGeneration.get() != sessionGeneration) return false
            val snap = acoOutcome.snapshot
            if (acoOutcome.isReadyToBet && snap.status == AutoCashOutConfigStatus.READY) {
                acoPriorityRequested.set(false)
            }
            _state.update {
                it.copy(
                    gameAutoCashOutState = snap.detectedState,
                    gameAutoCashOutTarget = snap.verifiedTarget ?: it.gameAutoCashOutTarget,
                    gameAutoCashOutStatus = snap.status,
                    gameAutoCashOutVerifiedTarget = if (snap.status == AutoCashOutConfigStatus.READY) snap.verifiedTarget else null,
                    gameAutoCashOutVerifiedReady = snap.status == AutoCashOutConfigStatus.READY &&
                        snap.detectedState == SwitchState.ON &&
                        AutoCashOutEnforcer.targetsMatch(snap.verifiedTarget, cfg.gameAutoCashOutTarget) &&
                        snap.sessionGeneration == sessionGeneration,
                    gameAutoCashOutRequestedTarget = snap.requestedTarget,
                    gameAutoCashOutMessage = snap.lastResultMessage,
                    gameAutoCashOutWarning = snap.warningMessage,
                    gameAutoCashOutSource = snap.evidenceSource,
                    gameAutoCashOutConfidence = snap.confidence,
                    gameAutoCashOutSessionGeneration = snap.sessionGeneration
                )
            }
            acoOutcome.notice?.let { notice ->
                dispatchAutoCashOutNotice(notice, snap.gameId.ifBlank { null }, System.currentTimeMillis())
            }
            return acoOutcome.isReadyToBet
        } finally {
            acoConfigRunning.set(false)
            if (screenInteractionOwner == "ACO") {
                setScreenInteractionOwner("IDLE", "ACO finished")
            }
        }
    }

    private fun scheduleGameReconnection(
        snapshot: GameSessionSnapshot,
        map: ScreenMap,
        eventTimeMs: Long,
        awaitBeforeLock: kotlinx.coroutines.Job? = null
    ) {
        if (isTestCoroutineScope()) return
        if (gameReconnectionJob?.isActive == true) return
        gameReconnectionJob = scope.launch {
            if (awaitBeforeLock != null) {
                kotlinx.coroutines.withTimeoutOrNull(400L) {
                    awaitBeforeLock.join()
                }
            }
            attemptGameReconnectionStep(mapOverride = map, nowMs = eventTimeMs, snapshotOverride = snapshot)
        }
    }

    /**
     * Single-flight automatic reconnection executor.
     * Reopens the tracked game/URL, navigates lobby cards, or backs out of wrong games,
     * preserving active progression, pending settlements, and session stats.
     */
    suspend fun attemptGameReconnectionStep(
        mapOverride: ScreenMap? = null,
        nowMs: Long = System.currentTimeMillis(),
        snapshotOverride: GameSessionSnapshot? = null
    ): Boolean {
        if (!_state.value.isRunning || sessionIntentionallyStopped) return false
        val clearedStale = clearStaleBetActionLocksIfTimedOut(nowMs)
        if (clearedStale) {
            repository.log(
                LogCategory.DETECTION,
                "Cleared stale bet action lock before game recovery",
                "nowMs=$nowMs timeoutMs=$BET_ACTION_LOCK_TIMEOUT_MS"
            )
        }
        val preliminaryMap = mapOverride ?: driver?.lastScreenContext ?: scheduler?.lastScreenMap
        val gameVisibleNow = preliminaryMap?.gameWindowFound == true
        if ((isBetActionPending || isBetExecutionQueuedOrRunning) && gameVisibleNow) return false
        if (!sequenceMutex.tryLock()) return false
        try {
            if (!_state.value.isRunning || sessionIntentionallyStopped) {
                return false
            }
            val snap = activeSessionSnapshot ?: snapshotOverride ?: return false
            if (snap.recoveryState == GameRecoveryState.SESSION_ACTIVE || snap.recoveryState == GameRecoveryState.IDLE) {
                return false
            }
            val latestLiveMap = driver?.lastScreenContext ?: scheduler?.lastScreenMap
            val currentMap = when {
                mapOverride == null -> latestLiveMap
                latestLiveMap != null && latestLiveMap.timestampMs > mapOverride.timestampMs -> latestLiveMap
                else -> mapOverride
            } ?: return false
            if ((isBetActionPending || isBetExecutionQueuedOrRunning) && currentMap.gameWindowFound) {
                return false
            }
            val plan = recoveryManager.planReconnectionAction(
                saved = snap,
                map = currentMap,
                ownAppPackageName = ownAppPackageName,
                eventTimeMs = nowMs
            )
            if (plan == RecoveryActionPlan.None) {
                if (recoveryManager.isRecoveryExhausted(snap, currentMap)) {
                    val key = "${snap.gameId}:${snap.platformPackage}:exhausted"
                    if (lastRecoveryExhaustedLogKey != key) {
                        lastRecoveryExhaustedLogKey = key
                        val msg = "Auto-return paused — retry limit reached for ${snap.gameTitle}"
                        val updated = snap.copy(recoveryStatusMessage = msg, updatedAtMs = nowMs)
                        activeSessionSnapshot = updated
                        repository.saveGameSessionSnapshot(updated)
                        _state.update {
                            it.copy(
                                recoveryStatusMessage = msg,
                                statusLine = msg
                            )
                        }
                        repository.log(LogCategory.DETECTION, msg, "attempts=${snap.recoveryAttemptCount} urlFailures=${snap.urlFailureCount}")
                    }
                }
                return false
            }
            lastRecoveryExhaustedLogKey = null
            if (plan is RecoveryActionPlan.LaunchAppOrUrl && appLauncher == null) return false
            if (!_state.value.isRunning || sessionIntentionallyStopped ||
                repository.isAppExited() ||
                !kotlinx.coroutines.currentCoroutineContext().isActive
            ) {
                return false
            }

            val nextAttempts = snap.recoveryAttemptCount + 1
            val reopeningSnap = snap.copy(
                recoveryState = GameRecoveryState.REOPENING_GAME,
                recoveryStatusMessage = when (plan) {
                    is RecoveryActionPlan.LaunchAppOrUrl -> plan.reason
                    is RecoveryActionPlan.TapTarget -> plan.description
                    is RecoveryActionPlan.NavigateBack -> plan.reason
                    RecoveryActionPlan.None -> snap.recoveryStatusMessage
                },
                recoveryAttemptCount = nextAttempts,
                lastRecoveryAttemptMs = nowMs,
                updatedAtMs = nowMs
            )
            activeSessionSnapshot = reopeningSnap
            repository.saveGameSessionSnapshot(reopeningSnap)
            _state.update {
                it.copy(
                    recoveryState = GameRecoveryState.REOPENING_GAME,
                    recoveryStatusMessage = reopeningSnap.recoveryStatusMessage,
                    statusLine = reopeningSnap.recoveryStatusMessage
                )
            }

            val dispatched = when (plan) {
                is RecoveryActionPlan.LaunchAppOrUrl -> {
                    val launched = appLauncher?.invoke(plan.packageName, plan.fullUrl) ?: false
                    repository.log(
                        LogCategory.DETECTION,
                        "Auto-reconnect launch (#$nextAttempts): ${plan.reason}",
                        "pkg=${plan.packageName} url=${plan.fullUrl ?: "<none>"} launched=$launched"
                    )
                    launched
                }
                is RecoveryActionPlan.TapTarget -> {
                    val tapRes = driver?.tapCoordinates(
                        x = plan.target.bounds.centerX,
                        y = plan.target.bounds.centerY,
                        allowDebounceSkip = false,
                        sourceFunction = "AutomationEngine.attemptGameReconnectionStep",
                        actionType = com.example.service.TouchActionType.RECOVERY_NAV_TAP,
                        targetHint = plan.target
                    )
                    val ok = tapRes?.isProceedable == true
                    repository.log(
                        LogCategory.DETECTION,
                        "Auto-reconnect tap (#$nextAttempts): ${plan.description}",
                        "bounds=${plan.target.bounds} dispatched=$ok"
                    )
                    ok
                }
                is RecoveryActionPlan.NavigateBack -> {
                    // Recovery navigation carries a unique attempt id plus the screen/session identity and
                    // the timestamp of the scan evidence behind it, so a second Back can only be dispatched
                    // after fresh evidence post-dates the previous one.
                    val attemptId = "reconnect-${snap.gameId.ifBlank { currentMap.packageName }}-$nextAttempts"
                    val backResult = driver?.performRecoveryBack(
                        sourceFunction = "AutomationEngine.attemptGameReconnectionStep",
                        attemptId = attemptId,
                        screenIdentity = "${currentMap.packageName}:${currentMap.gameName}",
                        freshEvidenceAtMs = currentMap.timestampMs
                    )
                    val ok = backResult?.isProceedable == true
                    repository.log(
                        LogCategory.DETECTION,
                        "Auto-reconnect back (#$nextAttempts): ${plan.reason}",
                        "attemptId=$attemptId screen=${currentMap.packageName}:${currentMap.gameName} " +
                            "evidenceAtMs=${currentMap.timestampMs} dispatched=$ok detail=${backResult?.reason ?: "no driver"}"
                    )
                    ok
                }
                RecoveryActionPlan.None -> false
            }

            val currentLatestSnap = activeSessionSnapshot
            if (dispatched) {
                if (sessionIntentionallyStopped ||
                    repository.isAppExited() ||
                    !_state.value.isRunning ||
                    currentLatestSnap?.recoveryState == GameRecoveryState.SESSION_ACTIVE ||
                    !kotlinx.coroutines.currentCoroutineContext().isActive
                ) {
                    return true
                }
                val verifyingSnap = recoveryManager.recordAttemptOutcome(
                    saved = currentLatestSnap ?: reopeningSnap,
                    plan = plan,
                    dispatched = true,
                    eventTimeMs = nowMs
                )
                activeSessionSnapshot = verifyingSnap
                repository.saveGameSessionSnapshot(verifyingSnap)
                _state.update {
                    it.copy(
                        recoveryState = verifyingSnap.recoveryState,
                        recoveryStatusMessage = verifyingSnap.recoveryStatusMessage,
                        statusLine = verifyingSnap.recoveryStatusMessage
                    )
                }
            } else if (!sessionIntentionallyStopped &&
                !repository.isAppExited() &&
                _state.value.isRunning &&
                currentLatestSnap?.recoveryState != GameRecoveryState.SESSION_ACTIVE
            ) {
                val fallbackSnap = recoveryManager.recordAttemptOutcome(
                    saved = currentLatestSnap ?: reopeningSnap,
                    plan = plan,
                    dispatched = false,
                    eventTimeMs = nowMs
                )
                activeSessionSnapshot = fallbackSnap
                repository.saveGameSessionSnapshot(fallbackSnap)
                _state.update {
                    it.copy(
                        recoveryState = fallbackSnap.recoveryState,
                        recoveryStatusMessage = fallbackSnap.recoveryStatusMessage,
                        statusLine = fallbackSnap.recoveryStatusMessage
                    )
                }
            }
            return dispatched
        } finally {
            sequenceMutex.unlock()
        }
    }

    /**
     * Authoritative manual settlement resolution for an unresolved bet when automatic evidence
     * was unavailable. When [won] is null, records as NO BET and leaves recovery untouched;
     * when non-null, settles idempotently and updates recovery progression once.
     */
    suspend fun resolvePendingSettlementManually(
        won: Boolean?,
        roundSignature: String? = null
    ): Boolean {
        initJob?.join()
        return scanMutex.withLock {
        val target = if (roundSignature != null) {
            pendingSettlementBets.firstOrNull { it.roundSignature == roundSignature }
        } else {
            pendingSettlementBets.lastOrNull()
        } ?: return@withLock false

        val config = repository.getConfig()
        val nowMs = System.currentTimeMillis()
        val targetMult = target.targetMultiplier.coerceAtLeast(1.01)

        if (won == null) {
            settledBetSignatures.add(target.roundSignature)
            removePendingBet(target.roundSignature)
            if (target.roundEpochId > 0L) {
                lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, target.roundEpochId)
            }
            recordNoBetAttempt(
                roundKey = target.roundSignature,
                reason = "User confirmed unplaced",
                crashMult = target.observedCrashMultiplier,
                targetMult = targetMult,
                siteUrl = activeSessionSnapshot?.siteName.orEmpty(),
                timestampMs = nowMs,
                explicitRoundId = repository.getMappedRoundId(target.roundSignature)
            )
            (driver?.lastScreenContext ?: scheduler?.lastScreenMap)?.let { snapMap ->
                persistSnapshotAfterChange(config, snapMap, nowMs)
            }
            return@withLock true
        }

        val betRoundId = resolveOrAssignRoundId(target.roundSignature)
        if (target.roundSignature in settledBetSignatures || target.roundSignature in outcomeAppliedSignatures) {
            if (target.roundSignature in outcomeAppliedSignatures) {
                val profit = if (won) target.stake * (targetMult - 1.0) else -target.stake
                val reconciled = repository.recordRoundWithStatus(
                    RoundRecord(
                        roundId = betRoundId,
                        timestampMs = nowMs,
                        crashMultiplier = target.observedCrashMultiplier ?: if (won) targetMult else 0.0,
                        stakePlaced = target.stake,
                        targetMultiplier = targetMult,
                        won = won,
                        profitDelta = profit,
                        strategyName = (target.strategyName ?: "Bet") + " (Confirmed)",
                        siteName = activeSessionSnapshot?.siteName.orEmpty()
                    )
                )
                repository.log(
                    LogCategory.RESULT,
                    "Reconciled manual settlement DB row (${reconciled.status})",
                    "round=$betRoundId sig=${target.roundSignature} prevWon=${reconciled.previousWon} newWon=${reconciled.newWon}"
                )
            } else {
                repository.log(
                    LogCategory.SKIP,
                    "Duplicate manual settlement ignored",
                    "round=$betRoundId sig=${target.roundSignature}"
                )
            }
            removePendingBet(target.roundSignature)
            return@withLock false
        }
        settledBetSignatures.add(target.roundSignature)
        removePendingBet(target.roundSignature)
        if (target.roundEpochId > 0L) {
            lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, target.roundEpochId)
        }
        val profit = if (won) target.stake * (targetMult - 1.0) else -target.stake
        val progression = applyOutcome(
            bet = target,
            won = won,
            actualProfit = if (won) profit else null,
            targetMult = targetMult
        )
        if (!progression.wasApplied) {
            if (target.roundSignature in outcomeAppliedSignatures) {
                val reconciled = repository.recordRoundWithStatus(
                    RoundRecord(
                        roundId = betRoundId,
                        timestampMs = nowMs,
                        crashMultiplier = target.observedCrashMultiplier ?: if (won) targetMult else 0.0,
                        stakePlaced = target.stake,
                        targetMultiplier = targetMult,
                        won = won,
                        profitDelta = profit,
                        strategyName = (target.strategyName ?: "Bet") + " (Confirmed)",
                        siteName = activeSessionSnapshot?.siteName.orEmpty()
                    )
                )
                repository.log(
                    LogCategory.RESULT,
                    "Reconciled already-applied manual outcome (${reconciled.status})",
                    "round=$betRoundId sig=${target.roundSignature}"
                )
            } else {
                repository.log(
                    LogCategory.SKIP,
                    "Rejected stale manual settlement",
                    "round=$betRoundId sig=${target.roundSignature}"
                )
            }
            (driver?.lastScreenContext ?: scheduler?.lastScreenMap)?.let { snapMap ->
                persistSnapshotAfterChange(config, snapMap, nowMs)
            }
            return@withLock false
        }
        val writeResult = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = betRoundId,
                timestampMs = nowMs,
                crashMultiplier = target.observedCrashMultiplier ?: if (won) targetMult else 0.0,
                stakePlaced = target.stake,
                targetMultiplier = targetMult,
                won = won,
                profitDelta = profit,
                strategyName = (target.strategyName ?: "Bet") + " (Confirmed)",
                siteName = activeSessionSnapshot?.siteName.orEmpty()
            )
        )
        repository.log(
            LogCategory.RESULT,
            "Manual ${if (won) "WIN" else "LOSS"} persisted (${writeResult.status})",
            "round=$betRoundId prevWon=${writeResult.previousWon} newWon=$won stake=${StakeCalculator.formatStake(target.stake)} profit=${StakeCalculator.formatStake(profit)}"
        )
        (driver?.lastScreenContext ?: scheduler?.lastScreenMap)?.let { snapMap ->
            persistSnapshotAfterChange(config, snapMap, nowMs)
        }
        _state.update {
            it.copy(
                currentStake = progression.nextStake,
                consecutiveLosses = progression.consecutiveLosses,
                recoveryDeficit = progression.recoveryDeficit,
                statusLine = if (won) "Confirmed Win -> stake ${StakeCalculator.formatStake(progression.nextStake)}" else "Confirmed Loss -> next stake ${StakeCalculator.formatStake(progression.nextStake)}"
            )
        }
        true
        }
    }

    private suspend fun logForensicScreenTransition(
        map: ScreenMap,
        recoveryEval: RecoveryEvaluation?
    ) {
        val snapForForensics = activeSessionSnapshot
        if (recoveryEval != null && recoveryEval.recoveryState.isInRecoveryFlow) {
            val eventLabel = when {
                map.platformScreenType == com.example.service.PlatformScreenType.LOADING_OR_ERROR ->
                    "BROWSER_RELOAD_OR_ERROR"
                map.platformScreenType == com.example.service.PlatformScreenType.LOGIN_SCREEN ->
                    "PLATFORM_LOGIN_REQUIRED"
                snapForForensics != null && snapForForensics.hasIdentifiedGameAndPlatform &&
                    recoveryManager.isWrongGameActive(snapForForensics, map) ->
                    "WRONG_GAME_DETECTED"
                snapForForensics != null && snapForForensics.hasIdentifiedGameAndPlatform &&
                    !recoveryManager.isSameBettingPlatform(snapForForensics, map) ->
                    "PLATFORM_DISAPPEARED"
                else ->
                    "GAME_DISAPPEARED"
            }
            val condKey = "$eventLabel:${recoveryEval.recoveryState.name}:${map.platformScreenType.name}:${map.packageName}:${map.detectedGameId.orEmpty()}:${map.fullUrl.orEmpty()}"
            if (condKey != lastForensicScreenConditionKey) {
                lastForensicScreenConditionKey = condKey
                repository.log(
                    LogCategory.DETECTION,
                    "FORENSIC $eventLabel (${recoveryEval.recoveryState.name})",
                    "pkg=${map.packageName.ifBlank { "<empty>" }} screen=${map.platformScreenType.name} gameId=${map.detectedGameId ?: "<none>"} " +
                        "url=${map.fullUrl ?: "<none>"} attempts=${activeSessionSnapshot?.recoveryAttemptCount ?: 0} " +
                        "exitBtns=${map.exitControlTargets.size}"
                )
            }
        } else if (map.gameWindowFound && lastForensicScreenConditionKey != null) {
            lastForensicScreenConditionKey = null
            repository.log(
                LogCategory.DETECTION,
                "FORENSIC GAME_CONTEXT_RESTORED",
                "pkg=${map.packageName} game=${map.detectedGameId ?: map.gameName} url=${map.fullUrl ?: "<none>"}"
            )
        }
    }

    private suspend fun resolveSyncedProgressionForScreenMap(
        config: StrategyConfig,
        currentlyRunning: Boolean
    ): Triple<Double, Int, Double> = progressionLock.withLock {
        val clampedConfigBase = resolveEffectiveBaseStake(config)
        val auth = repository.getAuthoritativeProgression(clampedConfigBase)
        val hasPreservedSession = !sessionIntentionallyStopped &&
            !repository.isAppExited() &&
            activeSessionSnapshot?.let {
                it.sessionActive &&
                    (it.wasAutomationRunning || it.hasIdentifiedGameAndPlatform || it.recoveryState.isInRecoveryFlow)
            } == true
        val resolved = StakeCalculator.resolveAuthoritativeRecovery(
            config = config,
            progression = auth,
            hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
        )
        val trulyIdleForConfigBase = !currentlyRunning &&
            !isBetActionPending &&
            !hasPreservedSession &&
            !resolved.isRecoveryActive &&
            config.resetAfterWin &&
            activeBet == null &&
            pendingSettlementBets.isEmpty()
        if (trulyIdleForConfigBase) {
            if (kotlin.math.abs(auth.currentStake - clampedConfigBase) > 0.001) {
                val saved = repository.saveAuthoritativeProgression(clampedConfigBase, 0, 0.0)
                authoritativeProgressionVersion = saved.version
            }
            Triple(clampedConfigBase, 0, 0.0)
        } else {
            val safeStake = if (resolved.targetStake.isFinite() && resolved.targetStake > 0.0) {
                resolved.targetStake
            } else {
                clampedConfigBase
            }
            Triple(
                safeStake,
                resolved.consecutiveLosses,
                resolved.recoveryDeficit
            )
        }
    }

    private fun schedulePreEditStake(action: PostScanAction.RunBackgroundPreEdit) {
        if (betPriorityRequests.get() > 0 || isBetActionPending || isBetExecutionQueuedOrRunning) return
        val fastOnly = action.map.phase == GamePhase.IN_FLIGHT
        val expectedStake = action.expectedStake ?: _state.value.currentStake
        val expectedAuthVersion = action.expectedProgressionVersion ?: authoritativeProgressionVersion
        val coreKey = "${action.currentScreenGameId}|${StakeCalculator.formatStake(expectedStake)}|$expectedAuthVersion"
        val jobKey = "$coreKey|$roundEpochCounter|$fastOnly"
        synchronized(preEditJobLock) {
            if (betPriorityRequests.get() > 0 || isBetActionPending || isBetExecutionQueuedOrRunning) return
            if (preEditJob?.isActive == true && (activePreEditKey == jobKey || activePreEditCoreKey == coreKey)) {
                return
            }
            preEditJob?.cancel()
            activePreEditKey = jobKey
            activePreEditCoreKey = coreKey
            preEditJob = scope.launch {
                try {
                    if (betPriorityRequests.get() > 0 || isBetActionPending || isBetExecutionQueuedOrRunning) return@launch
                    maybePreEditStake(
                        map = action.map,
                        config = action.config,
                        currentScreenGameId = action.currentScreenGameId,
                        betButtonLooksClean = action.betButtonLooksClean,
                        calibratedTarget = action.calibratedTarget,
                        nowMs = action.nowMs
                    )
                } catch (e: CancellationException) {
                    lastPreEditKey = null
                    lastPreEditAtMs = 0L
                    lastPreEditSucceeded = false
                    throw e
                } catch (e: Exception) {
                    lastPreEditKey = null
                    lastPreEditAtMs = 0L
                    lastPreEditSucceeded = false
                    lastPreEditFailedKey = coreKey
                    lastPreEditFailedAtMs = System.currentTimeMillis()
                    android.util.Log.w("BetManagerEngine", "Background pre-edit skipped after error", e)
                } finally {
                    clearPreEditJobIfCurrent(coroutineContext[kotlinx.coroutines.Job])
                }
            }
        }
    }

    private suspend fun maybePreEditStake(
        map: ScreenMap,
        config: StrategyConfig,
        currentScreenGameId: String,
        betButtonLooksClean: Boolean,
        calibratedTarget: RectBounds?,
        nowMs: Long
    ) {
        val currentDriver = driver ?: return
        val stakeField = map.stakeField ?: return
        if (betPriorityRequests.get() > 0) return
        if (!_state.value.isRunning || sessionIntentionallyStopped || repository.isStoppedInvalidBalanceOrStake()) return
        if (!map.gameWindowFound || !betButtonLooksClean) return
        if (map.cancelButton != null || map.cashOutButton != null) return
        if (activeBet != null || lockedRoundKey != null || isBetActionPending || isBetExecutionQueuedOrRunning) return
        if (_state.value.betLifecycleState != BetLifecycleState.WAITING_FOR_SIGNAL) return
        val hasUnsettledCurrentFlightCashOut = pendingSettlementBets.any { pending ->
            !pending.isTapUncertain &&
                pending.roundEpochId >= roundEpochCounter &&
                pending.roundSignature !in outcomeAppliedSignatures &&
                (pending.observedCashOutMultiplier != null ||
                    pending.observedWinAmount != null ||
                    isSignatureCashedOut(pending.roundSignature)) &&
                betMatchesScreenGame(pending, currentScreenGameId)
        }
        if (hasUnsettledCurrentFlightCashOut) return

        val phaseAllowsPreEdit = when (map.phase) {
            GamePhase.BETTING_OPEN, GamePhase.CRASHED -> true
            GamePhase.IN_FLIGHT -> map.betButton?.isEnabled == true && map.betButton.isVisible
            GamePhase.UNKNOWN -> false
        }
        if (!phaseAllowsPreEdit) return
        if (!stakeField.isVisible || !stakeField.isEnabled || !stakeField.isEditable) return

        val clampedBase = resolveEffectiveBaseStake(config)
        val sessionGen = preparationSessionGeneration.get()
        val (initialDesiredStake, initialAuthVersion) = progressionLock.withLock {
            val auth = repository.getAuthoritativeProgression(clampedBase)
            authoritativeProgressionVersion = maxOf(authoritativeProgressionVersion, auth.version)
            val resolved = StakeCalculator.resolveAuthoritativeRecovery(
                config = config,
                progression = auth,
                hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
            )
            resolved.targetStake to resolved.version
        }
        if (validateBalanceAndStakeSafety(config, initialDesiredStake, map.balance, checkBalance = true) != null) return

        val actualStakeFieldText = stakeField.text.ifBlank { stakeField.contentDescription }
        val currentFieldValue = AccessibilityController.parseNumericValue(actualStakeFieldText)
        val fieldAlreadyMatches = currentFieldValue != null &&
            kotlin.math.abs(currentFieldValue - initialDesiredStake) <= config.stakeTolerance
        if (fieldAlreadyMatches && !currentDriver.hasImeWindow()) {
            val alreadyValidPrepared = currentDriver.validatePreparedStake(
                expectedValue = initialDesiredStake,
                tolerance = config.stakeTolerance,
                expectedProgressionVersion = initialAuthVersion,
                expectedGameId = currentScreenGameId,
                expectedPackageName = map.packageName,
                expectedSessionGeneration = sessionGen,
                liveField = stakeField
            )
            if (!alreadyValidPrepared.valid) {
                currentDriver.recordVerifiedPreparedStake(
                    value = currentFieldValue!!,
                    text = actualStakeFieldText,
                    formattedStake = StakeCalculator.formatStake(initialDesiredStake),
                    fieldTarget = stakeField,
                    progressionVersion = initialAuthVersion,
                    gameId = currentScreenGameId,
                    packageName = map.packageName,
                    sessionGeneration = sessionGen
                )
            }
            return
        }

        val initialFormatted = StakeCalculator.formatStake(initialDesiredStake)
        val initialAttemptKey = "$roundEpochCounter:${map.phase.name}:$initialAuthVersion:$initialFormatted:$actualStakeFieldText"
        val initialCoreKey = "$currentScreenGameId|$initialFormatted|$initialAuthVersion"
        val cachedPreparedValid = currentDriver.validatePreparedStake(
            expectedValue = initialDesiredStake,
            tolerance = config.stakeTolerance,
            expectedProgressionVersion = initialAuthVersion,
            expectedGameId = currentScreenGameId,
            expectedPackageName = map.packageName,
            expectedSessionGeneration = sessionGen,
            liveField = stakeField
        ).valid
        val wallNowMs = System.currentTimeMillis()
        if (lastPreEditSucceeded &&
            cachedPreparedValid &&
            lastPreEditKey == initialAttemptKey &&
            (nowMs - lastPreEditAtMs) in 0L until 700L
        ) {
            return
        }
        if (lastPreEditFailedKey == initialCoreKey && (wallNowMs - lastPreEditFailedAtMs) in 0L until 150L) {
            return
        }

        val preferredPanelBounds = calibratedTarget ?: map.betButton?.bounds
        val fastOnly = map.phase == GamePhase.IN_FLIGHT
        val preEditCoroutineJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        val isAllowedHandoverPreEdit = {
            preEditCoroutineJob != null && preEditCoroutineJob === handoverPreEditJob
        }
        if (betPriorityRequests.get() > 0 && !isAllowedHandoverPreEdit()) return
        try {
            sequenceMutex.withLock {
                if ((betPriorityRequests.get() > 0 && !isAllowedHandoverPreEdit()) ||
                    preEditCoroutineJob?.isActive == false ||
                    !_state.value.isRunning ||
                    sessionIntentionallyStopped ||
                    activeBet != null ||
                    lockedRoundKey != null ||
                    isBetActionPending ||
                    (isBetExecutionQueuedOrRunning && !isAllowedHandoverPreEdit())
                ) {
                    return@withLock
                }
                val (desiredStake, capturedAuthVersion) = progressionLock.withLock {
                    val auth = repository.getAuthoritativeProgression(clampedBase)
                    authoritativeProgressionVersion = maxOf(authoritativeProgressionVersion, auth.version)
                    val resolved = StakeCalculator.resolveAuthoritativeRecovery(
                        config = config,
                        progression = auth,
                        hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
                    )
                    resolved.targetStake to resolved.version
                }
                if (!desiredStake.isFinite() || desiredStake <= 0.0) return@withLock
                val formattedStake = StakeCalculator.formatStake(desiredStake)
                val shouldHardInvalidatePreEdit = {
                    !_state.value.isRunning ||
                        sessionIntentionallyStopped ||
                        activeBet != null ||
                        authoritativeProgressionVersion != capturedAuthVersion ||
                        preparationSessionGeneration.get() != sessionGen ||
                        currentDriver.lastScreenContext?.gameWindowFound == false ||
                        repository.getAuthoritativeProgression(clampedBase).version != capturedAuthVersion
                }
                val shouldYieldNow = {
                    (betPriorityRequests.get() > 0 && !isAllowedHandoverPreEdit()) ||
                        preEditCoroutineJob?.isActive == false ||
                        (isBetExecutionQueuedOrRunning && !isAllowedHandoverPreEdit()) ||
                        shouldHardInvalidatePreEdit()
                }
                val syncResult = currentDriver.synchronizeStakeField(
                    sourceFunction = "AutomationEngine.maybePreEditStake",
                    fieldTarget = stakeField,
                    expectedValue = desiredStake,
                    formattedStake = formattedStake,
                    tolerance = config.stakeTolerance,
                    preferredBetPanelBounds = preferredPanelBounds,
                    fastOnly = fastOnly,
                    allowAlreadySyncedWithImeOpen = false,
                    shouldYield = shouldYieldNow,
                    progressionVersion = capturedAuthVersion,
                    gameId = currentScreenGameId,
                    packageName = map.packageName,
                    sessionGeneration = sessionGen
                )
                val hardInvalidated = shouldHardInvalidatePreEdit()
                if (syncResult.yieldedToPriority || !syncResult.success || hardInvalidated) {
                    lastPreEditKey = null
                    lastPreEditAtMs = 0L
                    lastPreEditSucceeded = false
                    if (!syncResult.yieldedToPriority && !syncResult.success && !hardInvalidated) {
                        lastPreEditFailedKey = "$currentScreenGameId|$formattedStake|$capturedAuthVersion"
                        lastPreEditFailedAtMs = System.currentTimeMillis()
                    }
                    currentDriver.invalidateVerifiedStakeCache()
                    return@withLock
                }
                var imeDismissedCleanly = !currentDriver.hasImeWindow()
                if (syncResult.success && currentDriver.hasImeWindow()) {
                    // Dismiss promptly after EVERY successful stake edit — accessibility, touch, or any
                    // other supported input method — even when no strategy pattern has qualified yet.
                    // Never waits for pattern detection, a betting signal, or a future bet request, and
                    // never repeats Back: the single authoritative dismissal dispatches at most one.
                    val dismissResult = currentDriver.dismissKeyboardOnce(
                        sourceFunction = "AutomationEngine.maybePreEditStake",
                        timeoutMs = 450L
                    )
                    imeDismissedCleanly = dismissResult.closed && !currentDriver.hasImeWindow()
                    repository.log(
                        LogCategory.DETECTION,
                        "Stake edit keyboard dismissal",
                        "stake=${StakeCalculator.formatStake(desiredStake)} caller=AutomationEngine.maybePreEditStake " +
                            "usedTouchTap=${syncResult.usedTouchTap} backDispatched=${dismissResult.backDispatched} " +
                            "closed=${dismissResult.closed} elapsedMs=${dismissResult.elapsedMs} " +
                            "coalesced=${dismissResult.coalescedWith ?: "none"}"
                    )
                    if (!imeDismissedCleanly) {
                        lastPreEditKey = null
                        lastPreEditAtMs = 0L
                        lastPreEditSucceeded = false
                        lastPreEditFailedKey = "$currentScreenGameId|$formattedStake|$capturedAuthVersion"
                        lastPreEditFailedAtMs = System.currentTimeMillis()
                        currentDriver.invalidateVerifiedStakeCache()
                    }
                }
                if (syncResult.success && imeDismissedCleanly && !shouldHardInvalidatePreEdit()) {
                    lastPreEditKey = "$roundEpochCounter:${map.phase.name}:$capturedAuthVersion:$formattedStake:$actualStakeFieldText"
                    lastPreEditAtMs = System.currentTimeMillis()
                    lastPreEditSucceeded = true
                    lastPreEditFailedKey = null
                    lastPreEditFailedAtMs = 0L
                }
                if (syncResult.success && !syncResult.alreadySynced && imeDismissedCleanly && !shouldHardInvalidatePreEdit()) {
                    repository.log(
                        LogCategory.DETECTION,
                        "Pre-edited stake to $formattedStake (${map.phase.name})",
                        "Read-back=${syncResult.readBackText}"
                    )
                }
            }
        } finally {
            if (config.gameAutoCashOutEnabled &&
                _state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY &&
                !sessionIntentionallyStopped
            ) {
                maybeScheduleProactiveAutoCashOutConfig(
                    map = scheduler?.lastScreenMap ?: map,
                    knownConfig = config,
                    preferredBounds = preferredPanelBounds,
                    ignoreThrottle = true
                )
            }
        }
    }

    private fun validateSignalOwnershipBeforeExecution(
        ownership: StrategySignalOwnership,
        currentGameId: String,
        currentRoundKey: String,
        currentRoundEpochId: Long,
        currentSessionGen: Long,
        nowMs: Long,
        windowExpiryMs: Long,
        customStrategies: List<com.example.data.model.CustomPatternStrategy>,
        legacyRules: List<StrategyRule>
    ): String? {
        if (ownership.strategyIdentity.isBlank() || ownership.strategyName.isBlank()) {
            return "Signal rejected: missing strategy ownership"
        }
        if (ownership.sessionGeneration != currentSessionGen) {
            return "Signal rejected: session generation mismatch (${ownership.sessionGeneration} != $currentSessionGen)"
        }
        if (ownership.gameId.isNotBlank() && currentGameId.isNotBlank() &&
            !ownership.gameId.equals("unknown", ignoreCase = true) &&
            !currentGameId.equals("unknown", ignoreCase = true) &&
            !ownership.gameId.equals(currentGameId, ignoreCase = true)
        ) {
            return "Signal rejected: game mismatch (${ownership.gameId} != $currentGameId)"
        }
        if (ownership.roundEpochId != currentRoundEpochId) {
            return "Signal rejected: round epoch mismatch (${ownership.roundEpochId} != $currentRoundEpochId)"
        }
        if (ownership.roundKey.isNotBlank() && currentRoundKey.isNotBlank() && ownership.roundKey != currentRoundKey) {
            return "Signal rejected: round key mismatch (${ownership.roundKey} != $currentRoundKey)"
        }
        if (ownership.triggerSignature.isNotBlank() && ownership.triggerSignature in consumedPatternSignatures) {
            return "Signal rejected: trigger signature already consumed"
        }
        if (windowExpiryMs > 0L && ownership.signalCreatedAtMs > 0L && (nowMs - ownership.signalCreatedAtMs) > windowExpiryMs) {
            return "Signal rejected: betting window expired (${nowMs - ownership.signalCreatedAtMs}ms > ${windowExpiryMs}ms)"
        }
        when (ownership.sourceType) {
            StrategySignalSourceType.CUSTOM_MULTIPLIER_PATTERN,
            StrategySignalSourceType.CUSTOM_TIME_WAIT -> {
                val matched = customStrategies.firstOrNull { strat ->
                    (ownership.strategyDbId != null && strat.id == ownership.strategyDbId) ||
                        strat.name == ownership.strategyName
                }
                if (matched == null) {
                    return "Signal rejected: custom strategy no longer exists (${ownership.strategyName})"
                }
                if (!matched.isEnabled) {
                    return "Signal rejected: custom strategy is disabled (${matched.name})"
                }
                if (!matched.targetGameId.equals("ALL", ignoreCase = true) &&
                    !matched.targetGameId.equals(currentGameId, ignoreCase = true)
                ) {
                    return "Signal rejected: custom strategy belongs to ${matched.targetGameId}, not $currentGameId"
                }
            }
            StrategySignalSourceType.LEGACY_RULE -> {
                val matched = legacyRules.firstOrNull { it.name == ownership.strategyName }
                if (matched == null) {
                    return "Signal rejected: legacy rule no longer exists (${ownership.strategyName})"
                }
                if (!matched.enabled) {
                    return "Signal rejected: legacy rule is disabled (${matched.name})"
                }
            }
            StrategySignalSourceType.BET_EVERY_ROUND,
            StrategySignalSourceType.CONTINUOUS_RECOVERY -> Unit
        }
        return null
    }

    private suspend fun executeBetForMap(
        map: ScreenMap,
        manualOverrideDecision: StrategyDecision?,
        isManualTrigger: Boolean = false,
        preferredBetBounds: RectBounds? = null,
        customDecisionOverride: StrategyDecision? = null,
        customProgressOverride: PatternProgress? = null,
        signalDetectedAtMs: Long = -1L,
        executionRequestedAtMs: Long = -1L,
        priorityAlreadyRequested: Boolean = false,
        signalQualifiedAtMs: Long = -1L,
        evaluatedConfig: StrategyConfig? = null,
        evaluatedRules: List<StrategyRule>? = null,
        evaluatedCustomStrategies: List<com.example.data.model.CustomPatternStrategy>? = null,
        evaluatedDecision: StrategyDecision? = null,
        evaluatedProgress: PatternProgress? = null,
        evaluatedRoundKey: String? = null,
        evaluatedGameId: String? = null,
        evaluatedRoundEpoch: Long? = null,
        evaluatedSessionGeneration: Long? = null,
        evaluatedScanSequence: Int? = null,
        evaluatedSignalOwnership: StrategySignalOwnership? = null,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val detectedAtMs = if (signalDetectedAtMs >= 0L) signalDetectedAtMs else executionClockMs()
        val qualifiedAtMs = if (signalQualifiedAtMs >= 0L) signalQualifiedAtMs else detectedAtMs
        val requestedAtMs = if (executionRequestedAtMs >= 0L) executionRequestedAtMs else executionClockMs()
        var callbackOutcome: Pair<Boolean, String>? = null
        var safetyStopReasonToTrigger: String? = null
        var shouldResumeAcoAfterBet = false
        var priorityClaimedHere = priorityAlreadyRequested
        var betActionClaimedHere = false
        try {
            if (!priorityClaimedHere) {
                isBetExecutionQueuedOrRunning = true
                betExecutionQueuedSinceMs = System.currentTimeMillis()
                requestBetExecutionPriority(
                    expectedGameId = evaluatedGameId ?: resolveScreenGameId(map),
                    expectedStake = _state.value.currentStake,
                    expectedProgressionVersion = authoritativeProgressionVersion
                )
                priorityClaimedHere = true
            }
            val preEditWaitMs = waitForPreEditHandover()
            val seq = betSequence
            if (seq == null) {
                if (_state.value.betLifecycleState == BetLifecycleState.SIGNAL_CONFIRMED) {
                    transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                }
                callbackOutcome = false to "Accessibility service not ready"
                return
            }
            val ownershipRequestedAtMs = executionClockMs()

            sequenceMutex.withLock {
                val ownershipAcquiredAtMs = executionClockMs()
                val config = evaluatedConfig ?: repository.getConfig()
                val rules = evaluatedRules ?: repository.getRules()
                val currentSessionGen = preparationSessionGeneration.get()
                val latestLiveMap = scheduler?.lastScreenMap
                val scanAdvancedSinceEval = evaluatedScanSequence != null &&
                    (scheduler?.totalScansExecuted ?: 0) > evaluatedScanSequence
                val liveTimestampInWindow = latestLiveMap != null &&
                    (latestLiveMap.timestampMs - map.timestampMs) in 0L..60_000L
                val effectiveScreenMap = if (scanAdvancedSinceEval &&
                    latestLiveMap != null &&
                    latestLiveMap !== map &&
                    liveTimestampInWindow
                ) {
                    latestLiveMap
                } else {
                    map
                }
                val currentScreenGameId = resolveScreenGameId(effectiveScreenMap)

                if (!isManualTrigger) {
                    val staleReason = when {
                        !_state.value.isRunning || sessionIntentionallyStopped ->
                            "Signal rejected: engine paused or stopped"
                        hasActiveRecoveryFlow() || activeSessionSnapshot?.recoveryState == GameRecoveryState.GAME_MISSING ->
                            "Signal rejected: game exit or recovery active"
                        evaluatedSessionGeneration != null && evaluatedSessionGeneration != currentSessionGen ->
                            "Signal rejected: session invalidated after qualification"
                        evaluatedGameId != null && !evaluatedGameId.equals(currentScreenGameId, ignoreCase = true) ->
                            "Signal rejected: game changed ($evaluatedGameId -> $currentScreenGameId)"
                        !effectiveScreenMap.gameWindowFound ->
                            "Signal rejected: game window disappeared before execution"
                        effectiveScreenMap.phase != GamePhase.BETTING_OPEN ->
                            "Betting window closed before execution (${effectiveScreenMap.phase.name})"
                        evaluatedRoundEpoch != null && evaluatedRoundEpoch != roundEpochCounter ->
                            "Signal rejected: round changed before execution ($evaluatedRoundEpoch -> $roundEpochCounter)"
                        config.bettingWindowExpiryMs > 0L && (ownershipAcquiredAtMs - detectedAtMs) > config.bettingWindowExpiryMs ->
                            "Betting window expired before execution (${ownershipAcquiredAtMs - detectedAtMs}ms > ${config.bettingWindowExpiryMs}ms)"
                        else -> null
                    }
                    if (staleReason != null) {
                        if (_state.value.betLifecycleState == BetLifecycleState.SIGNAL_CONFIRMED) {
                            transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                        }
                        repository.log(LogCategory.SKIP, staleReason)
                        callbackOutcome = false to staleReason
                        return@withLock
                    }
                }

                if (effectiveScreenMap.phase == GamePhase.BETTING_OPEN &&
                    effectiveScreenMap.cancelButton == null &&
                    effectiveScreenMap.cashOutButton == null &&
                    effectiveScreenMap.liveMultiplier == null &&
                    (effectiveScreenMap.betButton?.isEnabled == true || preferredBetBounds != null)
                ) {
                    postCashOutFlightActive = false
                    postCashOutRoundEndedAwaitingOpen = false
                    postCashOutConsecutiveCleanOpenScans = 0
                    lastCashedOutRoundSignature = null
                }
                if (postCashOutFlightActive || effectiveScreenMap.liveMultiplier != null || effectiveScreenMap.phase == GamePhase.IN_FLIGHT || (postCashOutRoundEndedAwaitingOpen && effectiveScreenMap.phase != GamePhase.BETTING_OPEN)) {
                    if (_state.value.betLifecycleState == BetLifecycleState.SIGNAL_CONFIRMED) {
                        transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                    }
                    val lockMsg = if (postCashOutFlightActive || effectiveScreenMap.liveMultiplier != null || effectiveScreenMap.phase == GamePhase.IN_FLIGHT) {
                        "Round running with active multiplier (${effectiveScreenMap.liveMultiplier?.let { "${it}x" } ?: "in flight"}) — waiting for crash before next bet"
                    } else {
                        "Round ended — waiting for confirmed betting window"
                    }
                    repository.log(LogCategory.SKIP, lockMsg)
                    callbackOutcome = false to lockMsg
                    return@withLock
                }

                val nowMs = effectiveScreenMap.timestampMs.takeIf { it > 0L }
                    ?: map.timestampMs.takeIf { it > 0L }
                    ?: scheduler?.currentTimeMs()
                    ?: System.currentTimeMillis()
                clearStaleBetLockIfNeeded(effectiveScreenMap, nowMs)
                val roundKey = computeRoundKey(effectiveScreenMap)
                if (!isManualTrigger && evaluatedSignalOwnership != null) {
                    val customCheckList = evaluatedCustomStrategies ?: repository.getCustomStrategies()
                    val ownershipError = validateSignalOwnershipBeforeExecution(
                        ownership = evaluatedSignalOwnership,
                        currentGameId = currentScreenGameId,
                        currentRoundKey = roundKey,
                        currentRoundEpochId = roundEpochCounter,
                        currentSessionGen = currentSessionGen,
                        nowMs = nowMs,
                        windowExpiryMs = config.bettingWindowExpiryMs,
                        customStrategies = customCheckList,
                        legacyRules = rules
                    )
                    if (ownershipError != null) {
                        if (_state.value.betLifecycleState == BetLifecycleState.SIGNAL_CONFIRMED) {
                            transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                        }
                        repository.log(LogCategory.SKIP, ownershipError)
                        callbackOutcome = false to ownershipError
                        return@withLock
                    }
                }
                val allowCleanOpenOverride = consecutiveCleanOpenIdleScans >= 2 &&
                    effectiveScreenMap.phase == GamePhase.BETTING_OPEN &&
                    effectiveScreenMap.cancelButton == null &&
                    effectiveScreenMap.cashOutButton == null &&
                    effectiveScreenMap.liveMultiplier == null &&
                    activeBet == null &&
                    !hasConfirmedPendingBetForRound(roundKey, effectiveScreenMap) &&
                    !isBetActionPending
                clearStaleBetActionLocksIfTimedOut(nowMs)
                clearGhostBetLockIfIdle(
                    map = effectiveScreenMap,
                    nowMs = nowMs,
                    isManualTap = isManualTrigger,
                    preferredBetBounds = preferredBetBounds,
                    forceCleanOpenOverride = allowCleanOpenOverride
                )
                val updatedRoundPending = hasConfirmedPendingBetForRound(roundKey, effectiveScreenMap)
                val latestObservedCancelOrCashOut = scanAdvancedSinceEval &&
                    latestLiveMap != null &&
                    latestLiveMap !== map &&
                    latestLiveMap.timestampMs >= map.timestampMs &&
                    (latestLiveMap.cancelButton != null || latestLiveMap.cashOutButton != null)
                val curLifecycle = _state.value.betLifecycleState
                val confirmedRunningBet = activeBet != null ||
                    updatedRoundPending ||
                    effectiveScreenMap.cancelButton != null ||
                    effectiveScreenMap.cashOutButton != null ||
                    latestObservedCancelOrCashOut ||
                    isBetActionPending
                val lockAgeInExecuteMs = elapsedSinceTimestamp(lockedAtMs, nowMs)
                val tapAgeInExecuteMs = elapsedSinceTimestamp(lastBetTapAtEventMs, nowMs)
                val recentTapDebounce = !isManualTrigger &&
                    !allowCleanOpenOverride &&
                    lastBetTapRoundKey == roundKey &&
                    lastBetTapAtEventMs > 0L &&
                    tapAgeInExecuteMs < 800L
                val recentLockDebounce = !isManualTrigger &&
                    !allowCleanOpenOverride &&
                    lockedRoundKey == roundKey &&
                    lockedAtMs > 0L &&
                    lockAgeInExecuteMs < 800L
                if (!confirmedRunningBet && !recentTapDebounce && !recentLockDebounce) {
                    lockedRoundKey = null
                    lockedAtMs = 0L
                    lastBetTapRoundKey = null
                    lastBetTapAtEventMs = 0L
                    roundBetAcceptedSignatures.remove(roundKey)
                }
                val hasActiveOrCurrentPending = confirmedRunningBet || recentTapDebounce || recentLockDebounce
                if (hasActiveOrCurrentPending) {
                    if (curLifecycle == BetLifecycleState.SIGNAL_CONFIRMED) {
                        transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                    }
                    val msg = if (updatedRoundPending && activeBet == null) {
                        "Bet outcome unverified / pending settlement for current round — blocking duplicate bet"
                    } else if (recentTapDebounce && !confirmedRunningBet) {
                        "Bet already attempted for this round"
                    } else {
                        "Bet already active for this round"
                    }
                    if (!isManualTrigger) {
                        repository.log(LogCategory.SKIP, msg, "round=$roundKey phase=${effectiveScreenMap.phase}")
                    }
                    callbackOutcome = false to msg
                    return@withLock
                }

                val canReusePreEvaluatedSignal = manualOverrideDecision == null &&
                    evaluatedDecision != null &&
                    evaluatedProgress != null &&
                    (evaluatedRoundKey == null || evaluatedRoundKey == roundKey) &&
                    (evaluatedSessionGeneration == null || evaluatedSessionGeneration == currentSessionGen)

                val customStrategiesList: List<com.example.data.model.CustomPatternStrategy>
                val decision: StrategyDecision
                val effectiveProgress: PatternProgress
                if (canReusePreEvaluatedSignal) {
                    customStrategiesList = evaluatedCustomStrategies ?: repository.getCustomStrategies()
                    decision = evaluatedDecision!!
                    effectiveProgress = evaluatedProgress!!
                } else {
                    customStrategiesList = evaluatedCustomStrategies ?: repository.getCustomStrategies()
                    val (_, evalGameTitle) = resolveSessionGameIdentity(effectiveScreenMap, updateLockIfGameWindow = false)
                    val evalResult = StrategyEvaluator.evaluateUnified(
                        config = config,
                        rules = rules,
                        customStrategies = customStrategiesList,
                        liveSamplesNewestFirst = liveCrashSamples.toList(),
                        consumedSignatures = consumedPatternSignatures,
                        sessionGameId = currentScreenGameId,
                        sessionGameTitle = evalGameTitle,
                        nowMs = nowMs,
                        timeMatchedSignatures = lastTimeMatchedSignatures,
                        continuousRecoveryOwnerName = if (activeContinuousRecoveryOwner != null) {
                            activeContinuousRecoveryName ?: activeContinuousRecoveryOwner?.displayName
                        } else null
                    )
                    val resolvedDecision = customDecisionOverride ?: evalResult.decision
                    decision = if (manualOverrideDecision != null) {
                        manualOverrideDecision
                    } else if (
                        resolvedDecision.shouldBet &&
                        config.continuousRecoveryPinkAbove10x &&
                        config.bettingMode == BettingMode.USE_STRATEGY_RULES &&
                        config.afterLoss != AfterLossMode.KEEP &&
                        activeContinuousRecoveryOwner != null
                    ) {
                        resolvedDecision.copy(isContinuousRecovery = true)
                    } else {
                        resolvedDecision
                    }
                    effectiveProgress = customProgressOverride ?: evalResult.primaryProgress
                }

                val preSeqTapAgeMs = elapsedSinceTimestamp(lastBetTapAtEventMs, nowMs)
                val preSeqLockAgeMs = elapsedSinceTimestamp(lockedAtMs, nowMs)
                val activeRecentTap = !isManualTrigger &&
                    lastBetTapRoundKey == roundKey &&
                    effectiveScreenMap.phase == GamePhase.BETTING_OPEN &&
                    lastBetTapAtEventMs > 0L &&
                    preSeqTapAgeMs < 800L
                val activeRecentLock = lockedRoundKey == roundKey &&
                    lockedAtMs > 0L &&
                    preSeqLockAgeMs < 800L
                if (activeRecentTap || activeRecentLock || roundKey in roundBetAcceptedSignatures) {
                    if (_state.value.betLifecycleState == BetLifecycleState.SIGNAL_CONFIRMED) {
                        transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                    }
                    val msg = "Bet already attempted for this round"
                    if (!isManualTrigger) {
                        repository.log(LogCategory.SKIP, msg, "round=$roundKey strategy=${decision.triggeredRuleName}")
                    }
                    callbackOutcome = false to msg
                    return@withLock
                }

                if (!isManualTrigger && _state.value.betLifecycleState == BetLifecycleState.WAITING_FOR_SIGNAL) {
                    transitionBetLifecycle(BetLifecycleState.SIGNAL_CONFIRMED)
                }
                transitionBetLifecycle(BetLifecycleState.BET_REQUESTED)

                val effectiveBaseAtBet = resolveEffectiveBaseStake(config)
                val stake = progressionLock.withLock {
                    val auth = repository.getAuthoritativeProgression(effectiveBaseAtBet)
                    StakeCalculator.resolveAuthoritativeRecovery(
                        config = config,
                        progression = auth,
                        hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
                    ).targetStake
                }
                val safetyErr = validateBalanceAndStakeSafety(
                    config = config,
                    proposedStake = stake,
                    liveBalance = effectiveScreenMap.balance,
                    checkBalance = effectiveScreenMap.gameWindowFound
                )
                if (safetyErr != null) {
                    transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                    safetyStopReasonToTrigger = safetyErr
                    callbackOutcome = false to "Stopped (Safety): $safetyErr"
                    return@withLock
                }
                val todayProfit = repository.getTodayProfit()
                val balanceBefore = effectiveScreenMap.balance ?: map.balance

                if (isManualTrigger || roundKey != lastBetTapRoundKey) {
                    driver?.clearDebounceGroup("bet")
                }
                // ACO runs independently in the background and never blocks bet execution.
                val currentAcoSnap = autoCashOutManager.currentSnapshot()
                val verifiedAcoStateForSeq = when {
                    effectiveScreenMap.autoCashOutState != SwitchState.UNREADABLE -> effectiveScreenMap.autoCashOutState
                    currentAcoSnap != null && currentAcoSnap.detectedState != SwitchState.UNREADABLE -> currentAcoSnap.detectedState
                    else -> SwitchState.UNREADABLE
                }
                val verifiedAcoTargetForSeq = effectiveScreenMap.autoCashOutTarget
                    ?: currentAcoSnap?.verifiedTarget
                shouldResumeAcoAfterBet = config.gameAutoCashOutEnabled &&
                    _state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY
                isBetActionPending = true
                betActionPendingSinceMs = System.currentTimeMillis()
                betActionClaimedHere = true
                lastBetSequenceStartEventTimeMs = maxOf(lastBetSequenceStartEventTimeMs, map.timestampMs)
                val betBudgetStartAtMs = executionClockMs()
                try {
                    val result = seq.execute(
                        config = config,
                        stake = stake,
                        isRunning = _state.value.isRunning,
                        hasActiveBet = activeBet != null || hasConfirmedPendingBetForRound(roundKey, effectiveScreenMap),
                        handLockedForRound = lockedRoundKey == roundKey && hasConfirmedPendingBetForRound(roundKey, effectiveScreenMap),
                        todayProfit = todayProfit,
                        decision = decision,
                        isManualTrigger = isManualTrigger,
                        preferredBetBounds = preferredBetBounds,
                        signalDetectedAtMs = detectedAtMs,
                        executionRequestedAtMs = requestedAtMs,
                        ownershipAcquiredAtMs = betBudgetStartAtMs,
                        onTapDispatched = {
                            transitionBetLifecycle(BetLifecycleState.BET_DISPATCHED)
                        },
                        authoritativeProgressionProvider = {
                            val fallbackBase = resolveEffectiveBaseStake(config)
                            repository.getAuthoritativeProgression(fallbackBase)
                        },
                        hasContinuousRecoveryOwnerProvider = { activeContinuousRecoveryOwner != null },
                        onRecoveryStageChanged = { stage -> transitionRecoveryStage(stage) },
                        signalQualifiedAtMs = qualifiedAtMs,
                        ownershipRequestedAtMs = ownershipRequestedAtMs,
                        gameId = currentScreenGameId,
                        sessionPackage = map.packageName,
                        sessionGeneration = currentSessionGen,
                        preparedAutoCashOutState = verifiedAcoStateForSeq,
                        preparedAutoCashOutTarget = verifiedAcoTargetForSeq,
                        isRoundTransitionLocked = postCashOutFlightActive || (postCashOutRoundEndedAwaitingOpen && effectiveScreenMap.phase != GamePhase.BETTING_OPEN),
                        preEditWaitMs = preEditWaitMs
                    )
                    lastBetExecutionTimings = result.timings

                    val executedStake = result.stakeWanted.takeIf { it.isFinite() && it > 0.0 } ?: stake
                    val parsedReadBack = AccessibilityController.parseNumericValue(result.stakeReadBack)
                    val verifiedStake = if (parsedReadBack != null &&
                        kotlin.math.abs(parsedReadBack - executedStake) <= config.stakeTolerance
                    ) {
                        StakeCalculator.roundCurrency(parsedReadBack)
                    } else {
                        executedStake
                    }

                    val (versionAtBet, recoveryAfterSeq) = progressionLock.withLock {
                        val fallbackBase = resolveEffectiveBaseStake(config)
                        val latestAuth = repository.getAuthoritativeProgression(fallbackBase)
                        val latestResolved = StakeCalculator.resolveAuthoritativeRecovery(
                            config = config,
                            progression = latestAuth,
                            hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
                        )
                        latestAuth.version to latestResolved
                    }

                    val resolvedStrategyDbId = decision.strategyDbId
                        ?: effectiveProgress.strategyDbId
                        ?: customStrategiesList.firstOrNull { it.name == decision.triggeredRuleName }?.id
                    val resolvedCanonicalId = decision.canonicalStrategyId
                        ?: effectiveProgress.canonicalStrategyId
                        ?: customStrategiesList.firstOrNull { it.name == decision.triggeredRuleName }?.let {
                            com.example.data.model.ContinuousRecoveryTargets.resolveId(it)
                        }
                        ?: rules.firstOrNull { it.name == decision.triggeredRuleName }?.continuousRecoveryTargetId()

                    scanMutex.withLock {
                        if (result.confirmed) {
                            val placedAt = System.currentTimeMillis()
                            val betEventTimeMs = (scheduler?.lastScreenMap?.timestampMs ?: map.timestampMs).takeIf { it > 0L } ?: placedAt
                            lastRoundCashOutStageOverride = null
                            synchronized(timedStateLock) {
                                timedCashOutInvalidatedSignatures.remove(roundKey)
                            }
                            invalidateTimedCashOut("New bet confirmed for round", markSignatureInvalid = false)
                            if (effectiveProgress.triggerSignature.isNotBlank()) {
                                consumedPatternSignatures.add(effectiveProgress.triggerSignature)
                                repository.saveConsumedTriggerSignature(effectiveProgress.triggerSignature)
                            }
                            val confirmBal = scheduler?.lastScreenMap?.balance
                            val confirmAfterBal = if (confirmBal != null &&
                                (balanceBefore == null || confirmBal <= balanceBefore - verifiedStake + 0.05)
                            ) {
                                confirmBal
                            } else {
                                null
                            }
                            val confirmDeducted = balanceBefore != null &&
                                confirmBal != null &&
                                kotlin.math.abs((balanceBefore - verifiedStake) - confirmBal) <= stakeDeductionTolerance(verifiedStake)
                            activeBet = ActiveBetRecord(
                                roundSignature = roundKey,
                                stake = verifiedStake,
                                targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
                                strategyName = decision.triggeredRuleName,
                                placedAtMs = placedAt,
                                balanceBeforeBet = balanceBefore,
                                balanceAfterConfirm = confirmAfterBal,
                                latestObservedBalance = confirmBal ?: balanceBefore,
                                balanceDeductedConfirmed = confirmDeducted,
                                autoCashOutStateAtBet = result.verifiedAutoCashOutState,
                                autoCashOutTargetAtBet = result.verifiedAutoCashOutTarget,
                                strategyDbId = resolvedStrategyDbId,
                                canonicalStrategyId = resolvedCanonicalId,
                                createdAtMs = betEventTimeMs,
                                roundEpochId = roundEpochCounter,
                                isTapUncertain = false,
                                baseStakeAtBet = effectiveBaseAtBet,
                                afterLossModeAtBet = config.afterLoss,
                                addAmountAtBet = config.addAmount,
                                stopAfterLossesAtBet = config.stopAfterLosses,
                                resetAfterWinAtBet = config.resetAfterWin,
                                continuousRecoveryEnabledAtBet = config.continuousRecoveryPinkAbove10x,
                                timedAutoCashOutEnabledAtBet = config.timedAutoCashOutEnabled,
                                gameId = currentScreenGameId,
                                progressionVersionAtBet = versionAtBet
                            )
                            latestConfirmedBetEpoch = maxOf(latestConfirmedBetEpoch, roundEpochCounter)
                            betAttemptLedger.beginAttempt(
                                roundKey = roundKey,
                                roundEpochId = roundEpochCounter,
                                gameId = currentScreenGameId,
                                stakeWanted = verifiedStake,
                                stakePlacedActual = verifiedStake,
                                nowMs = placedAt
                            )
                            roundBetAcceptedSignatures.add(roundKey)
                            lockedRoundKey = roundKey
                            lockedAtMs = placedAt
                            lastBetTapRoundKey = roundKey
                            lastBetTapAtEventMs = maxOf(lastBetTapAtEventMs, scheduler?.lastScreenMap?.timestampMs ?: map.timestampMs)
                            consecutiveCleanOpenIdleScans = 0
                            consecutiveCleanOpenIdleRoundKey = ""
                            preTapRetryRoundKey = null
                            preTapRetryCount = 0
                            sawCancelOrFlightAfterBet = false
                            sawFlightOrCrashAfterBet = false
                            transitionBetLifecycle(BetLifecycleState.BET_CONFIRMED)
                            transitionBetLifecycle(BetLifecycleState.WAITING_FOR_RESULT)
                            if (recoveryAfterSeq.isRecoveryActive) {
                                transitionRecoveryStage(RecoveryStageState.BET_PLACED_WITH_RECOVERY_STAKE)
                            }
                            markRuleTriggeredIfNeeded(rules, decision.triggeredRuleName, placedAt)
                            persistSnapshotAfterChange(config, map, placedAt)
                            _state.update {
                                it.copy(
                                    handState = FloatingHandState.LOCKED,
                                    handStatusText = "Locked",
                                    handAction = BetHandAction.BET,
                                    roundTransitionStage = RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT,
                                    cashOutHandStage = if (config.timedAutoCashOutEnabled) {
                                        CashOutHandStage.WAITING_FOR_ACTIVE_FLIGHT
                                    } else {
                                        it.cashOutHandStage
                                    },
                                    statusLine = "Bet placed ${StakeCalculator.formatStake(verifiedStake)}"
                                )
                            }
                            scheduler?.setBurstMode(false)
                            callbackOutcome = true to result.reason
                        } else {
                            if (result.tapDispatched) {
                                scheduler?.setBurstMode(false)
                                val uncertainAt = System.currentTimeMillis()
                                val uncertainEventTimeMs = (scheduler?.lastScreenMap?.timestampMs ?: map.timestampMs).takeIf { it > 0L } ?: uncertainAt
                                // Do NOT consume trigger signature on unconfirmed/uncertain tap — only after confirmed acceptance.
                                val confirmScanPhase = scheduler?.lastScreenMap?.phase
                                val tapTimedOutInFlight = confirmScanPhase == GamePhase.IN_FLIGHT ||
                                    confirmScanPhase == GamePhase.CRASHED ||
                                    result.reason.contains("stage out", ignoreCase = true)
                                if (tapTimedOutInFlight) {
                                    previousPhase = GamePhase.IN_FLIGHT
                                    sawFlightOrCrashAfterBet = true
                                }
                                roundBetAcceptedSignatures.add(roundKey)
                                lastBetTapRoundKey = roundKey
                                lastBetTapAtEventMs = maxOf(lastBetTapAtEventMs, scheduler?.lastScreenMap?.timestampMs ?: map.timestampMs)
                                consecutiveCleanOpenIdleScans = 0
                                consecutiveCleanOpenIdleRoundKey = ""
                                preTapRetryRoundKey = null
                                preTapRetryCount = 0
                                lockedRoundKey = roundKey
                                lockedAtMs = uncertainAt
                                betAttemptLedger.beginAttempt(
                                    roundKey = roundKey,
                                    roundEpochId = roundEpochCounter,
                                    gameId = currentScreenGameId,
                                    stakeWanted = verifiedStake,
                                    stakePlacedActual = verifiedStake,
                                    nowMs = uncertainAt
                                )
                                upsertPendingBet(
                                    ActiveBetRecord(
                                        roundSignature = roundKey,
                                        stake = verifiedStake,
                                        targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
                                        strategyName = decision.triggeredRuleName,
                                        placedAtMs = uncertainAt,
                                        balanceBeforeBet = balanceBefore,
                                        autoCashOutStateAtBet = result.verifiedAutoCashOutState,
                                        autoCashOutTargetAtBet = result.verifiedAutoCashOutTarget,
                                        strategyDbId = resolvedStrategyDbId,
                                        canonicalStrategyId = resolvedCanonicalId,
                                        createdAtMs = uncertainEventTimeMs,
                                        roundEpochId = roundEpochCounter,
                                        isTapUncertain = true,
                                        awaitingDelayedCrashRead = tapTimedOutInFlight,
                                        canClaimScreenBanner = true,
                                        baseStakeAtBet = effectiveBaseAtBet,
                                        afterLossModeAtBet = config.afterLoss,
                                        addAmountAtBet = config.addAmount,
                                        stopAfterLossesAtBet = config.stopAfterLosses,
                                        resetAfterWinAtBet = config.resetAfterWin,
                                        continuousRecoveryEnabledAtBet = config.continuousRecoveryPinkAbove10x,
                                        timedAutoCashOutEnabledAtBet = config.timedAutoCashOutEnabled,
                                        gameId = currentScreenGameId,
                                        progressionVersionAtBet = versionAtBet
                                    )
                                )
                                if (recoveryAfterSeq.isRecoveryActive) {
                                    transitionRecoveryStage(RecoveryStageState.OUTCOME_PENDING_VERIFICATION)
                                }
                                persistSnapshotAfterChange(config, map, uncertainAt)
                                repository.log(LogCategory.BET, "TAP_UNCERTAIN recorded for round $roundKey", "Bet tap dispatched but confirmation delayed; round locked against retry")
                            } else {
                                transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                                transitionRecoveryStage(
                                    if (recoveryAfterSeq.isRecoveryActive) {
                                        RecoveryStageState.RECOVERY_ACTIVE
                                    } else {
                                        RecoveryStageState.NO_RECOVERY_REQUIRED
                                    }
                                )
                                driver?.clearDebounceGroup("bet")
                            }
                            val stoppedByLimit = result.reason.startsWith("Stopped:")
                            if (stoppedByLimit) {
                                scheduler?.setBurstMode(false)
                                stop(result.reason.removePrefix("Stopped:").trim())
                            } else {
                                _state.update {
                                    it.copy(
                                        roundTransitionStage = if (result.tapDispatched) {
                                            RoundTransitionStage.BET_ACTIVE_AWAITING_RESULT
                                        } else {
                                            it.roundTransitionStage
                                        },
                                        statusLine = result.reason
                                    )
                                }
                                val canScheduleTransientRetry = !isManualTrigger &&
                                    !result.tapDispatched &&
                                    _state.value.isRunning &&
                                    decision.shouldBet &&
                                    !isTestCoroutineScope()
                                val attemptNum = if (canScheduleTransientRetry) {
                                    (if (preTapRetryRoundKey == roundKey) preTapRetryCount + 1 else 1)
                                } else {
                                    Int.MAX_VALUE
                                }
                                val retryingNow = canScheduleTransientRetry && attemptNum <= 3
                                if (retryingNow) {
                                    scheduler?.setBurstMode(true)
                                    preTapRetryRoundKey = roundKey
                                    preTapRetryCount = attemptNum
                                    repository.log(
                                        LogCategory.BET,
                                        "Retrying non-dispatched bet (attempt $attemptNum/3)",
                                        "round=$roundKey reason=${result.reason}"
                                    )
                                    scope.launch {
                                        kotlinx.coroutines.delay(120L)
                                        if (_state.value.isRunning && activeBet == null && !isBetActionPending && !isBetExecutionQueuedOrRunning) {
                                            val retryScan = scheduler?.runScan(
                                                ScanReason.PRE_BET_S2,
                                                preferredBetBounds,
                                                activeCashOutScanBounds()
                                            )
                                            if (retryScan != null && retryScan.phase == GamePhase.BETTING_OPEN) {
                                                processScreenMap(retryScan, allowAutoBet = true)
                                            }
                                        }
                                    }
                                } else {
                                    scheduler?.setBurstMode(false)
                                    if (!result.tapDispatched && decision.shouldBet &&
                                        result.reason != "Engine is paused" &&
                                        result.reason != "Bet already active for this round"
                                    ) {
                                        recordNoBetAttempt(
                                            roundKey = roundKey,
                                            reason = result.reason,
                                            crashMult = null,
                                            targetMult = config.cashOutTarget.coerceAtLeast(1.01),
                                            siteUrl = map.siteUrl,
                                            timestampMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            }
                            callbackOutcome = false to result.reason
                        }
                    }
                } finally {
                    isBetActionPending = false
                    betActionPendingSinceMs = 0L
                    betActionClaimedHere = false
                    if (activeBet == null && !hasPendingBetForRound(roundKey)) {
                        val lifecycleAfter = _state.value.betLifecycleState
                        if (lifecycleAfter == BetLifecycleState.SIGNAL_CONFIRMED ||
                            lifecycleAfter == BetLifecycleState.BET_REQUESTED ||
                            lifecycleAfter == BetLifecycleState.BET_DISPATCHED
                        ) {
                            transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("BetManagerEngine", "Unexpected error during bet execution", e)
            isBetActionPending = false
            betActionPendingSinceMs = 0L
            betActionClaimedHere = false
            if (activeBet == null) {
                val lifecycleNow = _state.value.betLifecycleState
                if (lifecycleNow == BetLifecycleState.SIGNAL_CONFIRMED ||
                    lifecycleNow == BetLifecycleState.BET_REQUESTED ||
                    lifecycleNow == BetLifecycleState.BET_DISPATCHED
                ) {
                    transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                }
            }
            runCatching {
                repository.log(
                    LogCategory.ERROR,
                    "Bet execution error recovered cleanly",
                    e.message ?: e::class.java.simpleName
                )
            }
            _state.update { it.copy(statusLine = "Bet aborted safely — waiting for next window") }
            callbackOutcome = false to "Bet interrupted — waiting for next round"
        } finally {
            if (betActionClaimedHere || priorityClaimedHere) {
                isBetActionPending = false
                betActionPendingSinceMs = 0L
                isBetExecutionQueuedOrRunning = false
                betExecutionQueuedSinceMs = 0L
            }
            if (priorityClaimedHere) {
                releaseBetExecutionPriority()
            }
        }
        val stopReason = safetyStopReasonToTrigger
        if (stopReason != null) {
            triggerFailClosedSafetyStop(stopReason)
        } else if (!sessionIntentionallyStopped && !repository.isAppExited()) {
            val acoEnabledNow = (evaluatedConfig?.gameAutoCashOutEnabled ?: _state.value.gameAutoCashOutEnabled)
            if (acoEnabledNow) {
                ensureAcoMonitorRunning()
            }
            if (shouldResumeAcoAfterBet) {
                acoPriorityRequested.set(true)
                maybeScheduleProactiveAutoCashOutConfig(
                    map = scheduler?.lastScreenMap ?: map,
                    knownConfig = null,
                    preferredBounds = preferredBetBounds ?: activeTargetBounds() ?: map.betButton?.bounds,
                    ignoreThrottle = true
                )
            }
        }
        callbackOutcome?.let { (ok, msg) -> onResult?.invoke(ok, msg) }
    }

    private suspend fun executeDirectCoordinateOrButtonClick(
        betButton: com.example.service.UiTarget?,
        fallbackBounds: RectBounds,
        map: ScreenMap,
        strategyName: String,
        isManualTrigger: Boolean = true,
        signalDetectedAtMs: Long = -1L,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        if (map.phase != GamePhase.BETTING_OPEN) {
            val reason = "Phase is ${map.phase.name}, betting not open"
            _state.update { it.copy(statusLine = reason) }
            onResult?.invoke(false, reason)
            return
        }
        executeBetForMap(
            map = map,
            manualOverrideDecision = StrategyDecision(true, strategyName, "Calibrated target tap"),
            isManualTrigger = isManualTrigger,
            preferredBetBounds = betButton?.bounds ?: fallbackBounds,
            signalDetectedAtMs = signalDetectedAtMs,
            executionRequestedAtMs = executionClockMs(),
            onResult = onResult
        )
    }

    private suspend fun markRuleTriggeredIfNeeded(
        rules: List<com.example.data.model.StrategyRule>,
        triggeredRuleName: String?,
        nowMs: Long
    ) {
        if (triggeredRuleName.isNullOrBlank()) return
        val matched = rules.firstOrNull {
            it.enabled && it.cooldownSeconds > 0 && it.name == triggeredRuleName
        } ?: return
        repository.updateRule(matched.copy(lastTriggeredAtMs = nowMs))
    }

    private fun stakeDeductionTolerance(stake: Double): Double = if (stake >= 1.0) 0.5 else 0.05

    private fun enrichBetWithScreenEvidence(
        bet: ActiveBetRecord?,
        map: ScreenMap,
        allowOutcomeBanners: Boolean = true,
        allowBalance: Boolean = true
    ): ActiveBetRecord? {
        if (bet == null) return null
        val updatedCashMult = if (allowOutcomeBanners) (map.cashedOutMultiplier ?: bet.observedCashOutMultiplier) else bet.observedCashOutMultiplier
        val updatedWinAmt = if (allowOutcomeBanners) (map.winBannerAmount ?: bet.observedWinAmount) else bet.observedWinAmount
        val validMapBal = validBalanceObservation(map.balance)
        val updatedBal = if (allowBalance) (validMapBal ?: bet.latestObservedBalance) else bet.latestObservedBalance
        val exactStakeDropObserved = allowBalance &&
            bet.balanceBeforeBet != null &&
            updatedBal != null &&
            kotlin.math.abs((bet.balanceBeforeBet - bet.stake) - updatedBal) <= stakeDeductionTolerance(bet.stake)
        val canCaptureConfirmBal = allowBalance &&
            validMapBal != null &&
            (
                ((map.cancelButton != null || map.cashOutButton != null) &&
                    (bet.balanceBeforeBet == null || validMapBal <= bet.balanceBeforeBet - bet.stake + 0.05)) ||
                    exactStakeDropObserved
                )
        val updatedAfterConfirm = bet.balanceAfterConfirm ?: if (canCaptureConfirmBal) validMapBal else null
        val deductedInBal = bet.balanceDeductedConfirmed || exactStakeDropObserved
        return bet.copy(
            observedCashOutMultiplier = updatedCashMult,
            observedWinAmount = updatedWinAmt,
            latestObservedBalance = updatedBal,
            balanceAfterConfirm = updatedAfterConfirm,
            balanceDeductedConfirmed = deductedInBal
        )
    }

    private data class VerifiedSettlementOutcome(
        val won: Boolean?,
        val profitDelta: Double,
        val effectiveTarget: Double,
        val reason: String,
        val isNoBet: Boolean = false
    )

    private suspend fun recordNoBetAttempt(
        roundKey: String,
        reason: String,
        crashMult: Double?,
        targetMult: Double,
        siteUrl: String,
        timestampMs: Long,
        explicitRoundId: String? = null
    ) {
        if (explicitRoundId == null && lastNoBetRecordedRoundKey == roundKey) {
            return
        }
        if (explicitRoundId == null) {
            lastNoBetRecordedRoundKey = roundKey
        }
        val rowId = explicitRoundId ?: "NB-${++noBetCounter}"
        val writeRes = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = rowId,
                timestampMs = timestampMs,
                crashMultiplier = crashMult ?: 0.0,
                stakePlaced = null,
                targetMultiplier = targetMult.coerceAtLeast(1.01),
                won = null,
                profitDelta = 0.0,
                strategyName = "NO BET",
                siteName = siteUrl
            )
        )
        repository.log(
            LogCategory.RESULT,
            "NO BET — $reason (${writeRes.status})",
            "Stake unchanged at ${StakeCalculator.formatStake(_state.value.currentStake)}"
        )
        _state.update {
            it.copy(statusLine = "NO BET: $reason")
        }
    }

    private fun resolveVerifiedOutcome(
        bet: ActiveBetRecord,
        crashMult: Double,
        latestMap: ScreenMap,
        crashKnown: Boolean = true,
        timedAutoCashOutEnabled: Boolean = false,
        gameAutoCashOutEnabled: Boolean = false,
        executedTimedOrManualCashOut: Boolean = false,
        allowNoBetOnUnconfirmedTimeout: Boolean = false
    ): VerifiedSettlementOutcome {
        val isLatestPending = pendingSettlementBets.lastOrNull()?.roundSignature == bet.roundSignature
        val allowBannerOnEval = (bet.roundSignature == activeBet?.roundSignature &&
            latestMap.phase != GamePhase.UNKNOWN &&
            latestMap.cashOutButton == null &&
            latestMap.cancelButton == null) ||
            (isLatestPending && bet.canClaimScreenBanner && activeBet?.let { sawFlightOrCrashAfterBet } != true)
        val hasNewerConfirmedBet = bet.roundEpochId < latestConfirmedBetEpoch
        val allowBalanceOnEval = bet.roundSignature == activeBet?.roundSignature ||
            (activeBet == null &&
                !hasNewerConfirmedBet &&
                bet.roundEpochId >= (roundEpochCounter - 1L) &&
                (isLatestPending || pendingSettlementBets.size <= 1))
        val enriched = enrichBetWithScreenEvidence(
            bet = bet,
            map = latestMap,
            allowOutcomeBanners = allowBannerOnEval,
            allowBalance = allowBalanceOnEval
        )!!
        val obsCashMult = enriched.observedCashOutMultiplier
        val obsWinAmt = enriched.observedWinAmount
        val autoState = enriched.autoCashOutStateAtBet
        val autoTarget = enriched.autoCashOutTargetAtBet
        val effectiveAutoState = if (autoState != SwitchState.UNREADABLE) autoState else latestMap.autoCashOutState
        val effectiveAutoTarget = autoTarget
            ?: latestMap.autoCashOutTarget
            ?: (if (gameAutoCashOutEnabled) _state.value.gameAutoCashOutVerifiedTarget ?: _state.value.gameAutoCashOutTarget else null)
            ?: bet.targetMultiplier.takeIf { effectiveAutoState == SwitchState.ON }
        val balBefore = validBalanceObservation(enriched.balanceBeforeBet)
        val balAfterConfirm = validBalanceObservation(enriched.balanceAfterConfirm)
        val balNow = validBalanceObservation(enriched.latestObservedBalance)
        val liveBalNow = if (allowBalanceOnEval) validBalanceObservation(latestMap.balance) else null
        val postBal = liveBalNow ?: balNow
        val dedTol = stakeDeductionTolerance(bet.stake)
        val stakeDeductedInBal = balBefore != null && balNow != null &&
            kotlin.math.abs((balBefore - bet.stake) - balNow) <= dedTol
        val stakeDeductionMissingPayout = postBal != null && (
            (balBefore != null &&
                kotlin.math.abs((balBefore - bet.stake) - postBal) <= dedTol) ||
                (balAfterConfirm != null &&
                    (balBefore == null || balAfterConfirm <= balBefore - bet.stake + 0.05) &&
                    postBal <= balAfterConfirm + 0.05)
            )
        val tapProvenAccepted = !bet.isTapUncertain ||
            enriched.balanceDeductedConfirmed ||
            balAfterConfirm != null ||
            obsCashMult != null ||
            obsWinAmt != null ||
            stakeDeductedInBal ||
            (balBefore != null && balNow != null && (balNow - balBefore) > 0.05)
        val tapDisprovedUnplaced = bet.isTapUncertain &&
            !tapProvenAccepted &&
            latestMap.cancelButton == null &&
            latestMap.cashOutButton == null &&
            latestMap.phase != GamePhase.IN_FLIGHT &&
            balBefore != null &&
            postBal != null &&
            kotlin.math.abs(postBal - balBefore) <= 0.05

        if (tapDisprovedUnplaced) {
            return VerifiedSettlementOutcome(
                won = null,
                profitDelta = 0.0,
                effectiveTarget = bet.targetMultiplier,
                reason = "Unconfirmed tap with unchanged balance — no bet placed",
                isNoBet = true
            )
        }

        fun plausible(x: Double) = !crashKnown || crashMult + 0.02 >= x

        if (obsCashMult != null && plausible(obsCashMult)) {
            if (stakeDeductionMissingPayout) {
                return VerifiedSettlementOutcome(
                    won = null,
                    profitDelta = 0.0,
                    effectiveTarget = obsCashMult,
                    reason = "Cashout ${StakeCalculator.formatStake(obsCashMult)}x observed; awaiting balance payout reflection"
                )
            }
            val profit = obsWinAmt?.let { it - bet.stake } ?: (bet.stake * (obsCashMult - 1.0))
            return VerifiedSettlementOutcome(
                won = true,
                profitDelta = profit,
                effectiveTarget = obsCashMult,
                reason = "Verified cashout ${StakeCalculator.formatStake(obsCashMult)}x"
            )
        }
        if (obsWinAmt != null && obsWinAmt > bet.stake && plausible((obsWinAmt / bet.stake).coerceAtLeast(1.01))) {
            val effTarget = (obsWinAmt / bet.stake).coerceAtLeast(1.01)
            if (stakeDeductionMissingPayout) {
                return VerifiedSettlementOutcome(
                    won = null,
                    profitDelta = 0.0,
                    effectiveTarget = effTarget,
                    reason = "Win banner observed; awaiting balance payout reflection"
                )
            }
            val profit = obsWinAmt - bet.stake
            return VerifiedSettlementOutcome(
                won = true,
                profitDelta = profit,
                effectiveTarget = effTarget,
                reason = "Verified win banner +${StakeCalculator.formatStake(profit)}"
            )
        }
        if (tapProvenAccepted && crashKnown && effectiveAutoState == SwitchState.ON &&
            effectiveAutoTarget != null && effectiveAutoTarget >= 1.01
        ) {
            val won = crashMult >= effectiveAutoTarget
            val awaitingBalancePayout = won && stakeDeductionMissingPayout
            if (awaitingBalancePayout) {
                return VerifiedSettlementOutcome(
                    won = null,
                    profitDelta = 0.0,
                    effectiveTarget = effectiveAutoTarget,
                    reason = "Crash >= Auto Cash Out target ${StakeCalculator.formatStake(effectiveAutoTarget)}x; awaiting balance payout confirmation"
                )
            }
            if (!won) {
                val balanceConfirmedNoDeduction = bet.isTapUncertain &&
                    balBefore != null && postBal != null &&
                    kotlin.math.abs(balBefore - postBal) <= 0.05 && bet.stake > 0.05
                val lossAllowed = !bet.isTapUncertain ||
                    stakeDeductedInBal || balAfterConfirm != null || enriched.balanceDeductedConfirmed
                if (!lossAllowed || balanceConfirmedNoDeduction) {
                    return VerifiedSettlementOutcome(
                        won = null,
                        profitDelta = 0.0,
                        effectiveTarget = effectiveAutoTarget,
                        reason = "Crash < Auto Cash Out target ${StakeCalculator.formatStake(effectiveAutoTarget)}x without stake deduction confirmation — awaiting verification"
                    )
                }
            }
            val profit = if (won) bet.stake * (effectiveAutoTarget - 1.0) else -bet.stake
            return VerifiedSettlementOutcome(
                won = won,
                profitDelta = profit,
                effectiveTarget = effectiveAutoTarget,
                reason = "Verified via built-in Auto Cash Out ${StakeCalculator.formatStake(effectiveAutoTarget)}x"
            )
        }
        if (balAfterConfirm != null && balNow != null && (balNow - balAfterConfirm) >= bet.stake * 1.01 &&
            plausible(((balNow - balAfterConfirm) / bet.stake).coerceAtLeast(1.01))
        ) {
            val payout = balNow - balAfterConfirm
            val profit = payout - bet.stake
            val effTarget = (payout / bet.stake).coerceAtLeast(1.01)
            return VerifiedSettlementOutcome(
                won = true,
                profitDelta = profit,
                effectiveTarget = effTarget,
                reason = "Verified balance payout +${StakeCalculator.formatStake(profit)}"
            )
        }
        if (balBefore != null && balNow != null && (balNow - balBefore) > 0.05 &&
            plausible(((bet.stake + (balNow - balBefore)) / bet.stake).coerceAtLeast(1.01))
        ) {
            val profit = balNow - balBefore
            val effTarget = ((bet.stake + profit) / bet.stake).coerceAtLeast(1.01)
            return VerifiedSettlementOutcome(
                won = true,
                profitDelta = profit,
                effectiveTarget = effTarget,
                reason = "Verified balance gain +${StakeCalculator.formatStake(profit)}"
            )
        }
        if ((crashKnown || enriched.observedCrashMultiplier != null) &&
            stakeDeductedInBal &&
            effectiveAutoState == SwitchState.OFF &&
            !executedTimedOrManualCashOut
        ) {
            return VerifiedSettlementOutcome(
                won = false,
                profitDelta = -bet.stake,
                effectiveTarget = bet.targetMultiplier,
                reason = "Verified stake loss via balance"
            )
        }
        if (tapProvenAccepted && crashKnown) {
            val balanceConfirmedNoDeduction = bet.isTapUncertain &&
                balBefore != null && postBal != null &&
                kotlin.math.abs(balBefore - postBal) <= 0.05 && bet.stake > 0.05
            val lossAllowed = !bet.isTapUncertain ||
                stakeDeductedInBal || balAfterConfirm != null || enriched.balanceDeductedConfirmed

            if (crashMult <= 1.00) {
                return if (lossAllowed && !balanceConfirmedNoDeduction) {
                    VerifiedSettlementOutcome(
                        won = false,
                        profitDelta = -bet.stake,
                        effectiveTarget = bet.targetMultiplier,
                        reason = "Instant crash 1.00x (verified stake deduction)"
                    )
                } else {
                    VerifiedSettlementOutcome(
                        won = null,
                        profitDelta = 0.0,
                        effectiveTarget = bet.targetMultiplier,
                        reason = "Instant crash 1.00x without stake deduction confirmation — awaiting verification"
                    )
                }
            }

            if (effectiveAutoState == SwitchState.OFF && !executedTimedOrManualCashOut) {
                if (lossAllowed && !balanceConfirmedNoDeduction) {
                    return VerifiedSettlementOutcome(
                        won = false,
                        profitDelta = -bet.stake,
                        effectiveTarget = bet.targetMultiplier,
                        reason = "Auto Cash Out OFF with no cashout at ${StakeCalculator.formatStake(crashMult)}x"
                    )
                } else {
                    return VerifiedSettlementOutcome(
                        won = null,
                        profitDelta = 0.0,
                        effectiveTarget = bet.targetMultiplier,
                        reason = "Auto Cash Out OFF at ${StakeCalculator.formatStake(crashMult)}x without balance deduction confirmation — awaiting settlement verification"
                    )
                }
            }
            if (timedAutoCashOutEnabled && !gameAutoCashOutEnabled && effectiveAutoState != SwitchState.ON && !executedTimedOrManualCashOut) {
                if (lossAllowed && !balanceConfirmedNoDeduction) {
                    return VerifiedSettlementOutcome(
                        won = false,
                        profitDelta = -bet.stake,
                        effectiveTarget = bet.targetMultiplier,
                        reason = "Timed Auto Cash Out did not execute before crash ${StakeCalculator.formatStake(crashMult)}x"
                    )
                } else {
                    return VerifiedSettlementOutcome(
                        won = null,
                        profitDelta = 0.0,
                        effectiveTarget = bet.targetMultiplier,
                        reason = "Timed Auto Cash Out unexecuted at ${StakeCalculator.formatStake(crashMult)}x without balance deduction confirmation — awaiting verification"
                    )
                }
            }
            if (effectiveAutoState == SwitchState.ON && effectiveAutoTarget == null && !executedTimedOrManualCashOut) {
                val effTarget = bet.targetMultiplier.coerceAtLeast(1.01)
                if (crashMult < effTarget && lossAllowed && !balanceConfirmedNoDeduction) {
                    return VerifiedSettlementOutcome(
                        won = false,
                        profitDelta = -bet.stake,
                        effectiveTarget = effTarget,
                        reason = "Crash ${StakeCalculator.formatStake(crashMult)}x < target ${StakeCalculator.formatStake(effTarget)}x (verified stake deduction)"
                    )
                }
            }
            if (executedTimedOrManualCashOut &&
                lossAllowed && !balanceConfirmedNoDeduction &&
                latestMap.phase != GamePhase.IN_FLIGHT &&
                (bet.roundEpochId < roundEpochCounter || !bet.awaitingDelayedCrashRead || crashMult < bet.targetMultiplier.coerceAtLeast(1.01))
            ) {
                return VerifiedSettlementOutcome(
                    won = false,
                    profitDelta = -bet.stake,
                    effectiveTarget = bet.targetMultiplier,
                    reason = "Cash Out unexecuted before crash ${StakeCalculator.formatStake(crashMult)}x (balance confirms stake loss)"
                )
            }
            if (!timedAutoCashOutEnabled && effectiveAutoState == SwitchState.UNREADABLE) {
                val effTarget = bet.targetMultiplier.coerceAtLeast(1.01)
                if (crashMult < effTarget && lossAllowed && !balanceConfirmedNoDeduction) {
                    return VerifiedSettlementOutcome(
                        won = false,
                        profitDelta = -bet.stake,
                        effectiveTarget = effTarget,
                        reason = "Crash ${StakeCalculator.formatStake(crashMult)}x < target ${StakeCalculator.formatStake(effTarget)}x (verified stake deduction)"
                    )
                }
                return VerifiedSettlementOutcome(
                    won = null,
                    profitDelta = 0.0,
                    effectiveTarget = effTarget,
                    reason = if (crashMult < effTarget) {
                        "Crash ${StakeCalculator.formatStake(crashMult)}x < target ${StakeCalculator.formatStake(effTarget)}x without stake deduction confirmation — awaiting verification"
                    } else {
                        "Crash ${StakeCalculator.formatStake(crashMult)}x >= target ${StakeCalculator.formatStake(effTarget)}x without cashout or payout confirmation — awaiting verified outcome"
                    }
                )
            }
        }
        val elapsedSincePendingMs = if (bet.createdAtMs > 0L) latestMap.timestampMs - bet.createdAtMs else 0L
        if (!crashKnown &&
            stakeDeductedInBal &&
            latestMap.phase != GamePhase.IN_FLIGHT &&
            bet.roundEpochId < roundEpochCounter &&
            (!bet.awaitingDelayedCrashRead || elapsedSincePendingMs >= 2_000L) &&
            elapsedSincePendingMs >= 0L
        ) {
            return VerifiedSettlementOutcome(
                won = false,
                profitDelta = -bet.stake,
                effectiveTarget = bet.targetMultiplier,
                reason = "Ended round stake deduction unrefunded in balance"
            )
        }
        return VerifiedSettlementOutcome(
            won = null,
            profitDelta = 0.0,
            effectiveTarget = bet.targetMultiplier,
            reason = "Outcome unverified (Auto Cash Out ${effectiveAutoState.name}, no cashout proof)"
        )
    }

    /**
     * Repairs the confirmed database row for a bet whose outcome was already applied to progression
     * (its signature is persisted) but whose round record is still missing or unconfirmed. Returns
     * true only when a confirmed row is known to exist, so callers never drop a pending settlement
     * before the win/loss has actually reached the daily record.
     */
    private suspend fun reconcileAppliedOutcomeRowIfMissing(
        bet: ActiveBetRecord,
        crashMult: Double,
        crashKnown: Boolean,
        latestMap: ScreenMap,
        config: StrategyConfig,
        siteUrl: String,
        timestampMs: Long
    ): Boolean {
        val roundId = resolveOrAssignRoundId(bet.roundSignature)
        val stored = try {
            repository.findRoundByRoundId(roundId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            repository.log(
                LogCategory.ERROR,
                "Round lookup failed while reconciling ${bet.roundSignature}",
                err.message ?: err.javaClass.simpleName
            )
            return false
        }
        if (stored?.won != null) return true
        val targetMult = bet.targetMultiplier.coerceAtLeast(1.01)
        val outcome = resolveVerifiedOutcome(
            bet = bet,
            crashMult = crashMult,
            latestMap = latestMap,
            crashKnown = crashKnown,
            timedAutoCashOutEnabled = bet.timedAutoCashOutEnabledAtBet ?: config.timedAutoCashOutEnabled,
            gameAutoCashOutEnabled = config.gameAutoCashOutEnabled,
            executedTimedOrManualCashOut = isSignatureCashedOut(bet.roundSignature)
        )
        val won = outcome.won
        if (won == null) {
            repository.log(
                LogCategory.RESULT,
                "Confirmed outcome row missing — awaiting re-verification",
                "round=$roundId sig=${bet.roundSignature} stake=${StakeCalculator.formatStake(bet.stake)} reason=${outcome.reason}"
            )
            return false
        }
        val profit = if (won) {
            if (outcome.profitDelta > 0.0) outcome.profitDelta else bet.stake * (targetMult - 1.0)
        } else {
            -bet.stake
        }
        val writeRes = try {
            repository.recordRoundWithStatus(
                RoundRecord(
                    roundId = roundId,
                    timestampMs = timestampMs,
                    crashMultiplier = if (crashKnown) crashMult else (stored?.crashMultiplier ?: 0.0),
                    stakePlaced = bet.stake,
                    targetMultiplier = targetMult,
                    won = won,
                    profitDelta = profit,
                    strategyName = (bet.strategyName ?: "Bet") + " (Reconciled)",
                    siteName = siteUrl
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            repository.log(
                LogCategory.ERROR,
                "Reconcile DB write failed for ${bet.roundSignature}",
                err.message ?: err.javaClass.simpleName
            )
            return false
        }
        repository.log(
            LogCategory.RESULT,
            "Reconciled missing ${if (won) "WIN" else "LOSS"} record (${writeRes.status})",
            "round=$roundId sig=${bet.roundSignature} prevWon=${writeRes.previousWon} newWon=$won " +
                "profit=${StakeCalculator.formatStake(profit)} reason=${outcome.reason}"
        )
        return writeRes.status != com.example.data.local.RoundWriteStatus.DUPLICATE_UNVERIFIED_SKIPPED
    }

    private suspend fun recordCurrentCrashAndSettle(
        crashMult: Double,
        siteUrl: String,
        config: StrategyConfig,
        latestMap: ScreenMap,
        recordTimestampMs: Long = System.currentTimeMillis(),
        settleBet: Boolean = true
    ) {
        roundCounter++
        val roundId = "R-$roundCounter"

        val currentScreenGameId = resolveScreenGameId(latestMap)
        val delayedPending = pendingSettlementBets.lastOrNull {
            it.awaitingDelayedCrashRead && betMatchesScreenGame(it, currentScreenGameId)
        }
        val activeMatching = activeBet?.takeIf { betMatchesScreenGame(it, currentScreenGameId) }
        val liveActiveInFlight = activeMatching != null &&
            latestMap.phase == GamePhase.IN_FLIGHT &&
            latestMap.cashOutButton != null
        val activeHasFlown = activeMatching != null &&
            !liveActiveInFlight &&
            (sawFlightOrCrashAfterBet || latestMap.phase == GamePhase.IN_FLIGHT || latestMap.phase == GamePhase.CRASHED)
        val bet = if (!settleBet) {
            null
        } else if (delayedPending != null && (activeMatching == null || !activeHasFlown)) {
            delayedPending
        } else if (liveActiveInFlight) {
            // A ribbon crash chip arriving while the active bet's live Cash Out button is visible
            // belongs to the previous round, not this airborne bet.
            null
        } else {
            activeMatching ?: pendingSettlementBets.lastOrNull {
                betMatchesScreenGame(it, currentScreenGameId) &&
                    (it.awaitingDelayedCrashRead ||
                        it.roundEpochId == roundEpochCounter ||
                        (it.roundEpochId == roundEpochCounter - 1L &&
                            it.observedCrashMultiplier == null &&
                            it.observedCashOutMultiplier == null &&
                            it.observedWinAmount == null &&
                            !isSignatureCashedOut(it.roundSignature) &&
                            (!it.isTapUncertain || it.balanceDeductedConfirmed || it.balanceAfterConfirm != null)))
            }
        }
        val targetMult = bet?.targetMultiplier?.coerceAtLeast(1.01) ?: config.cashOutTarget.coerceAtLeast(1.01)
        val hasConfirmedBet = bet != null
        val isSettlingActiveBet = bet != null && bet.roundSignature == activeBet?.roundSignature
        val roundSig = bet?.roundSignature ?: "OBS-$roundCounter"

        if (hasConfirmedBet) {
            if (isSettlingActiveBet) {
                invalidateTimedCashOut("Round crash/settlement arrived", markSignatureInvalid = true)
            }
            if (isStaleSupersededBet(bet)) {
                repository.log(
                    LogCategory.SKIP,
                    "Ignored stale/delayed settlement for superseded round $roundSig",
                    "betEpoch=${bet.roundEpochId}, latestSettledEpoch=$latestSettledBetEpoch, betVer=${bet.progressionVersionAtBet}, authVer=$authoritativeProgressionVersion"
                )
                if (isSettlingActiveBet || lockedRoundKey == roundSig) {
                    releaseBetLock()
                }
                removePendingBet(roundSig)
                settledBetSignatures.add(roundSig)
                persistSnapshotAfterChange(config, latestMap, recordTimestampMs)
                return
            }
            if (roundSig in settledBetSignatures || roundSig in outcomeAppliedSignatures) {
                // The outcome was already applied to progression, but its confirmed database row can
                // still be missing (write failed / process died between progression and persistence).
                // Reconcile before the pending bet is dropped so a detected win/loss cannot vanish.
                val rowConfirmed = if (roundSig in outcomeAppliedSignatures) {
                    reconcileAppliedOutcomeRowIfMissing(
                        bet = bet,
                        crashMult = crashMult,
                        crashKnown = true,
                        latestMap = latestMap,
                        config = config,
                        siteUrl = siteUrl,
                        timestampMs = recordTimestampMs
                    )
                } else {
                    true
                }
                if (!rowConfirmed) {
                    persistSnapshotAfterChange(config, latestMap, recordTimestampMs)
                    return
                }
                if (isSettlingActiveBet || lockedRoundKey == roundSig) {
                    releaseBetLock()
                }
                removePendingBet(roundSig)
                settledBetSignatures.add(roundSig)
                persistSnapshotAfterChange(config, latestMap, recordTimestampMs)
                return
            }
        }

        val executedTimedOrManualCashOut = bet != null && isSignatureCashedOut(bet.roundSignature)
        val outcome = if (bet != null) {
            resolveVerifiedOutcome(
                bet = bet,
                crashMult = crashMult,
                latestMap = latestMap,
                crashKnown = true,
                timedAutoCashOutEnabled = bet.timedAutoCashOutEnabledAtBet ?: config.timedAutoCashOutEnabled,
                gameAutoCashOutEnabled = config.gameAutoCashOutEnabled,
                executedTimedOrManualCashOut = executedTimedOrManualCashOut
            )
        } else {
            null
        }

        if (bet != null && outcome?.isNoBet == true) {
            recordNoBetAttempt(
                roundKey = roundSig,
                reason = outcome.reason,
                crashMult = crashMult,
                targetMult = targetMult,
                siteUrl = siteUrl,
                timestampMs = recordTimestampMs,
                explicitRoundId = resolveOrAssignRoundId(roundSig, roundId)
            )
            settledBetSignatures.add(roundSig)
            if (bet.roundEpochId > 0L) {
                lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, bet.roundEpochId)
            }
            if (isSettlingActiveBet) {
                releaseBetLock(clearTapTracking = true)
            } else {
                if (lockedRoundKey == roundSig) {
                    lockedRoundKey = null
                    lockedAtMs = 0L
                }
                if (lastBetTapRoundKey == roundSig) {
                    lastBetTapRoundKey = null
                    lastBetTapAtEventMs = 0L
                }
                roundBetAcceptedSignatures.remove(roundSig)
            }
            removePendingBet(roundSig)
            if (activeBet == null && pendingSettlementBets.none { it.isTapUncertain && it.roundEpochId >= roundEpochCounter }) {
                transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
            }
            persistSnapshotAfterChange(config, latestMap, recordTimestampMs)
            _state.update {
                it.copy(
                    latestCrashMultiplier = crashMult,
                    monitoredCrashCount = crashTracker.monitoredCrashCount,
                    recordedMultipliers = liveRecordedMultipliers.toList(),
                    statusLine = "NO BET (${outcome.reason})",
                    handState = if (activeBet == null) FloatingHandState.WAITING else it.handState,
                    handStatusText = if (activeBet == null) "Waiting" else it.handStatusText
                )
            }
            return
        }

        val stakePlaced: Double? = bet?.stake
        val hasWinBannerOrCashout = bet != null && (
            bet.observedCashOutMultiplier != null ||
                bet.observedWinAmount != null ||
                latestMap.cashedOutMultiplier != null ||
                latestMap.winBannerAmount != null
            )
        val tapProvenForLoss = bet != null && (!bet.isTapUncertain ||
            bet.balanceDeductedConfirmed ||
            bet.balanceAfterConfirm != null ||
            (bet.balanceBeforeBet != null && bet.latestObservedBalance != null &&
                kotlin.math.abs((bet.balanceBeforeBet - bet.stake) - bet.latestObservedBalance) <= stakeDeductionTolerance(bet.stake)))
        val actualWon = outcome?.won

        if (bet != null && actualWon == null) {
            settledBetSignatures.remove(roundSig)
            val allowBalNow = isSettlingActiveBet ||
                (activeBet == null && (
                    pendingSettlementBets.size <= 1 ||
                        bet.roundEpochId == roundEpochCounter ||
                        pendingSettlementBets.lastOrNull()?.roundSignature == bet.roundSignature
                    ))
            val updatedBal = if (allowBalNow) (validBalanceObservation(latestMap.balance) ?: bet.latestObservedBalance) else bet.latestObservedBalance
            val deductedConfirmed = bet.balanceDeductedConfirmed || (
                bet.balanceBeforeBet != null &&
                    updatedBal != null &&
                    kotlin.math.abs((bet.balanceBeforeBet - bet.stake) - updatedBal) <= stakeDeductionTolerance(bet.stake)
                )
            upsertPendingBet(
                bet.copy(
                    createdAtMs = if (bet.createdAtMs > 0L) bet.createdAtMs else (latestMap.timestampMs.takeIf { it > 0L } ?: recordTimestampMs),
                    awaitingDelayedCrashRead = false,
                    canClaimScreenBanner = true,
                    observedCrashMultiplier = crashMult,
                    latestObservedBalance = updatedBal,
                    balanceDeductedConfirmed = deductedConfirmed
                )
            )
            if (bet.roundEpochId > 0L) {
                lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, bet.roundEpochId)
            }
            if (isSettlingActiveBet) {
                releaseBetLock()
            } else if (lockedRoundKey == roundSig) {
                lockedRoundKey = null
                lockedAtMs = 0L
            }
            val currentRecovery = getAuthoritativeRecoveryState(config)
            if (currentRecovery.isRecoveryActive) {
                transitionRecoveryStage(RecoveryStageState.OUTCOME_PENDING_VERIFICATION)
            }
            repository.log(LogCategory.RESULT, "Bet outcome unverified at crash ${StakeCalculator.formatStake(crashMult)}x — keeping pending settlement", outcome?.reason ?: "no confirmation evidence")
            val pendingRoundId = resolveOrAssignRoundId(roundSig, roundId)
            val pendingWriteRes = repository.recordRoundWithStatus(
                RoundRecord(
                    roundId = pendingRoundId,
                    timestampMs = recordTimestampMs,
                    crashMultiplier = crashMult,
                    stakePlaced = if (bet.isTapUncertain && !tapProvenForLoss) null else bet.stake,
                    targetMultiplier = targetMult,
                    won = null,
                    profitDelta = 0.0,
                    strategyName = bet.strategyName ?: "Bet (Unverified)",
                    siteName = siteUrl
                )
            )
            repository.log(
                LogCategory.RESULT,
                "Unverified outcome persisted (${pendingWriteRes.status})",
                "round=$pendingRoundId sig=$roundSig prevWon=${pendingWriteRes.previousWon} balBefore=${bet.balanceBeforeBet} balNow=$updatedBal reason=${outcome?.reason ?: "no confirmation evidence"}"
            )
            persistSnapshotAfterChange(config, latestMap, recordTimestampMs)
            return
        }

        val betRoundId = if (bet != null) resolveOrAssignRoundId(roundSig, roundId) else roundId
        val resolvedWon = actualWon == true
        val profitDelta = if (bet != null) {
            if (resolvedWon) {
                val baseProfit = bet.stake * (targetMult - 1.0)
                if (outcome?.profitDelta != null && outcome.profitDelta > 0.0) outcome.profitDelta else baseProfit
            } else {
                -bet.stake
            }
        } else {
            0.0
        }

        if (bet != null) {
            val progression = applyOutcome(
                bet = bet,
                won = resolvedWon,
                actualProfit = if (outcome?.profitDelta != null && outcome.profitDelta > 0) outcome.profitDelta else null,
                targetMult = targetMult
            )
            if (!progression.wasApplied) {
                if (roundSig in outcomeAppliedSignatures) {
                    val reconciled = repository.recordRoundWithStatus(
                        RoundRecord(
                            roundId = betRoundId,
                            timestampMs = recordTimestampMs,
                            crashMultiplier = crashMult,
                            stakePlaced = stakePlaced,
                            targetMultiplier = targetMult,
                            won = actualWon,
                            profitDelta = profitDelta,
                            strategyName = bet.strategyName ?: "Live Observation",
                            siteName = siteUrl
                        )
                    )
                    repository.log(
                        LogCategory.RESULT,
                        "Reconciled already-applied outcome DB row (${reconciled.status})",
                        "round=$betRoundId sig=$roundSig prevWon=${reconciled.previousWon} newWon=$actualWon balBefore=${bet.balanceBeforeBet} balNow=${bet.latestObservedBalance}"
                    )
                } else {
                    repository.log(
                        LogCategory.SKIP,
                        "Skipped DB write for stale/superseded outcome",
                        "round=$betRoundId sig=$roundSig crash=${StakeCalculator.formatStake(crashMult)}x"
                    )
                }
                if (bet.roundEpochId > 0L) {
                    lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, bet.roundEpochId)
                }
                if (isSettlingActiveBet) {
                    releaseBetLock(clearTapTracking = true)
                } else {
                    if (lockedRoundKey == roundSig) {
                        lockedRoundKey = null
                        lockedAtMs = 0L
                    }
                    if (lastBetTapRoundKey == roundSig) {
                        lastBetTapRoundKey = null
                        lastBetTapAtEventMs = 0L
                    }
                    roundBetAcceptedSignatures.remove(roundSig)
                }
                removePendingBet(roundSig)
                if (activeBet == null && pendingSettlementBets.none { it.isTapUncertain && it.roundEpochId >= roundEpochCounter }) {
                    transitionBetLifecycle(BetLifecycleState.SETTLED)
                    transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
                }
                persistSnapshotAfterChange(config, latestMap, recordTimestampMs)
                _state.update {
                    it.copy(
                        currentStake = progression.nextStake,
                        consecutiveLosses = progression.consecutiveLosses,
                        recoveryDeficit = progression.recoveryDeficit,
                        latestCrashMultiplier = crashMult,
                        monitoredCrashCount = crashTracker.monitoredCrashCount,
                        recordedMultipliers = liveRecordedMultipliers.toList()
                    )
                }
                return
            }
            cancelActivePreEdit()
            val writeRes = repository.recordRoundWithStatus(
                RoundRecord(
                    roundId = betRoundId,
                    timestampMs = recordTimestampMs,
                    crashMultiplier = crashMult,
                    stakePlaced = stakePlaced,
                    targetMultiplier = targetMult,
                    won = actualWon,
                    profitDelta = profitDelta,
                    strategyName = bet.strategyName ?: "Live Observation",
                    siteName = siteUrl
                )
            )
            repository.log(
                LogCategory.RESULT,
                "Confirmed ${if (resolvedWon) "WIN" else "LOSS"} persisted (${writeRes.status})",
                "round=$betRoundId sig=$roundSig prevWon=${writeRes.previousWon} newWon=$actualWon balBefore=${bet.balanceBeforeBet} balNow=${bet.latestObservedBalance} profit=${StakeCalculator.formatStake(profitDelta)}"
            )
            // Only mark settled once the confirmed row is actually persisted, so a failed write can be
            // retried instead of silently dropping the result from the daily record.
            settledBetSignatures.add(roundSig)

            val resultLine = if (resolvedWon) {
                val roundStillInFlight = hasFlightOrCashOutIndicators(latestMap)
                if (bet.roundEpochId == 0L || bet.roundEpochId >= roundEpochCounter) {
                    armPostCashOutRoundLock(
                        roundSignature = bet.roundSignature,
                        roundEpochId = bet.roundEpochId,
                        roundEndedNow = !roundStillInFlight,
                        isBettingOpenNow = (latestMap.phase == GamePhase.BETTING_OPEN && !roundStillInFlight)
                    )
                }
                "Won (${StakeCalculator.formatStake(crashMult)}x >= ${StakeCalculator.formatStake(targetMult)}x) -> Reset stake"
            } else {
                "Lost (${StakeCalculator.formatStake(crashMult)}x < ${StakeCalculator.formatStake(targetMult)}x) -> Next stake ${StakeCalculator.formatStake(progression.nextStake)}"
            }

            repository.log(LogCategory.RESULT, resultLine, "Crash ${StakeCalculator.formatStake(crashMult)}x")

            if (bet.roundEpochId > 0L) {
                lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, bet.roundEpochId)
            }
            if (isSettlingActiveBet) {
                releaseBetLock(clearTapTracking = true)
            } else {
                if (lockedRoundKey == roundSig) {
                    lockedRoundKey = null
                    lockedAtMs = 0L
                }
                if (lastBetTapRoundKey == roundSig) {
                    lastBetTapRoundKey = null
                    lastBetTapAtEventMs = 0L
                }
                roundBetAcceptedSignatures.remove(roundSig)
            }
            removePendingBet(roundSig)
            if (activeBet == null && pendingSettlementBets.none { it.isTapUncertain && it.roundEpochId >= roundEpochCounter }) {
                transitionBetLifecycle(BetLifecycleState.SETTLED)
                transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
            }
            persistSnapshotAfterChange(config, latestMap, recordTimestampMs)

            _state.update {
                it.copy(
                    currentStake = progression.nextStake,
                    consecutiveLosses = progression.consecutiveLosses,
                    recoveryDeficit = progression.recoveryDeficit,
                    latestCrashMultiplier = crashMult,
                    monitoredCrashCount = crashTracker.monitoredCrashCount,
                    recordedMultipliers = liveRecordedMultipliers.toList(),
                    statusLine = resultLine,
                    handState = if (activeBet == null) FloatingHandState.WAITING else it.handState,
                    handStatusText = if (activeBet == null) "Waiting" else it.handStatusText
                )
            }

            if (progression.shouldStop) {
                stop(progression.stopReason ?: "loss streak limit reached")
            } else {
                checkDailyLimitsAndStopIfReached(config)
                val curMap = driver?.lastScreenContext ?: scheduler?.lastScreenMap
                if (curMap != null &&
                    curMap.gameWindowFound &&
                    (curMap.phase == GamePhase.BETTING_OPEN || curMap.phase == GamePhase.CRASHED)
                ) {
                    val curBetLower = curMap.betButton?.primaryText()?.trim()?.lowercase().orEmpty()
                    val cleanBetButton = curMap.betButton == null ||
                        (!curBetLower.contains("cancel") && !curBetLower.contains("cash"))
                    schedulePreEditStake(
                        PostScanAction.RunBackgroundPreEdit(
                            map = curMap,
                            config = config,
                            currentScreenGameId = resolveScreenGameId(curMap),
                            betButtonLooksClean = cleanBetButton,
                            calibratedTarget = activeTargetBounds(),
                            nowMs = System.currentTimeMillis(),
                            expectedStake = _state.value.currentStake,
                            expectedProgressionVersion = authoritativeProgressionVersion
                        )
                    )
                }
            }
        } else {
            repository.recordRound(
                RoundRecord(
                    roundId = roundId,
                    timestampMs = recordTimestampMs,
                    crashMultiplier = crashMult,
                    stakePlaced = stakePlaced,
                    targetMultiplier = targetMult,
                    won = null,
                    profitDelta = 0.0,
                    strategyName = "Live Observation",
                    siteName = siteUrl
                )
            )
            _state.update {
                it.copy(
                    latestCrashMultiplier = crashMult,
                    monitoredCrashCount = crashTracker.monitoredCrashCount,
                    recordedMultipliers = liveRecordedMultipliers.toList()
                )
            }
        }
    }

    /**
     * SINGLE WRITER for stake progression. Uses each bet's original snapshotted progression config
     * under [progressionLock], applies [StakeCalculator], persists [AuthoritativeProgression] and
     * synchronized snapshots before publishing to [_state] atomically.
     */
    private suspend fun applyOutcome(
        bet: ActiveBetRecord,
        won: Boolean,
        actualProfit: Double?,
        targetMult: Double
    ): StakeProgressionResult = progressionLock.withLock {
        val liveCfg = repository.getConfig()
        val effectiveLiveBase = resolveEffectiveBaseStake(liveCfg)
        val betBaseStake = bet.baseStakeAtBet ?: effectiveLiveBase
        val betAfterLoss = bet.afterLossModeAtBet ?: liveCfg.afterLoss
        val betAddAmount = bet.addAmountAtBet ?: liveCfg.addAmount
        val betStopAfterLosses = bet.stopAfterLossesAtBet ?: liveCfg.stopAfterLosses
        val betResetAfterWin = true
        val betContinuousRecoveryEnabled = bet.continuousRecoveryEnabledAtBet ?: liveCfg.continuousRecoveryPinkAbove10x

        val clampedBase = StakeCalculator.clampStake(betBaseStake, liveCfg.minStake, liveCfg.maxStake)
        val authBefore = repository.getAuthoritativeProgression(clampedBase)
        val cur = _state.value
        val useAuth = authBefore.version >= authoritativeProgressionVersion
        val prevLosses = if (useAuth) authBefore.consecutiveLosses else cur.consecutiveLosses
        val prevDeficit = if (useAuth) authBefore.recoveryDeficit else cur.recoveryDeficit
        val prevStake = if (useAuth) authBefore.currentStake else cur.currentStake

        val persistedWinVer = maxOf(lastConfirmedWinVersion, repository.getLastConfirmedWinVersion())
        val persistedWinEpoch = maxOf(lastConfirmedWinEpoch, repository.getLastConfirmedWinEpoch())
        val alreadyApplied = bet.roundSignature in outcomeAppliedSignatures
        val hasNewerSettledRound = bet.roundEpochId > 0L && latestSettledBetEpoch > bet.roundEpochId
        val supersededByConfirmedWinForLoss = !won && (
            (bet.roundEpochId > 0L && persistedWinEpoch > bet.roundEpochId) ||
                (persistedWinVer > 0L && bet.progressionVersionAtBet in 1L until persistedWinVer) ||
                (persistedWinVer > 0L && prevLosses == 0 && prevDeficit <= 0.01 &&
                    bet.progressionVersionAtBet == 0L && bet.roundEpochId == 0L &&
                    bet.placedAtMs > 0L && authBefore.updatedAtMs > 0L && bet.placedAtMs < authBefore.updatedAtMs)
            )
        val staleAuthVersionForLoss = !won && bet.progressionVersionAtBet > 0L && authBefore.version > bet.progressionVersionAtBet &&
            (bet.roundEpochId > 0L && (latestSettledBetEpoch > bet.roundEpochId || latestConfirmedBetEpoch > bet.roundEpochId))
        val staleVersionOrEpoch = hasNewerSettledRound ||
            supersededByConfirmedWinForLoss ||
            staleAuthVersionForLoss
        if (alreadyApplied || staleVersionOrEpoch) {
            val reasons = buildList {
                if (alreadyApplied) add("alreadyApplied")
                if (hasNewerSettledRound) add("newerSettledEpoch($latestSettledBetEpoch>${bet.roundEpochId})")
                if (supersededByConfirmedWinForLoss) add("supersededByConfirmedWin(winEpoch=$persistedWinEpoch,winVer=$persistedWinVer,betEpoch=${bet.roundEpochId},betVer=${bet.progressionVersionAtBet})")
                if (staleAuthVersionForLoss) add("staleAuthVersion(authVer=${authBefore.version}>betVer=${bet.progressionVersionAtBet})")
            }
            repository.log(
                LogCategory.SKIP,
                "Outcome ${if (won) "WIN" else "LOSS"} skipped — progression unchanged",
                "round=${bet.roundSignature} stake=${StakeCalculator.formatStake(bet.stake)} prevStake=${StakeCalculator.formatStake(prevStake)} prevLosses=$prevLosses reasons=${reasons.joinToString(",")}"
            )
            return@withLock StakeProgressionResult(
                nextStake = StakeCalculator.clampStake(prevStake, liveCfg.minStake, liveCfg.maxStake),
                consecutiveLosses = prevLosses,
                shouldStop = false,
                recoveryDeficit = prevDeficit,
                wasApplied = false
            )
        }
        val actualPlacedStake = if (bet.stake.isFinite() && bet.stake > 0.0) bet.stake else prevStake
        var committedAuth: com.example.data.local.AuthoritativeProgression? = null
        val decision = stakeProgressionAuthority.apply(
            attempt = BetAttempt(
                attemptId = bet.roundSignature,
                sequence = bet.roundEpochId,
                roundKey = bet.roundSignature,
                roundEpochId = bet.roundEpochId,
                gameId = bet.gameId,
                stakeWanted = bet.stake,
                stakePlacedActual = actualPlacedStake,
                openedAtMs = bet.placedAtMs,
                deadlineAtMs = bet.placedAtMs,
                outcome = if (won) BetTerminalOutcome.WON else BetTerminalOutcome.LOST
            ),
            state = StakeProgressionState(
                currentStake = prevStake,
                consecutiveLosses = prevLosses,
                recoveryDeficit = prevDeficit,
                version = authBefore.version
            ),
            rules = StakeProgressionRules(
                baseStake = betBaseStake,
                minStake = liveCfg.minStake,
                maxStake = liveCfg.maxStake,
                afterLoss = betAfterLoss,
                addAmount = betAddAmount,
                stopAfterLosses = betStopAfterLosses
            )
        ) { committed ->
            // Persist inside the commit callback so the outcome is marked processed only after the write.
            committedAuth = repository.saveAuthoritativeProgression(
                currentStake = committed.currentStake,
                consecutiveLosses = committed.consecutiveLosses,
                recoveryDeficit = committed.recoveryDeficit,
                markConfirmedWinClear = won,
                confirmedWinEpoch = if (won) bet.roundEpochId else 0L
            )
        } ?: return@withLock StakeProgressionResult(
            nextStake = StakeCalculator.clampStake(prevStake, liveCfg.minStake, liveCfg.maxStake),
            consecutiveLosses = prevLosses,
            shouldStop = false,
            recoveryDeficit = prevDeficit,
            wasApplied = false
        )

        val result = StakeProgressionResult(
            nextStake = decision.after.currentStake,
            consecutiveLosses = decision.after.consecutiveLosses,
            shouldStop = decision.shouldStop,
            recoveryDeficit = decision.after.recoveryDeficit,
            wasApplied = true
        )
        var finalSavedAuth = committedAuth
            ?: repository.getAuthoritativeProgression(StakeCalculator.clampStake(betBaseStake, liveCfg.minStake, liveCfg.maxStake))
        outcomeAppliedSignatures.add(bet.roundSignature)
        authoritativeProgressionVersion = finalSavedAuth.version
        repository.saveOutcomeAppliedSignature(bet.roundSignature)
        // Commit-then-mark: the attempt is recorded as resolved only after progression was persisted.
        betAttemptLedger.resolveByRoundKey(
            roundKey = bet.roundSignature,
            outcome = if (won) BetTerminalOutcome.WON else BetTerminalOutcome.LOST,
            nowMs = System.currentTimeMillis(),
            reason = if (won) "verified win" else "verified loss"
        )
        if (bet.roundEpochId > 0L) {
            latestSettledBetEpoch = maxOf(latestSettledBetEpoch, bet.roundEpochId)
        }
        driver?.invalidateVerifiedStakeCache()
        if (won) {
            lastConfirmedWinVersion = maxOf(lastConfirmedWinVersion, finalSavedAuth.version)
            if (bet.roundEpochId > 0L) {
                lastConfirmedWinEpoch = maxOf(lastConfirmedWinEpoch, bet.roundEpochId)
            }
            cancelActivePreEdit()
            if (result.consecutiveLosses == 0 && result.recoveryDeficit <= 0.01) {
                clearContinuousRecoveryOwner()
            }
            if (prevLosses > 0 || prevDeficit > 0.01) {
                _state.update { it.copy(debtClearedAtMs = System.currentTimeMillis()) }
            }
        } else if (result.shouldStop || !betContinuousRecoveryEnabled || !liveCfg.continuousRecoveryPinkAbove10x || betAfterLoss == AfterLossMode.KEEP) {
            _state.update { it.copy(debtClearedAtMs = 0L) }
            clearContinuousRecoveryOwner()
        } else if (activeContinuousRecoveryOwner == null) {
            _state.update { it.copy(debtClearedAtMs = 0L) }
            val betOwner = com.example.data.model.ContinuousRecoveryStrategyId.fromId(bet.canonicalStrategyId)
            if (betOwner != null) {
                activeContinuousRecoveryOwner = betOwner
                activeContinuousRecoveryRuleDbId = bet.strategyDbId
                activeContinuousRecoveryName = bet.strategyName?.takeIf { it.isNotBlank() } ?: betOwner.displayName
                repository.saveContinuousRecoveryOwner(
                    betOwner.id,
                    activeContinuousRecoveryRuleDbId,
                    activeContinuousRecoveryName
                )
            }
        }
        val wasInRecovery = prevLosses > 0 || prevDeficit > 0.01 || activeContinuousRecoveryOwner != null
        val postOutcomeRecovery = StakeCalculator.resolveAuthoritativeRecovery(
            config = liveCfg,
            progression = finalSavedAuth,
            hasContinuousRecoveryOwner = activeContinuousRecoveryOwner != null
        )
        var finalNextStake = result.nextStake
        if (won) {
            if (wasInRecovery) {
                transitionRecoveryStage(RecoveryStageState.CONFIRMED_RECOVERY_WIN)
            }
            if (!postOutcomeRecovery.isRecoveryActive && result.consecutiveLosses == 0 && result.recoveryDeficit <= 0.01) {
                if (wasInRecovery) {
                    transitionRecoveryStage(RecoveryStageState.RECOVERY_COMPLETED)
                } else {
                    transitionRecoveryStage(RecoveryStageState.NO_RECOVERY_REQUIRED)
                }
                // Apply any pending growth or drop recalculations accumulated during active recovery
                val verifiedBal = repository.getLastVerifiedGameBalance()
                if (verifiedBal != null && verifiedBal > 0.0 && liveCfg.autoBalanceBaseStakeEnabled) {
                    val verifiedNonZero = verifiedBal
                    val refBal = repository.getLastAcceptedBalanceReference() ?: verifiedNonZero
                    val growthPct = StakeCalculator.computeGrowthPercentage(verifiedNonZero, refBal)
                    val dropPct = StakeCalculator.computeDropPercentage(verifiedNonZero, refBal)
                    var recalculatedBase: Double? = null
                    if (repository.isPendingGrowthRecalc() || growthPct >= liveCfg.balanceGrowthRecalcPercentage) {
                        val newBase = StakeCalculator.calculatePercentageBaseStake(verifiedNonZero, liveCfg.baseStakePercentage)
                        val clamped = StakeCalculator.clampStake(
                            newBase.coerceAtLeast(liveCfg.minPermittedBaseStake),
                            liveCfg.minStake,
                            liveCfg.maxStake
                        )
                        repository.saveCurrentCalculatedBaseStake(clamped)
                        repository.saveLastAcceptedBalanceReference(verifiedNonZero)
                        repository.setPendingGrowthRecalc(false)
                        repository.setPendingDropRecalc(false)
                        recalculatedBase = clamped
                        repository.log(LogCategory.STRATEGY, "Pending balance growth recalculation applied post-recovery (+${StakeCalculator.formatStake(growthPct)}%): new base stake = ${StakeCalculator.formatStake(clamped)}, reference = ${StakeCalculator.formatStake(verifiedNonZero)}")
                    } else if (repository.isPendingDropRecalc() || dropPct >= liveCfg.balanceDropRecalcPercentage) {
                        val currentBase = repository.getCurrentCalculatedBaseStake()?.takeIf { it > 0.0 } ?: liveCfg.baseStake
                        val proposedRaw = StakeCalculator.calculatePercentageBaseStake(verifiedNonZero, liveCfg.baseStakePercentage)
                        val protectedStake = StakeCalculator.applyDownwardStakeProtection(
                            calculatedStake = proposedRaw,
                            currentBaseStake = currentBase,
                            minPermittedBaseStake = liveCfg.minPermittedBaseStake,
                            gameMinStake = liveCfg.minStake,
                            gameMaxStake = liveCfg.maxStake
                        )
                        repository.saveCurrentCalculatedBaseStake(protectedStake)
                        repository.saveLastAcceptedBalanceReference(verifiedNonZero)
                        repository.setPendingGrowthRecalc(false)
                        repository.setPendingDropRecalc(false)
                        recalculatedBase = protectedStake
                        repository.log(LogCategory.STRATEGY, "Pending balance drop recalculation applied post-recovery (-${StakeCalculator.formatStake(dropPct)}%): new protected base stake = ${StakeCalculator.formatStake(protectedStake)}, reference = ${StakeCalculator.formatStake(verifiedNonZero)}")
                    }
                    if (recalculatedBase != null && kotlin.math.abs(recalculatedBase - finalNextStake) > 0.001) {
                        finalNextStake = recalculatedBase
                        finalSavedAuth = repository.saveAuthoritativeProgression(
                            currentStake = recalculatedBase,
                            consecutiveLosses = result.consecutiveLosses,
                            recoveryDeficit = result.recoveryDeficit,
                            markConfirmedWinClear = true,
                            confirmedWinEpoch = bet.roundEpochId
                        )
                        authoritativeProgressionVersion = finalSavedAuth.version
                        lastConfirmedWinVersion = maxOf(lastConfirmedWinVersion, finalSavedAuth.version)
                    }
                }
            } else if (postOutcomeRecovery.isRecoveryActive) {
                transitionRecoveryStage(RecoveryStageState.RECOVERY_ACTIVE)
            }
        } else {
            if (result.shouldStop) {
                transitionRecoveryStage(RecoveryStageState.CONFIRMED_RECOVERY_LOSS)
                transitionRecoveryStage(RecoveryStageState.NO_RECOVERY_REQUIRED)
            } else if (postOutcomeRecovery.isRecoveryActive) {
                transitionRecoveryStage(RecoveryStageState.CONFIRMED_RECOVERY_LOSS)
                transitionRecoveryStage(RecoveryStageState.RECOVERY_ACTIVE)
            } else {
                transitionRecoveryStage(RecoveryStageState.NO_RECOVERY_REQUIRED)
            }
        }
        val finalResult = if (kotlin.math.abs(finalNextStake - result.nextStake) > 0.001) {
            result.copy(nextStake = finalNextStake)
        } else {
            result
        }
        val syncedEffectiveBase = resolveEffectiveBaseStake(liveCfg)
        val handAutoBetNow = repository.isHandAutoBetEnabled()
        val stoppedMirror = repository.isAppExited() || sessionIntentionallyStopped
        activeSessionSnapshot?.let { snap ->
            val updated = snap.copy(
                currentStake = finalResult.nextStake,
                consecutiveLosses = finalResult.consecutiveLosses,
                recoveryDeficit = finalResult.recoveryDeficit,
                handAutoBetEnabled = handAutoBetNow,
                intentionallyStopped = stoppedMirror,
                baseStake = syncedEffectiveBase,
                afterLossMode = liveCfg.afterLoss,
                addAmount = liveCfg.addAmount,
                stopAfterLosses = liveCfg.stopAfterLosses,
                targetMultiplier = liveCfg.cashOutTarget.coerceAtLeast(1.01),
                autoCashOutEnabled = liveCfg.gameAutoCashOutEnabled,
                autoCashOutTarget = liveCfg.gameAutoCashOutTarget,
                updatedAtMs = System.currentTimeMillis()
            )
            activeSessionSnapshot = updated
            repository.saveGameSessionSnapshot(updated)
        }
        _state.update {
            it.copy(
                currentStake = finalResult.nextStake,
                effectiveBaseStake = syncedEffectiveBase,
                consecutiveLosses = finalResult.consecutiveLosses,
                recoveryDeficit = finalResult.recoveryDeficit,
                afterLossMode = liveCfg.afterLoss,
                continuousRecoveryEnabled = liveCfg.continuousRecoveryPinkAbove10x,
                isContinuousRecoveryActive = activeContinuousRecoveryOwner != null,
                continuousRecoveryStrategyId = activeContinuousRecoveryOwner,
                continuousRecoveryStrategyName = activeContinuousRecoveryName
            )
        }
        repository.log(
            LogCategory.STAKE,
            "PROGRESSION ${if (won) "WIN" else "LOSS"} mode=${betAfterLoss.name}",
            "placed=${StakeCalculator.formatStake(bet.stake)} next=${StakeCalculator.formatStake(finalResult.nextStake)} " +
                "losses=${finalResult.consecutiveLosses} deficit=${StakeCalculator.formatStake(finalResult.recoveryDeficit)} " +
                "add=${StakeCalculator.formatStake(betAddAmount)} stopAfter=$betStopAfterLosses v=${finalSavedAuth.version}"
        )
        finalResult
    }

    private suspend fun settleWithoutCrashRead(
        bet: ActiveBetRecord,
        config: StrategyConfig,
        latestMap: ScreenMap,
        allowNoBetOnUnconfirmedTimeout: Boolean = false
    ): Boolean {
        if (isStaleSupersededBet(bet)) {
            removePendingBet(bet.roundSignature)
            settledBetSignatures.add(bet.roundSignature)
            repository.log(
                LogCategory.SKIP,
                "Ignored stale/delayed pending settlement for superseded round ${bet.roundSignature}",
                "betEpoch=${bet.roundEpochId}, latestSettledEpoch=$latestSettledBetEpoch, betVer=${bet.progressionVersionAtBet}, authVer=$authoritativeProgressionVersion"
            )
            return true
        }
        if (bet.roundSignature in settledBetSignatures || bet.roundSignature in outcomeAppliedSignatures) {
            if (bet.roundSignature in outcomeAppliedSignatures) {
                val knownCrashForReconcile = bet.observedCrashMultiplier
                val confirmed = reconcileAppliedOutcomeRowIfMissing(
                    bet = bet,
                    crashMult = knownCrashForReconcile ?: 0.0,
                    crashKnown = knownCrashForReconcile != null,
                    latestMap = latestMap,
                    config = config,
                    siteUrl = latestMap.siteUrl,
                    timestampMs = System.currentTimeMillis()
                )
                if (!confirmed) return false
            }
            return true
        }
        val knownCrash = bet.observedCrashMultiplier
        val executedTimedOrManualCashOut = isSignatureCashedOut(bet.roundSignature)
        val outcome = resolveVerifiedOutcome(
            bet = bet,
            crashMult = knownCrash ?: 0.0,
            latestMap = latestMap,
            crashKnown = knownCrash != null,
            timedAutoCashOutEnabled = bet.timedAutoCashOutEnabledAtBet ?: config.timedAutoCashOutEnabled,
            gameAutoCashOutEnabled = config.gameAutoCashOutEnabled,
            executedTimedOrManualCashOut = executedTimedOrManualCashOut,
            allowNoBetOnUnconfirmedTimeout = allowNoBetOnUnconfirmedTimeout
        )
        val targetMult = bet.targetMultiplier.coerceAtLeast(1.01)
        if (outcome.isNoBet) {
            settledBetSignatures.add(bet.roundSignature)
            removePendingBet(bet.roundSignature)
            if (bet.roundEpochId > 0L) {
                lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, bet.roundEpochId)
            }
            if (lockedRoundKey == bet.roundSignature) {
                lockedRoundKey = null
                lockedAtMs = 0L
            }
            if (lastBetTapRoundKey == bet.roundSignature) {
                lastBetTapRoundKey = null
                lastBetTapAtEventMs = 0L
            }
            roundBetAcceptedSignatures.remove(bet.roundSignature)
            recordNoBetAttempt(
                roundKey = bet.roundSignature,
                reason = outcome.reason,
                crashMult = knownCrash,
                targetMult = targetMult,
                siteUrl = latestMap.siteUrl,
                timestampMs = System.currentTimeMillis(),
                explicitRoundId = repository.getMappedRoundId(bet.roundSignature)
            )
            if (activeBet == null && pendingSettlementBets.none { it.isTapUncertain && it.roundSignature != bet.roundSignature && it.roundEpochId >= roundEpochCounter }) {
                transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
            }
            return true
        }
        val won = outcome.won
        if (won == null) {
            if (lastUnverifiedLogSignature != bet.roundSignature) {
                lastUnverifiedLogSignature = bet.roundSignature
                repository.log(LogCategory.RESULT, "Bet outcome unverified / pending settlement", outcome.reason)
            }
            if (getAuthoritativeRecoveryState(config).isRecoveryActive) {
                transitionRecoveryStage(RecoveryStageState.OUTCOME_PENDING_VERIFICATION)
            }
            if (activeBet == null) {
                _state.update {
                    it.copy(statusLine = "Pending settlement (unverified outcome)")
                }
            }
            return false
        }
        settledBetSignatures.add(bet.roundSignature)
        removePendingBet(bet.roundSignature)
        if (won && (bet.roundEpochId == 0L || bet.roundEpochId >= roundEpochCounter)) {
            val roundStillInFlight = latestMap.phase == GamePhase.IN_FLIGHT ||
                latestMap.liveMultiplier != null ||
                latestMap.cashOutButton != null
            armPostCashOutRoundLock(
                roundSignature = bet.roundSignature,
                roundEpochId = bet.roundEpochId,
                roundEndedNow = !roundStillInFlight,
                isBettingOpenNow = (latestMap.phase == GamePhase.BETTING_OPEN && !roundStillInFlight && latestMap.cancelButton == null)
            )
        }
        val profit = if (won) {
            if (outcome.profitDelta > 0.0) outcome.profitDelta else bet.stake * (targetMult - 1.0)
        } else {
            -bet.stake
        }
        val betRoundId = resolveOrAssignRoundId(bet.roundSignature)
        val crashForRecord = knownCrash ?: 0.0
        val suffix = if (knownCrash != null) "" else " (crash not read)"
        val progression = applyOutcome(
            bet = bet,
            won = won,
            actualProfit = if (outcome.profitDelta > 0.0) outcome.profitDelta else null,
            targetMult = targetMult
        )
        if (!progression.wasApplied) {
            if (bet.roundSignature in outcomeAppliedSignatures) {
                val reconciled = repository.recordRoundWithStatus(
                    RoundRecord(
                        roundId = betRoundId,
                        timestampMs = System.currentTimeMillis(),
                        crashMultiplier = crashForRecord,
                        stakePlaced = bet.stake,
                        targetMultiplier = targetMult,
                        won = won,
                        profitDelta = profit,
                        strategyName = (bet.strategyName ?: "Bet") + suffix,
                        siteName = latestMap.siteUrl
                    )
                )
                repository.log(
                    LogCategory.RESULT,
                    "Reconciled delayed outcome DB row (${reconciled.status})",
                    "round=$betRoundId sig=${bet.roundSignature} prevWon=${reconciled.previousWon} newWon=$won balBefore=${bet.balanceBeforeBet} balNow=${bet.latestObservedBalance}"
                )
            } else {
                repository.log(
                    LogCategory.SKIP,
                    "Skipped DB write for stale delayed settlement",
                    "round=$betRoundId sig=${bet.roundSignature}"
                )
            }
            if (bet.roundEpochId > 0L) {
                lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, bet.roundEpochId)
            }
            if (lockedRoundKey == bet.roundSignature) {
                lockedRoundKey = null
                lockedAtMs = 0L
            }
            if (lastBetTapRoundKey == bet.roundSignature) {
                lastBetTapRoundKey = null
                lastBetTapAtEventMs = 0L
            }
            roundBetAcceptedSignatures.remove(bet.roundSignature)
            if (activeBet == null && pendingSettlementBets.none { it.isTapUncertain && it.roundSignature != bet.roundSignature && it.roundEpochId >= roundEpochCounter }) {
                transitionBetLifecycle(BetLifecycleState.SETTLED)
                transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
            }
            return true
        }
        cancelActivePreEdit()
        val writeRes = repository.recordRoundWithStatus(
            RoundRecord(
                roundId = betRoundId,
                timestampMs = System.currentTimeMillis(),
                crashMultiplier = crashForRecord,
                stakePlaced = bet.stake,
                targetMultiplier = targetMult,
                won = won,
                profitDelta = profit,
                strategyName = (bet.strategyName ?: "Bet") + suffix,
                siteName = latestMap.siteUrl
            )
        )
        val line = if (won) "Won (${outcome.reason})" else "Lost (${outcome.reason}) -> Next stake ${StakeCalculator.formatStake(progression.nextStake)}"
        repository.log(
            LogCategory.RESULT,
            "$line [${writeRes.status}]",
            "round=$betRoundId prevWon=${writeRes.previousWon} newWon=$won balBefore=${bet.balanceBeforeBet} balNow=${bet.latestObservedBalance} " +
                if (knownCrash != null) "Crash ${StakeCalculator.formatStake(knownCrash)}x; settled from delayed balance evidence"
                else "Crash number was not read; settled from screen evidence"
        )
        if (bet.roundEpochId > 0L) {
            lastCompletedRoundEpochId = maxOf(lastCompletedRoundEpochId, bet.roundEpochId)
        }
        if (lockedRoundKey == bet.roundSignature) {
            lockedRoundKey = null
            lockedAtMs = 0L
        }
        if (lastBetTapRoundKey == bet.roundSignature) {
            lastBetTapRoundKey = null
            lastBetTapAtEventMs = 0L
        }
        roundBetAcceptedSignatures.remove(bet.roundSignature)
        if (activeBet == null && pendingSettlementBets.none { it.isTapUncertain && it.roundSignature != bet.roundSignature && it.roundEpochId >= roundEpochCounter }) {
            transitionBetLifecycle(BetLifecycleState.SETTLED)
            transitionBetLifecycle(BetLifecycleState.WAITING_FOR_SIGNAL)
        }
        _state.update {
            it.copy(
                currentStake = progression.nextStake,
                consecutiveLosses = progression.consecutiveLosses,
                recoveryDeficit = progression.recoveryDeficit,
                statusLine = line
            )
        }
        if (progression.shouldStop) {
            stop(progression.stopReason ?: "loss streak limit reached")
        } else {
            checkDailyLimitsAndStopIfReached(config)
        }
        return true
    }

    private suspend fun dispatchAutoCashOutNotice(
        notice: AutoCashOutNotice,
        gameId: String?,
        nowMs: Long
    ) {
        val cat = if (notice.isWarning) LogCategory.ERROR else LogCategory.STAKE
        runCatching { repository.log(cat, notice.title, notice.message) }
        val mgr = strategyNotificationManager ?: return
        runCatching {
            if (notice.kind == AutoCashOutNoticeKind.CONFIG_SUCCESS) {
                mgr.cancelAcoSetupNotice()
                return@runCatching
            }
            val isFixNeeded = notice.kind == AutoCashOutNoticeKind.OVERLAY_OCCLUDED ||
                notice.kind == AutoCashOutNoticeKind.SWITCH_ACTIVATION_FAILED ||
                notice.kind == AutoCashOutNoticeKind.TARGET_EDITING_FAILED ||
                notice.kind == AutoCashOutNoticeKind.TARGET_MISMATCH ||
                notice.kind == AutoCashOutNoticeKind.VERIFY_MISMATCH ||
                notice.kind == AutoCashOutNoticeKind.NEEDS_CALIBRATION
            val alignedTitle = if (isFixNeeded) "ACO Fix needed" else "ACO Setup…"
            val alignedMessage = when (notice.kind) {
                AutoCashOutNoticeKind.OVERLAY_OCCLUDED -> "Overlay blocking ACO — move or hide it."
                AutoCashOutNoticeKind.SWITCH_ACTIVATION_FAILED -> "Game Auto Cash Out switch is OFF."
                AutoCashOutNoticeKind.TARGET_MISMATCH,
                AutoCashOutNoticeKind.VERIFY_MISMATCH -> "Game Auto Cash Out target mismatch."
                AutoCashOutNoticeKind.NEEDS_CALIBRATION -> "Auto Cash Out controls need calibration."
                else -> "Setting up Game Auto Cash Out…"
            }
            val settings = repository.getNotificationSettings()
            mgr.dispatchAcoOngoingNotice(
                title = alignedTitle,
                message = alignedMessage,
                settings = settings,
                nowMs = nowMs,
                gameId = gameId
            )
        }
    }

    private fun buildStatusLine(
        map: ScreenMap,
        decision: StrategyDecision,
        crashUpdate: CrashMonitorUpdate,
        config: StrategyConfig,
        acoSnapshot: AutoCashOutVerificationSnapshot? = null,
        primaryProgress: PatternProgress? = null
    ): String {
        val acoWarning = when {
            acoSnapshot != null && acoSnapshot.status == AutoCashOutConfigStatus.READY ->
                "Auto Cash Out READY (${acoSnapshot.verifiedTarget?.let { "${AutoCashOutEnforcer.formatTarget(it)}x" } ?: "-"}) — "
            acoSnapshot != null && !acoSnapshot.warningMessage.isNullOrBlank() ->
                "WARNING: ${acoSnapshot.warningMessage} "
            config.gameAutoCashOutEnabled && map.autoCashOutState == SwitchState.OFF ->
                "WARNING: Game Auto Cash Out switch is OFF! "
            config.gameAutoCashOutEnabled && map.autoCashOutState == SwitchState.ON ->
                "Game Auto Cash Out ON (${map.autoCashOutTarget ?: config.gameAutoCashOutTarget}x) — "
            map.autoCashOutState == SwitchState.OFF ->
                "Note: Game Auto Cash Out is OFF — "
            else -> ""
        }
        val active = activeBet
        val hasPending = pendingSettlementBets.isNotEmpty()
        val baseMsg = when {
            !map.gameWindowFound -> "Looking at the game..."
            active != null && map.phase == GamePhase.IN_FLIGHT ->
                "Round running (${map.liveMultiplier?.let { "${it}x" } ?: "in flight"})"
            active != null ->
                "Bet placed ${StakeCalculator.formatStake(active.stake)}"
            map.phase == GamePhase.IN_FLIGHT ->
                "Round running (${map.liveMultiplier?.let { "${it}x" } ?: "in flight"})"
            crashUpdate.newCrashMultipliers.isNotEmpty() ->
                "Crashed at ${StakeCalculator.formatStake(crashUpdate.newCrashMultipliers.last())}x"
            !decision.shouldBet && hasPending ->
                "Pending settlement (unverified outcome)"
            !decision.shouldBet && primaryProgress?.isConsumed == true ->
                "Consumed (${primaryProgress.ruleName}) — ${primaryProgress.statusText}"
            !decision.shouldBet -> decision.reason
            hasPending ->
                "Ready to bet ${StakeCalculator.formatStake(_state.value.currentStake)} (pending settlement)"
            else -> "Ready to bet ${StakeCalculator.formatStake(_state.value.currentStake)}"
        }
        return "$acoWarning$baseMsg"
    }

    private fun computeRoundKey(map: ScreenMap): String {
        val pkg = map.packageName.ifBlank { "unknown" }
        val gameId = resolveScreenGameId(map)
        return "${pkg}_${gameId}_rnd_$roundEpochCounter"
    }

    private fun buildUpdatedSessionSnapshot(
        base: GameSessionSnapshot?,
        map: ScreenMap,
        config: StrategyConfig,
        eventTimeMs: Long,
        recoveryState: GameRecoveryState
    ): GameSessionSnapshot {
        val (gameId, gameTitle) = resolveSessionGameIdentity(map, updateLockIfGameWindow = true)
        val isBrowser = AccessibilityController.isBrowserPackage(map.packageName)
        val inferredBrandHost = when {
            !map.platformHost.isNullOrBlank() -> map.platformHost
            !base?.platformHost.isNullOrBlank() -> base.platformHost
            map.siteUrl.contains("betpawa", ignoreCase = true) -> "betpawa"
            map.siteUrl.contains("sportybet", ignoreCase = true) -> "sportybet"
            else -> null
        }
        val safeGameUrl = map.fullUrl?.takeIf { url ->
            val lower = url.lowercase()
            !lower.contains("/login") && !lower.contains("/signin") &&
                (gameId.isBlank() || gameId == "unknown" || lower.contains(gameId) || lower.contains(gameTitle.lowercase()))
        } ?: base?.fullGameUrl
        val clampedBase = resolveEffectiveBaseStake(config)
        val auth = repository.getAuthoritativeProgression(clampedBase)
        val curUi = _state.value
        val snapStake = auth.currentStake
        val snapLosses = auth.consecutiveLosses
        val snapDeficit = auth.recoveryDeficit
        val handAutoBetNow = repository.isHandAutoBetEnabled()
        val stoppedMirror = repository.isAppExited() || sessionIntentionallyStopped
        return (base ?: GameSessionSnapshot()).copy(
            sessionActive = true,
            intentionallyStopped = stoppedMirror,
            wasAutomationRunning = curUi.isRunning,
            handAutoBetEnabled = handAutoBetNow,
            platformPackage = map.packageName.ifBlank { base?.platformPackage.orEmpty() },
            platformHost = inferredBrandHost,
            siteName = map.siteUrl.ifBlank { base?.siteName.orEmpty() },
            isBrowserPlatform = isBrowser,
            gameId = gameId,
            gameTitle = gameTitle,
            fullGameUrl = safeGameUrl,
            navigationLabel = gameTitle,
            lastCrashMultiplier = crashTracker.latestCrashMultiplier ?: map.lastCrashMultiplier ?: base?.lastCrashMultiplier,
            lastRoundId = curUi.lastRoundId ?: base?.lastRoundId,
            bettingMode = config.bettingMode,
            activeStrategyName = curUi.activeStrategyName ?: base?.activeStrategyName,
            baseStake = clampedBase,
            currentStake = snapStake,
            consecutiveLosses = snapLosses,
            recoveryDeficit = snapDeficit,
            afterLossMode = config.afterLoss,
            addAmount = config.addAmount,
            stopAfterLosses = config.stopAfterLosses,
            targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
            autoCashOutEnabled = config.gameAutoCashOutEnabled,
            autoCashOutTarget = config.gameAutoCashOutTarget,
            activeBet = activeBet?.toSnapshot(),
            pendingSettlementBet = pendingSettlementBets.firstOrNull()?.toSnapshot(),
            pendingSettlementBets = pendingSettlementBets.map { it.toSnapshot() },
            pendingCreatedAtMs = pendingSettlementBets.firstOrNull()?.createdAtMs ?: 0L,
            recoveryState = recoveryState,
            lastActiveGameSeenAtMs = if (map.gameWindowFound) eventTimeMs else (base?.lastActiveGameSeenAtMs ?: 0L),
            updatedAtMs = eventTimeMs
        )
    }

    private fun syncSessionFields(
        snap: GameSessionSnapshot,
        config: StrategyConfig,
        map: ScreenMap,
        eventTimeMs: Long
    ): GameSessionSnapshot {
        val clampedBase = resolveEffectiveBaseStake(config)
        val auth = repository.getAuthoritativeProgression(clampedBase)
        val curUi = _state.value
        val snapStake = auth.currentStake
        val snapLosses = auth.consecutiveLosses
        val snapDeficit = auth.recoveryDeficit
        val handAutoBetNow = repository.isHandAutoBetEnabled()
        val stoppedMirror = repository.isAppExited() || sessionIntentionallyStopped
        return snap.copy(
            intentionallyStopped = stoppedMirror,
            wasAutomationRunning = curUi.isRunning,
            handAutoBetEnabled = handAutoBetNow,
            lastCrashMultiplier = crashTracker.latestCrashMultiplier ?: map.lastCrashMultiplier ?: snap.lastCrashMultiplier,
            lastRoundId = curUi.lastRoundId ?: snap.lastRoundId,
            bettingMode = config.bettingMode,
            activeStrategyName = curUi.activeStrategyName ?: snap.activeStrategyName,
            baseStake = clampedBase,
            currentStake = snapStake,
            consecutiveLosses = snapLosses,
            recoveryDeficit = snapDeficit,
            afterLossMode = config.afterLoss,
            addAmount = config.addAmount,
            stopAfterLosses = config.stopAfterLosses,
            targetMultiplier = config.cashOutTarget.coerceAtLeast(1.01),
            autoCashOutEnabled = config.gameAutoCashOutEnabled,
            autoCashOutTarget = config.gameAutoCashOutTarget,
            activeBet = activeBet?.toSnapshot(),
            pendingSettlementBet = pendingSettlementBets.firstOrNull()?.toSnapshot(),
            pendingSettlementBets = pendingSettlementBets.map { it.toSnapshot() },
            pendingCreatedAtMs = pendingSettlementBets.firstOrNull()?.createdAtMs ?: 0L,
            updatedAtMs = eventTimeMs
        )
    }

    private fun persistSnapshotAfterChange(config: StrategyConfig, map: ScreenMap, eventTimeMs: Long) {
        val current = activeSessionSnapshot ?: return
        if (!current.sessionActive || sessionIntentionallyStopped || repository.isAppExited()) return
        val updated = if (!current.hasIdentifiedGameAndPlatform && map.gameWindowFound) {
            buildUpdatedSessionSnapshot(current, map, config, eventTimeMs, current.recoveryState)
        } else {
            syncSessionFields(current, config, map, eventTimeMs)
        }
        activeSessionSnapshot = updated
        repository.saveGameSessionSnapshot(updated)
    }

    private fun ActiveBetRecord.toSnapshot(): PersistedBetSnapshot = PersistedBetSnapshot(
        roundSignature = roundSignature,
        stake = stake,
        targetMultiplier = targetMultiplier,
        strategyName = strategyName,
        placedAtMs = placedAtMs,
        balanceBeforeBet = balanceBeforeBet,
        balanceAfterConfirm = balanceAfterConfirm,
        autoCashOutStateAtBet = autoCashOutStateAtBet,
        autoCashOutTargetAtBet = autoCashOutTargetAtBet,
        observedCashOutMultiplier = observedCashOutMultiplier,
        observedWinAmount = observedWinAmount,
        latestObservedBalance = latestObservedBalance,
        strategyDbId = strategyDbId,
        canonicalStrategyId = canonicalStrategyId,
        isTapUncertain = isTapUncertain,
        roundEpochId = roundEpochId,
        awaitingDelayedCrashRead = awaitingDelayedCrashRead,
        baseStakeAtBet = baseStakeAtBet,
        afterLossModeAtBet = afterLossModeAtBet,
        addAmountAtBet = addAmountAtBet,
        stopAfterLossesAtBet = stopAfterLossesAtBet,
        resetAfterWinAtBet = resetAfterWinAtBet,
        continuousRecoveryEnabledAtBet = continuousRecoveryEnabledAtBet,
        timedAutoCashOutEnabledAtBet = timedAutoCashOutEnabledAtBet,
        gameId = gameId,
        progressionVersionAtBet = progressionVersionAtBet
    )

    private fun reconcileTimedCashOutForMap(
        map: ScreenMap,
        config: StrategyConfig,
        recoveryEval: RecoveryEvaluation?,
        crashUpdate: CrashMonitorUpdate
    ) {
        val currentBet = activeBet
        if (currentBet == null) {
            invalidateTimedCashOut("No active bet", markSignatureInvalid = false)
            return
        }
        val sig = currentBet.roundSignature
        if (sig in settledBetSignatures || sig in timedCashOutInvalidatedSignatures) {
            invalidateTimedCashOut("Bet already settled or invalidated", markSignatureInvalid = false)
            return
        }
        if (!config.timedAutoCashOutEnabled || config.gameAutoCashOutEnabled) {
            invalidateTimedCashOut(
                if (config.gameAutoCashOutEnabled) "External Game Auto Cash Out active" else "Timed Auto Cashout disabled",
                markSignatureInvalid = false
            )
            return
        }
        if (!_state.value.isRunning || sessionIntentionallyStopped ||
            repository.isAppExited() ||
            activeSessionSnapshot?.sessionActive == false
        ) {
            invalidateTimedCashOut("Automation session inactive", markSignatureInvalid = true)
            return
        }
        val snap = activeSessionSnapshot
        if (map.gameWindowFound && snap != null && snap.hasIdentifiedGameAndPlatform &&
            (!recoveryManager.isSameBettingPlatform(snap, map) || recoveryManager.isWrongGameActive(snap, map))
        ) {
            invalidateTimedCashOut("Platform or game changed", markSignatureInvalid = true)
            return
        }
        if (!map.gameWindowFound ||
            recoveryEval?.pauseCrashTracking == true ||
            recoveryEval?.recoveryState?.isInRecoveryFlow == true ||
            recoveryEval?.justRecoveredGame == true
        ) {
            suspendTimedCashOutForRecovery("Game missing or in recovery flow")
            return
        }
        val activeTimedSession = synchronized(timedStateLock) { timedCashOutSession }
        val flightConfirmedForCurrentBet = sawFlightOrCrashAfterBet ||
            (activeTimedSession?.roundSignature == sig && activeTimedSession.flightUpwardConfirmed)
        val lateCrashIgnored = (map.phase == GamePhase.BETTING_OPEN && !flightConfirmedForCurrentBet) ||
            (map.phase == GamePhase.IN_FLIGHT && map.cashOutButton != null)
        if (map.phase == GamePhase.CRASHED ||
            (crashUpdate.newCrashMultipliers.isNotEmpty() && !lateCrashIgnored) ||
            (map.phase == GamePhase.BETTING_OPEN && flightConfirmedForCurrentBet)
        ) {
            invalidateTimedCashOut("Round ended or crashed", markSignatureInvalid = true)
            return
        }
        val currentBetAlreadyCashedOut = currentBet.observedCashOutMultiplier != null ||
            currentBet.observedWinAmount != null ||
            (map.phase != GamePhase.UNKNOWN && map.cashOutButton == null && flightConfirmedForCurrentBet &&
                (map.cashedOutMultiplier != null || map.winBannerAmount != null))
        if (currentBetAlreadyCashedOut) {
            invalidateTimedCashOut("Bet already cashed out", markSignatureInvalid = true)
            return
        }
        if (map.phase != GamePhase.IN_FLIGHT) {
            if (flightConfirmedForCurrentBet) {
                if (map.phase == GamePhase.UNKNOWN && map.cashOutButton == null && map.liveMultiplier == null) {
                    val exceededUnknownGrace = synchronized(timedStateLock) {
                        val s = timedCashOutSession
                        if (s != null && s.roundSignature == sig) {
                            s.consecutiveUnknownPhaseScans++
                            s.consecutiveUnknownPhaseScans >= MAX_TIMED_CASHOUT_UNKNOWN_SCANS
                        } else {
                            false
                        }
                    }
                    if (exceededUnknownGrace) {
                        invalidateTimedCashOut("Round no longer in flight (lost phase)", markSignatureInvalid = true)
                    }
                } else if (map.phase != GamePhase.UNKNOWN) {
                    invalidateTimedCashOut("Round no longer in flight", markSignatureInvalid = true)
                }
            }
            return
        }
        synchronized(timedStateLock) {
            timedCashOutSession?.takeIf { it.roundSignature == sig }?.consecutiveUnknownPhaseScans = 0
        }

        // Prevent conflicting click if game's built-in Auto Cash Out target has already been reached
        if (map.autoCashOutState == SwitchState.ON) {
            val builtInTarget = map.autoCashOutTarget
                ?: config.gameAutoCashOutTarget.takeIf { config.gameAutoCashOutEnabled }
            val live = map.liveMultiplier
            if (builtInTarget != null && live != null && live >= builtInTarget - 0.02) {
                invalidateTimedCashOut("Built-in Auto Cash Out target reached", markSignatureInvalid = true)
                return
            }
        }

        val currentRoundKey = computeRoundKey(map)
        if (!isSameTimedRound(activeTimedSession, currentBet, map)) {
            invalidateTimedCashOut("Round identifier changed", markSignatureInvalid = true)
            return
        }

        val configuredDelayMs = (config.timedAutoCashOutSeconds.coerceIn(0.5, 300.0) * 1000.0).toLong()
        val liveMult = map.liveMultiplier?.takeIf { it.isFinite() }

        var shouldLaunchNow: String? = null
        var armedMessage: String? = null

        synchronized(timedStateLock) {
            val existing = timedCashOutSession
            if (existing != null && existing.roundSignature != sig) {
                existing.invalidated = true
                existing.invalidatedReason = "New bet / round replaced previous timer"
                existing.timerJob?.cancel()
                existing.retryJob?.cancel()
                timedCashOutSession = null
            } else if (existing != null &&
                (!map.packageName.equals(existing.platformPackage, ignoreCase = true) ||
                    isTimedSessionGameChanged(existing, map))
            ) {
                existing.invalidated = true
                existing.invalidatedReason = "Platform or game changed mid-round"
                existing.timerJob?.cancel()
                existing.retryJob?.cancel()
                timedCashOutInvalidatedSignatures.add(sig)
                timedCashOutSession = null
                return
            }

            val currentSession = timedCashOutSession
            if (currentSession != null) {
                if (currentSession.invalidated || currentSession.cashOutRequested) return
            }

            val session = timedCashOutSession ?: TimedCashOutSession(
                betId = "${sig}_${currentBet.placedAtMs}",
                roundSignature = sig,
                roundKey = currentRoundKey,
                platformPackage = map.packageName,
                gameId = map.detectedGameId?.takeIf { it.isNotBlank() },
                gameName = map.gameName,
                configuredDelayMs = configuredDelayMs
            ).also { timedCashOutSession = it }

            if (map.cashOutButton != null) {
                session.sawCashOutButtonVisible = true
            }

            if (!session.flightUpwardConfirmed) {
                if (liveMult != null) {
                    val prev = session.previousValidMultiplier
                    val nonFlightPrev = lastNonFlightLiveMultiplier
                    val matchesStaleNonFlight = nonFlightPrev != null &&
                        kotlin.math.abs(liveMult - nonFlightPrev) < 0.005
                    val matchesLastCrash = map.lastCrashMultiplier != null &&
                        kotlin.math.abs(liveMult - map.lastCrashMultiplier) < 0.005
                    val matchesRecentRibbon = map.ribbonMultipliers.firstOrNull()?.let {
                        kotlin.math.abs(liveMult - it) < 0.005
                    } == true

                    if (liveMult > 1.001 && !matchesStaleNonFlight && !matchesLastCrash &&
                        ((prev != null && liveMult > prev + 0.0005) || !matchesRecentRibbon)
                    ) {
                        session.flightUpwardConfirmed = true
                    } else {
                        session.previousValidMultiplier = liveMult
                    }
                } else if (map.cashOutButton != null) {
                    // Canvas WebView games often hide the live multiplier text from Accessibility;
                    // a live Cash Out button during IN_FLIGHT is direct proof our bet is airborne.
                    session.flightUpwardConfirmed = true
                } else {
                    return
                }

                if (session.flightUpwardConfirmed) {
                    val startElapsed = elapsedRealtimeProvider()
                    session.startedElapsedMs = startElapsed
                    lastNonFlightLiveMultiplier = null
                    session.timerJob = launchTimedCashOutCountdown(session)
                    val atLabel = liveMult?.let { "at ${StakeCalculator.formatStake(it)}x" } ?: "on live Cash Out button"
                    armedMessage = "Timed Auto Cashout armed (${formatTimedSeconds(config.timedAutoCashOutSeconds)}s $atLabel)"
                }
            } else {
                val startElapsed = session.startedElapsedMs ?: return
                val wasPausedForRecovery = session.pausedForRecovery
                if (wasPausedForRecovery) {
                    session.pausedForRecovery = false
                }
                val targetElapsed = startElapsed + session.configuredDelayMs
                val deadlineReached = elapsedRealtimeProvider() >= targetElapsed
                if (deadlineReached) {
                    if (!session.dispatchAttempted &&
                        !session.cashOutRequested &&
                        session.retryJob?.isActive != true
                    ) {
                        shouldLaunchNow = session.betId
                    }
                } else if (wasPausedForRecovery || session.timerJob?.isActive != true) {
                    session.retryPending = false
                    session.retryPendingReason = null
                    session.timerJob?.cancel()
                    session.timerJob = launchTimedCashOutCountdown(session)
                }
            }
        }

        val armedMsg = armedMessage
        if (armedMsg != null) {
            scope.launch {
                repository.log(LogCategory.DETECTION, armedMsg)
            }
        }
        val immediateBetId = shouldLaunchNow
        if (immediateBetId != null) {
            scope.launch {
                executeTimedCashOutIfValid(immediateBetId)
            }
        }
    }

    private fun launchTimedCashOutCountdown(session: TimedCashOutSession): kotlinx.coroutines.Job {
        val betId = session.betId
        val startElapsed = session.startedElapsedMs ?: elapsedRealtimeProvider()
        val targetElapsed = startElapsed + session.configuredDelayMs
        return scope.launch {
            while (true) {
                if (isTimedCountdownCancelledOrDone(betId)) return@launch
                val beforeClock = elapsedRealtimeProvider()
                val remaining = targetElapsed - beforeClock
                if (remaining <= 0L) break
                kotlinx.coroutines.delay(remaining)
                if (elapsedRealtimeProvider() == beforeClock) {
                    break
                }
            }
            executeTimedCashOutIfValid(betId)
        }
    }

    private suspend fun executeTimedCashOutIfValid(expectedBetId: String) {
        val callerJob = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        val claimedSession = claimTimedSessionForExecution(expectedBetId) ?: return
        var resolvedClaim = false

        try {
            val config = repository.getConfig()
            if (!config.timedAutoCashOutEnabled || config.gameAutoCashOutEnabled) {
                resolvedClaim = true
                invalidateTimedCashOut(
                    if (config.gameAutoCashOutEnabled) "External Game Auto Cash Out active" else "Timed Auto Cashout disabled before execution",
                    markSignatureInvalid = false
                )
                return
            }
            if (!_state.value.isRunning || sessionIntentionallyStopped ||
                repository.isAppExited() ||
                activeSessionSnapshot?.sessionActive == false
            ) {
                resolvedClaim = true
                invalidateTimedCashOut("Session inactive before timed cashout", markSignatureInvalid = true)
                return
            }
            if (activeSessionSnapshot?.recoveryState == GameRecoveryState.GAME_MISSING ||
                hasActiveRecoveryFlow()
            ) {
                resolvedClaim = true
                markTimedCashOutRetryPending(
                    expectedBetId = expectedBetId,
                    reason = "Waiting for game recovery",
                    resetRequested = false,
                    pausedForRecovery = true
                )
                repository.log(LogCategory.SKIP, "Timed Cash Out paused (RETRY_PENDING): game recovering")
                return
            }

            val currentScheduler = scheduler
            val currentDriver = driver
            if (currentScheduler == null || currentDriver == null) {
                resolvedClaim = true
                markTimedCashOutRetryPending(
                    expectedBetId = expectedBetId,
                    reason = "Accessibility service reconnecting",
                    resetRequested = false,
                    pausedForRecovery = true
                )
                return
            }

            if (isBetActionPending || isBetExecutionQueuedOrRunning || acoConfigRunning.get()) {
                resolvedClaim = true
                val quickRetried = scheduleTimedCashOutRetry(
                    expectedBetId = expectedBetId,
                    reason = "Bet or Auto Cash Out setup active",
                    callerJob = callerJob
                )
                if (!quickRetried) {
                    markTimedCashOutRetryPending(
                        expectedBetId = expectedBetId,
                        reason = "Waiting for Bet / Auto Cash Out setup"
                    )
                }
                repository.log(
                    LogCategory.SKIP,
                    if (quickRetried) "Timed Cash Out retrying after active Bet / Auto Cash Out action"
                    else "Timed Cash Out waiting (RETRY_PENDING) for active Bet / Auto Cash Out action"
                )
                return
            }

            // Reconcile latest screen state before acquiring the dedicated CASHOUT HAND execution lock
            val cashOutPanel = activeCashOutTargetBounds()
            val freshMap = currentScheduler.runScan(ScanReason.CONTEXT_CHANGE_S5, null, cashOutPanel)

            if (!cashOutMutex.tryLock()) {
                resolvedClaim = true
                val quickRetried = scheduleTimedCashOutRetry(
                    expectedBetId = expectedBetId,
                    reason = "CASHOUT hand busy",
                    callerJob = callerJob
                )
                if (!quickRetried) {
                    markTimedCashOutRetryPending(
                        expectedBetId = expectedBetId,
                        reason = "Waiting for CASHOUT hand lock"
                    )
                }
                repository.log(
                    LogCategory.SKIP,
                    if (quickRetried) "Timed Cash Out retrying: CASHOUT hand busy"
                    else "Timed Cash Out waiting (RETRY_PENDING): CASHOUT hand busy"
                )
                return
            }

            try {
                val latestConfig = repository.getConfig()
                val currentBet = activeBet
                val stillValid = isTimedSessionStillValid(expectedBetId)
                val snap = activeSessionSnapshot
                val platformMatchesGame = freshMap.packageName.equals(claimedSession.platformPackage, ignoreCase = true) &&
                    !isTimedSessionGameChanged(claimedSession, freshMap) &&
                    (snap == null || !snap.hasIdentifiedGameAndPlatform ||
                        (recoveryManager.isSameBettingPlatform(snap, freshMap) && !recoveryManager.isWrongGameActive(snap, freshMap)))
                val platformOk = freshMap.gameWindowFound && platformMatchesGame
                val genuinelyChangedPlatform = freshMap.gameWindowFound && !platformMatchesGame
                val sameRoundInFlight = freshMap.phase == GamePhase.IN_FLIGHT &&
                    isSameTimedRound(claimedSession, currentBet, freshMap)
                val betMatches = currentBet != null &&
                    currentBet.roundSignature == claimedSession.roundSignature &&
                    currentBet.roundSignature !in settledBetSignatures &&
                    currentBet.roundSignature !in timedCashOutInvalidatedSignatures &&
                    currentBet.roundSignature !in cashOutExecutedSignatures
                val notAlreadyCashedOut = currentBet?.observedCashOutMultiplier == null &&
                    currentBet?.observedWinAmount == null &&
                    (freshMap.phase == GamePhase.UNKNOWN || freshMap.cashOutButton != null ||
                        (freshMap.cashedOutMultiplier == null && freshMap.winBannerAmount == null))
                val autoCashOutAlreadyHit = freshMap.autoCashOutState == SwitchState.ON && run {
                    val autoTarget = freshMap.autoCashOutTarget
                        ?: latestConfig.gameAutoCashOutTarget.takeIf { latestConfig.gameAutoCashOutEnabled }
                    val live = freshMap.liveMultiplier
                    autoTarget != null && live != null && live >= autoTarget - 0.02
                }
                val cashOutBtn = freshMap.cashOutButton?.takeIf {
                    it.isVisible && it.isEnabled && !it.bounds.isEmpty &&
                        (it.isClickable || it.className.contains("Button", ignoreCase = true) || it.nodeId.startsWith("ocr_"))
                }
                val cashOutPanelBounds = activeCashOutTargetBounds()
                val overlapsBetOrCancel = cashOutPanelBounds != null && (
                    freshMap.betButton?.bounds?.overlaps(cashOutPanelBounds) == true ||
                        freshMap.cancelButton?.bounds?.overlaps(cashOutPanelBounds) == true ||
                        freshMap.stakeField?.bounds?.overlaps(cashOutPanelBounds) == true ||
                        freshMap.autoTabButton?.bounds?.overlaps(cashOutPanelBounds) == true ||
                        freshMap.autoCashOutSwitchTarget?.bounds?.overlaps(cashOutPanelBounds) == true ||
                        freshMap.autoCashOutTargetField?.bounds?.overlaps(cashOutPanelBounds) == true ||
                        calibratedBetBounds?.let { !it.isEmpty && it.overlaps(cashOutPanelBounds) } == true
                    )
                val calibratedFallback = if (
                    cashOutBtn == null &&
                    cashOutPanelBounds != null &&
                    !overlapsBetOrCancel
                ) {
                    cashOutPanelBounds
                } else {
                    null
                }

                if (!stillValid ||
                    !latestConfig.timedAutoCashOutEnabled ||
                    latestConfig.gameAutoCashOutEnabled ||
                    !_state.value.isRunning ||
                    sessionIntentionallyStopped ||
                    repository.isAppExited() ||
                    activeSessionSnapshot?.sessionActive == false ||
                    activeSessionSnapshot?.recoveryState == GameRecoveryState.GAME_MISSING ||
                    hasActiveRecoveryFlow() ||
                    !platformOk ||
                    !sameRoundInFlight ||
                    !betMatches ||
                    !notAlreadyCashedOut ||
                    autoCashOutAlreadyHit ||
                    isCashOutActionPending ||
                    (cashOutBtn == null && calibratedFallback == null)
                ) {
                    val hardStopped = !stillValid ||
                        !latestConfig.timedAutoCashOutEnabled ||
                        latestConfig.gameAutoCashOutEnabled ||
                        !_state.value.isRunning ||
                        sessionIntentionallyStopped ||
                        repository.isAppExited() ||
                        activeSessionSnapshot?.sessionActive == false ||
                        genuinelyChangedPlatform ||
                        !betMatches ||
                        !notAlreadyCashedOut ||
                        autoCashOutAlreadyHit ||
                        freshMap.phase == GamePhase.CRASHED ||
                        freshMap.phase == GamePhase.BETTING_OPEN
                    if (!hardStopped) {
                        resolvedClaim = true
                        val recoveryLike = !freshMap.gameWindowFound ||
                            activeSessionSnapshot?.recoveryState == GameRecoveryState.GAME_MISSING ||
                            hasActiveRecoveryFlow()
                        val reason = when {
                            recoveryLike -> "waiting for game recovery"
                            isCashOutActionPending -> "cashOutBusy"
                            freshMap.phase == GamePhase.UNKNOWN -> "transient phase=UNKNOWN"
                            else -> "noCashOutTarget"
                        }
                        val quickRetried = if (recoveryLike) false else scheduleTimedCashOutRetry(
                            expectedBetId = expectedBetId,
                            reason = reason,
                            callerJob = callerJob
                        )
                        if (!quickRetried) {
                            markTimedCashOutRetryPending(
                                expectedBetId = expectedBetId,
                                reason = reason,
                                resetRequested = false,
                                pausedForRecovery = recoveryLike
                            )
                        }
                        repository.log(
                            LogCategory.SKIP,
                            if (quickRetried) "Timed Cash Out retrying at expiry"
                            else "Timed Cash Out waiting (RETRY_PENDING) at expiry",
                            "reason=$reason phase=${freshMap.phase}"
                        )
                        _state.update {
                            it.copy(
                                cashOutHandStage = CashOutHandStage.RETRY_PENDING,
                                cashOutHandStatusText = "Retrying Cash Out"
                            )
                        }
                        return
                    }
                    val failReasons = buildList {
                        if (!stillValid) add("sessionInvalid")
                        if (!latestConfig.timedAutoCashOutEnabled) add("disabled")
                        if (latestConfig.gameAutoCashOutEnabled) add("gameAutoCashOutEnabled")
                        if (!_state.value.isRunning) add("stopped")
                        if (genuinelyChangedPlatform) add("platformChanged")
                        if (!sameRoundInFlight) add("phase=${freshMap.phase}")
                        if (!betMatches) add("betMismatch")
                        if (!notAlreadyCashedOut) add("alreadyCashedOut")
                        if (autoCashOutAlreadyHit) add("builtInAutoHit")
                        if (isCashOutActionPending) add("cashOutBusy")
                        if (cashOutBtn == null && calibratedFallback == null) add("noCashOutTarget")
                    }.joinToString(",")
                    resolvedClaim = true
                    val markInvalid = latestConfig.timedAutoCashOutEnabled && !latestConfig.gameAutoCashOutEnabled
                    repository.log(LogCategory.SKIP, "Timed Cash Out skipped at expiry", failReasons)
                    _state.update {
                        it.copy(cashOutHandStatusText = "Skipped ($failReasons)")
                    }
                    invalidateTimedCashOut("Timed Cash Out validation failed: $failReasons", markSignatureInvalid = markInvalid)
                    return
                }

                val claimedForClick = claimTimedSessionForClick(expectedBetId)
                if (!claimedForClick) {
                    resolvedClaim = true
                    return
                }

                isCashOutActionPending = true
                var executedSuccessfully = false
                try {
                    _state.update {
                        it.copy(
                            cashOutHandState = FloatingHandState.LOCKED,
                            cashOutHandStatusText = "Cash Out"
                        )
                    }
                    val clickResult = currentDriver.clickCalibratedCashOut(
                        target = cashOutBtn,
                        fallbackBounds = calibratedFallback,
                        sourceFunction = "AutomationEngine.executeTimedCashOutIfValid"
                    )
                    val secLabel = formatTimedSeconds(latestConfig.timedAutoCashOutSeconds)
                    val multLabel = freshMap.liveMultiplier?.let { "${StakeCalculator.formatStake(it)}x" } ?: "in-flight"
                    if (clickResult.isProceedable) {
                        executedSuccessfully = true
                        resolvedClaim = true
                        markTimedCashOutExecuted(claimedSession.roundSignature)
                        repository.log(
                            LogCategory.BET,
                            "Timed Cash Out requested via CASHOUT hand (${secLabel}s)",
                            "Multiplier=$multLabel · method=${clickResult.outcome}"
                        )
                        _state.update {
                            it.copy(
                                statusLine = "Timed Cash Out requested (${secLabel}s)",
                                cashOutHandStage = CashOutHandStage.CASHOUT_EXECUTED
                            )
                        }
                    } else {
                        resolvedClaim = true
                        val totalFailures = recordTimedCashOutClickFailure(expectedBetId)
                        if (totalFailures < MAX_TIMED_CASHOUT_TOTAL_CLICK_FAILURES) {
                            val quickRetried = scheduleTimedCashOutRetry(
                                expectedBetId = expectedBetId,
                                reason = "tap rejected: ${clickResult.reason}",
                                resetRequested = true,
                                callerJob = callerJob
                            )
                            if (!quickRetried) {
                                markTimedCashOutRetryPending(
                                    expectedBetId = expectedBetId,
                                    reason = "tap rejected: ${clickResult.reason}",
                                    resetRequested = true
                                )
                            }
                            repository.log(
                                LogCategory.SKIP,
                                if (quickRetried) "Timed Cash Out tap rejected, retrying ($totalFailures/$MAX_TIMED_CASHOUT_TOTAL_CLICK_FAILURES): ${clickResult.reason}"
                                else "Timed Cash Out tap rejected, waiting for fresh scan ($totalFailures/$MAX_TIMED_CASHOUT_TOTAL_CLICK_FAILURES): ${clickResult.reason}",
                                "Multiplier=$multLabel"
                            )
                            _state.update {
                                it.copy(
                                    statusLine = "Timed Cash Out retrying: ${clickResult.reason}",
                                    cashOutHandStage = CashOutHandStage.RETRY_PENDING
                                )
                            }
                        } else {
                            repository.log(
                                LogCategory.SKIP,
                                "Timed Cash Out tap rejected after $totalFailures attempts: ${clickResult.reason}",
                                "Multiplier=$multLabel"
                            )
                            _state.update {
                                it.copy(
                                    statusLine = "Timed Cash Out failed: ${clickResult.reason}",
                                    cashOutHandStatusText = "Skipped (tapRejected)"
                                )
                            }
                            invalidateTimedCashOut("Timed Cash Out tap rejected after max attempts: ${clickResult.reason}", markSignatureInvalid = true)
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!executedSuccessfully) {
                        resolvedClaim = true
                        val hasActiveRetry = synchronized(timedStateLock) {
                            val cur = timedCashOutSession
                            cur != null && cur.betId == expectedBetId && cur.retryJob?.isActive == true
                        }
                        if (!hasActiveRetry) {
                            markTimedCashOutRetryPending(
                                expectedBetId = expectedBetId,
                                reason = "cancelled during click",
                                resetRequested = true
                            )
                        }
                    }
                    throw e
                } catch (e: Exception) {
                    if (!executedSuccessfully) {
                        resolvedClaim = true
                        val totalFailures = recordTimedCashOutClickFailure(expectedBetId)
                        if (totalFailures < MAX_TIMED_CASHOUT_TOTAL_CLICK_FAILURES) {
                            markTimedCashOutRetryPending(
                                expectedBetId = expectedBetId,
                                reason = "tap error: ${e.message}",
                                resetRequested = true
                            )
                        } else {
                            invalidateTimedCashOut("Timed Cash Out tap error after max attempts: ${e.message}", markSignatureInvalid = true)
                        }
                    }
                    repository.log(LogCategory.ERROR, "Timed Cash Out click error: ${e.message}")
                } finally {
                    isCashOutActionPending = false
                    _state.update {
                        it.copy(
                            cashOutHandState = if (executedSuccessfully || it.phase == GamePhase.IN_FLIGHT) FloatingHandState.LOCKED else FloatingHandState.WAITING,
                            cashOutHandStatusText = when {
                                executedSuccessfully -> "Cash Out executed"
                                it.cashOutHandStage == CashOutHandStage.RETRY_PENDING -> "Retrying Cash Out"
                                it.phase == GamePhase.IN_FLIGHT -> "Requested"
                                else -> "Waiting"
                            },
                            cashOutHandStage = if (executedSuccessfully) CashOutHandStage.CASHOUT_EXECUTED else it.cashOutHandStage
                        )
                    }
                }
            } finally {
                cashOutMutex.unlock()
            }
        } finally {
            if (!resolvedClaim) {
                markTimedCashOutRetryPending(
                    expectedBetId = expectedBetId,
                    reason = "execution interrupted",
                    resetRequested = true
                )
            }
        }
    }

    private fun computeCashOutHandStage(
        activeBet: ActiveBetRecord?,
        map: ScreenMap,
        alreadyCashedOut: Boolean
    ): CashOutHandStage = synchronized(timedStateLock) {
        if (isCashOutActionPending || alreadyCashedOut) {
            return@synchronized CashOutHandStage.CASHOUT_EXECUTED
        }
        val session = timedCashOutSession
        if (activeBet == null) {
            return@synchronized lastRoundCashOutStageOverride ?: CashOutHandStage.WAITING_FOR_CONFIRMED_BET
        }
        val sig = activeBet.roundSignature
        if (sig in cashOutExecutedSignatures) {
            return@synchronized CashOutHandStage.CASHOUT_EXECUTED
        }
        if ((session != null && session.invalidated) || sig in timedCashOutInvalidatedSignatures) {
            return@synchronized CashOutHandStage.ROUND_ENDED_OR_CANCELLED
        }
        if (session != null && session.roundSignature == sig && !session.invalidated && !session.cashOutRequested && session.retryPending) {
            return@synchronized CashOutHandStage.RETRY_PENDING
        }
        if (map.phase != GamePhase.IN_FLIGHT) {
            return@synchronized CashOutHandStage.WAITING_FOR_ACTIVE_FLIGHT
        }
        if (session != null && session.flightUpwardConfirmed) {
            return@synchronized CashOutHandStage.COUNTDOWN_RUNNING
        }
        CashOutHandStage.WAITING_FOR_MOVING_MULTIPLIER
    }

    private fun suspendTimedCashOutForRecovery(reason: String) {
        synchronized(timedStateLock) {
            val cur = timedCashOutSession ?: return@synchronized
            if (cur.invalidated || cur.cashOutRequested) return@synchronized
            cur.pausedForRecovery = true
            cur.retryPending = true
            cur.retryPendingReason = reason
            cur.dispatchAttempted = false
            cur.timerJob?.cancel()
            cur.timerJob = null
            cur.retryJob?.cancel()
            cur.retryJob = null
        }
    }

    private fun markTimedCashOutRetryPending(
        expectedBetId: String,
        reason: String,
        resetRequested: Boolean = false,
        pausedForRecovery: Boolean = false
    ) {
        synchronized(timedStateLock) {
            val cur = timedCashOutSession ?: return@synchronized
            if (cur.betId != expectedBetId || cur.invalidated) return@synchronized
            cur.dispatchAttempted = false
            if (resetRequested) {
                cur.cashOutRequested = false
            }
            if (pausedForRecovery) {
                cur.pausedForRecovery = true
                cur.timerJob?.cancel()
                cur.timerJob = null
            }
            cur.retryPending = true
            cur.retryPendingReason = reason
            cur.invalidatedReason = "RETRY_PENDING: $reason"
            cur.retryJob?.cancel()
            cur.retryJob = null
        }
    }

    private fun recordTimedCashOutClickFailure(expectedBetId: String): Int = synchronized(timedStateLock) {
        val cur = timedCashOutSession ?: return@synchronized MAX_TIMED_CASHOUT_TOTAL_CLICK_FAILURES
        if (cur.betId != expectedBetId) return@synchronized MAX_TIMED_CASHOUT_TOTAL_CLICK_FAILURES
        cur.clickFailureCount++
        cur.clickFailureCount
    }

    private fun invalidateTimedCashOut(reason: String, markSignatureInvalid: Boolean = true) {
        synchronized(timedStateLock) {
            val cur = timedCashOutSession
            if (cur != null) {
                cur.invalidated = true
                cur.invalidatedReason = reason
                cur.timerJob?.cancel()
                cur.retryJob?.cancel()
                if (markSignatureInvalid) {
                    timedCashOutInvalidatedSignatures.add(cur.roundSignature)
                    if (cur.roundSignature !in cashOutExecutedSignatures) {
                        lastRoundCashOutStageOverride = CashOutHandStage.ROUND_ENDED_OR_CANCELLED
                    }
                }
                timedCashOutSession = null
            } else if (markSignatureInvalid) {
                activeBet?.roundSignature?.let { sig ->
                    timedCashOutInvalidatedSignatures.add(sig)
                    if (sig !in cashOutExecutedSignatures) {
                        lastRoundCashOutStageOverride = CashOutHandStage.ROUND_ENDED_OR_CANCELLED
                    }
                }
            }
        }
    }

    private fun isSameTimedRound(
        session: TimedCashOutSession?,
        currentBet: ActiveBetRecord?,
        map: ScreenMap
    ): Boolean {
        if (session != null && (
                !map.packageName.equals(session.platformPackage, ignoreCase = true) ||
                    isTimedSessionGameChanged(session, map)
                )
        ) {
            return false
        }
        val expectedEpoch = currentBet?.roundEpochId ?: 0L
        return if (expectedEpoch > 0L) {
            roundEpochCounter == expectedEpoch
        } else {
            val expectedKey = session?.roundKey ?: currentBet?.roundSignature ?: return false
            computeRoundKey(map) == expectedKey
        }
    }

    private fun scheduleTimedCashOutRetry(
        expectedBetId: String,
        reason: String,
        resetRequested: Boolean = false,
        callerJob: kotlinx.coroutines.Job? = null
    ): Boolean {
        val scheduled = synchronized(timedStateLock) {
            val cur = timedCashOutSession ?: return@synchronized false
            if (cur.betId != expectedBetId || cur.invalidated) return@synchronized false
            if (cur.expiryRetryCount >= MAX_TIMED_CASHOUT_EXPIRY_RETRIES) return@synchronized false
            cur.expiryRetryCount++
            cur.dispatchAttempted = false
            cur.retryPending = true
            cur.retryPendingReason = reason
            if (resetRequested) {
                cur.cashOutRequested = false
            }
            cur.invalidatedReason = "Retry ${cur.expiryRetryCount}/$MAX_TIMED_CASHOUT_EXPIRY_RETRIES: $reason"
            val prevRetryJob = cur.retryJob
            if (prevRetryJob != null && prevRetryJob != callerJob) {
                prevRetryJob.cancel()
            }
            cur.retryJob = scope.launch {
                kotlinx.coroutines.delay(TIMED_CASHOUT_EXPIRY_RETRY_DELAY_MS)
                executeTimedCashOutIfValid(expectedBetId)
            }
            true
        }
        return scheduled
    }

    private fun isTimedSessionGameChanged(session: TimedCashOutSession, map: ScreenMap): Boolean {
        val sId = session.gameId?.trim()?.lowercase()
        val mId = map.detectedGameId?.trim()?.lowercase()
        if (!sId.isNullOrBlank() && sId != "unknown" && !mId.isNullOrBlank() && mId != "unknown" && sId != mId) {
            return true
        }
        val sName = session.gameName.trim()
        val mName = map.gameName.trim()
        return sName.isNotBlank() && mName.isNotBlank() &&
            !sName.equals("Crash Game", ignoreCase = true) &&
            !mName.equals("Crash Game", ignoreCase = true) &&
            !sName.equals(mName, ignoreCase = true)
    }

    private fun formatTimedSeconds(seconds: Double): String =
        if (seconds % 1.0 == 0.0) seconds.toInt().toString() else seconds.toString()

    private fun PersistedBetSnapshot.toActiveBetRecord(): ActiveBetRecord = ActiveBetRecord(
        roundSignature = roundSignature,
        stake = stake,
        targetMultiplier = targetMultiplier,
        strategyName = strategyName,
        placedAtMs = placedAtMs,
        balanceBeforeBet = balanceBeforeBet,
        balanceAfterConfirm = balanceAfterConfirm,
        autoCashOutStateAtBet = autoCashOutStateAtBet,
        autoCashOutTargetAtBet = autoCashOutTargetAtBet,
        observedCashOutMultiplier = observedCashOutMultiplier,
        observedWinAmount = observedWinAmount,
        latestObservedBalance = latestObservedBalance,
        strategyDbId = strategyDbId,
        canonicalStrategyId = canonicalStrategyId,
        isTapUncertain = isTapUncertain,
        roundEpochId = roundEpochId,
        awaitingDelayedCrashRead = awaitingDelayedCrashRead,
        baseStakeAtBet = baseStakeAtBet,
        afterLossModeAtBet = afterLossModeAtBet,
        addAmountAtBet = addAmountAtBet,
        stopAfterLossesAtBet = stopAfterLossesAtBet,
        resetAfterWinAtBet = resetAfterWinAtBet,
        continuousRecoveryEnabledAtBet = continuousRecoveryEnabledAtBet,
        timedAutoCashOutEnabledAtBet = timedAutoCashOutEnabledAtBet,
        gameId = gameId,
        progressionVersionAtBet = progressionVersionAtBet
    )

    private fun clearPreEditJobIfCurrent(self: kotlinx.coroutines.Job?) {
        synchronized(preEditJobLock) {
            if (preEditJob === self) {
                preEditJob = null
                activePreEditKey = null
                activePreEditCoreKey = null
            }
            if (handoverPreEditJob === self) {
                handoverPreEditJob = null
            }
            if (cancelledPreEditToJoin === self) {
                cancelledPreEditToJoin = null
            }
        }
    }

    private fun resetTimedCashOutState() {
        synchronized(timedStateLock) {
            timedCashOutSession?.timerJob?.cancel()
            timedCashOutSession?.retryJob?.cancel()
            timedCashOutSession = null
            timedCashOutInvalidatedSignatures.clear()
            cashOutExecutedSignatures.clear()
            lastRoundCashOutStageOverride = null
        }
    }

    private fun isSignatureCashedOut(signature: String): Boolean = synchronized(timedStateLock) {
        signature in cashOutExecutedSignatures
    }

    private fun markManualCashOutExecuted(signature: String?) {
        synchronized(timedStateLock) {
            signature?.let { cashOutExecutedSignatures.add(it) }
            lastRoundCashOutStageOverride = CashOutHandStage.CASHOUT_EXECUTED
        }
    }

    private fun isTimedCountdownCancelledOrDone(betId: String): Boolean = synchronized(timedStateLock) {
        val cur = timedCashOutSession
        cur == null || cur.betId != betId || cur.invalidated || cur.cashOutRequested || cur.dispatchAttempted || cur.pausedForRecovery
    }

    private fun claimTimedSessionForExecution(expectedBetId: String): TimedCashOutSession? = synchronized(timedStateLock) {
        val s = timedCashOutSession ?: return@synchronized null
        if (s.betId != expectedBetId || s.invalidated || !s.flightUpwardConfirmed || s.cashOutRequested || s.dispatchAttempted) {
            return@synchronized null
        }
        val startedAt = s.startedElapsedMs ?: return@synchronized null
        if (elapsedRealtimeProvider() < startedAt + s.configuredDelayMs) {
            return@synchronized null
        }
        s.dispatchAttempted = true
        s
    }

    private fun isTimedSessionStillValid(expectedBetId: String): Boolean = synchronized(timedStateLock) {
        val cur = timedCashOutSession
        cur != null &&
            cur.betId == expectedBetId &&
            !cur.invalidated &&
            !cur.cashOutRequested
    }

    private fun claimTimedSessionForClick(expectedBetId: String): Boolean = synchronized(timedStateLock) {
        val cur = timedCashOutSession
        if (cur != null && cur.betId == expectedBetId && !cur.invalidated && !cur.cashOutRequested) {
            cur.cashOutRequested = true
            true
        } else {
            false
        }
    }

    private fun markTimedCashOutExecuted(signature: String) {
        synchronized(timedStateLock) {
            cashOutExecutedSignatures.add(signature)
            timedCashOutInvalidatedSignatures.add(signature)
            timedCashOutSession?.timerJob?.cancel()
            timedCashOutSession?.retryJob?.cancel()
            timedCashOutSession = null
            lastRoundCashOutStageOverride = CashOutHandStage.CASHOUT_EXECUTED
        }
    }

    companion object {
        private const val MAX_TIMED_CASHOUT_UNKNOWN_SCANS = 3
        private const val MAX_TIMED_CASHOUT_EXPIRY_RETRIES = 4
        private const val MAX_TIMED_CASHOUT_TOTAL_CLICK_FAILURES = 8
        private const val TIMED_CASHOUT_EXPIRY_RETRY_DELAY_MS = 120L
        private const val ACO_MONITOR_INTERVAL_MS = 2_000L
        private const val ACO_MONITOR_SUSPENDED_RETRY_MS = 2_500L
        private const val ACO_PRIORITY_WAIT_TIMEOUT_MS = 3_000L

        private fun createDefaultScope(): CoroutineScope {
            val handler = CoroutineExceptionHandler { _, throwable ->
                android.util.Log.e("BetManagerEngine", "Uncaught coroutine error in AutomationEngine", throwable)
                com.example.diagnostics.AppDiagnostics.recordCoroutineException(null, "AutomationEngine", throwable)
            }
            return CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        }
    }
}
