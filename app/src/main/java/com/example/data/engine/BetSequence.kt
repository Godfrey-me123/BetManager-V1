package com.example.data.engine

import com.example.data.local.AuthoritativeProgression
import com.example.data.model.LogCategory
import com.example.data.model.StrategyConfig
import com.example.service.AccessibilityController
import com.example.service.AutoTouchDriver
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ScanReason
import com.example.service.ScanScheduler
import com.example.service.StakeSyncResult
import kotlinx.coroutines.delay
import kotlin.math.abs

data class BetExecutionTimings(
    val signalDetectedAtMs: Long = 0L,
    val signalQualifiedAtMs: Long = 0L,
    val executionRequestedAtMs: Long = 0L,
    val ownershipRequestedAtMs: Long = 0L,
    val ownershipAcquiredAtMs: Long = 0L,
    val strategyEvaluatedAtMs: Long = 0L,
    val stakeCalculatedAtMs: Long = 0L,
    val stakePreparedAtMs: Long = 0L,
    val preparedStakeValidatedAtMs: Long = 0L,
    val freshScreenScanCompletedAtMs: Long = 0L,
    val betButtonValidatedAtMs: Long = 0L,
    val stakeSyncCompletedAtMs: Long = 0L,
    val stakeVerifiedAtMs: Long = 0L,
    val keyboardDismissedAtMs: Long = 0L,
    val layoutSettledAtMs: Long = 0L,
    val betTapDispatchedAtMs: Long = 0L,
    val betAcceptanceConfirmedAtMs: Long = 0L,
    val usedPreparedStakeFastPath: Boolean = false,
    val preEditWaitMs: Long = 0L,
    val freshScanStartedAtMs: Long = 0L,
    val progressionCheckCompletedAtMs: Long = 0L
) {
    val strategyToRequestMs: Long
        get() {
            val start = if (signalQualifiedAtMs > 0L) signalQualifiedAtMs else signalDetectedAtMs
            return if (executionRequestedAtMs > 0L && start >= 0L && executionRequestedAtMs >= start) {
                (executionRequestedAtMs - start).coerceAtLeast(0L)
            } else 0L
        }

    val freshScanDurationMs: Long
        get() = if (freshScreenScanCompletedAtMs > 0L && freshScanStartedAtMs > 0L && freshScreenScanCompletedAtMs >= freshScanStartedAtMs) {
            (freshScreenScanCompletedAtMs - freshScanStartedAtMs).coerceAtLeast(0L)
        } else 0L

    val progressionCheckDurationMs: Long
        get() {
            val start = if (stakeVerifiedAtMs > 0L) stakeVerifiedAtMs else stakeCalculatedAtMs
            return if (progressionCheckCompletedAtMs > 0L && start > 0L && progressionCheckCompletedAtMs >= start) {
                (progressionCheckCompletedAtMs - start).coerceAtLeast(0L)
            } else 0L
        }

    val ownershipWaitMs: Long
        get() {
            val req = if (ownershipRequestedAtMs > 0L) ownershipRequestedAtMs else executionRequestedAtMs
            return if (ownershipAcquiredAtMs >= req && req >= 0L) {
                (ownershipAcquiredAtMs - req).coerceAtLeast(0L)
            } else 0L
        }

    val signalRecognitionDurationMs: Long
        get() = if (signalQualifiedAtMs > 0L && signalDetectedAtMs > 0L && signalQualifiedAtMs >= signalDetectedAtMs) {
            (signalQualifiedAtMs - signalDetectedAtMs).coerceAtLeast(0L)
        } else 0L

    val strategyEvaluationDurationMs: Long
        get() {
            val start = if (signalQualifiedAtMs > 0L) signalQualifiedAtMs else signalDetectedAtMs
            return if (strategyEvaluatedAtMs > 0L && strategyEvaluatedAtMs >= start && start >= 0L) {
                (strategyEvaluatedAtMs - start).coerceAtLeast(0L)
            } else 0L
        }

    val stakeCalculationDurationMs: Long
        get() {
            val start = if (strategyEvaluatedAtMs > 0L) strategyEvaluatedAtMs else (if (signalQualifiedAtMs > 0L) signalQualifiedAtMs else signalDetectedAtMs)
            return if (stakeCalculatedAtMs > 0L && stakeCalculatedAtMs >= start && start >= 0L) {
                (stakeCalculatedAtMs - start).coerceAtLeast(0L)
            } else 0L
        }

    val stakePreparationDurationMs: Long
        get() = when {
            stakePreparedAtMs <= 0L -> 0L
            preparedStakeValidatedAtMs > 0L && preparedStakeValidatedAtMs >= ownershipAcquiredAtMs && ownershipAcquiredAtMs >= 0L ->
                (preparedStakeValidatedAtMs - ownershipAcquiredAtMs).coerceAtLeast(0L)
            stakeCalculatedAtMs > 0L && stakePreparedAtMs >= stakeCalculatedAtMs ->
                (stakePreparedAtMs - stakeCalculatedAtMs).coerceAtLeast(0L)
            else -> 0L
        }

    val stakeSyncDurationMs: Long
        get() = if (!usedPreparedStakeFastPath &&
            stakeSyncCompletedAtMs > 0L &&
            stakeSyncCompletedAtMs >= ownershipAcquiredAtMs &&
            ownershipAcquiredAtMs >= 0L
        ) {
            (stakeSyncCompletedAtMs - ownershipAcquiredAtMs).coerceAtLeast(0L)
        } else 0L

    val stakeVerifyDurationMs: Long
        get() = when {
            stakeVerifiedAtMs <= 0L -> 0L
            usedPreparedStakeFastPath && preparedStakeValidatedAtMs > 0L && stakeVerifiedAtMs >= preparedStakeValidatedAtMs ->
                (stakeVerifiedAtMs - preparedStakeValidatedAtMs).coerceAtLeast(0L)
            stakeSyncCompletedAtMs >= 0L && stakeVerifiedAtMs >= stakeSyncCompletedAtMs ->
                (stakeVerifiedAtMs - stakeSyncCompletedAtMs).coerceAtLeast(0L)
            else -> 0L
        }

    val keyboardDismissalDurationMs: Long
        get() = if (keyboardDismissedAtMs > 0L && keyboardDismissedAtMs >= stakeSyncCompletedAtMs && stakeSyncCompletedAtMs >= 0L) {
            (keyboardDismissedAtMs - stakeSyncCompletedAtMs).coerceAtLeast(0L)
        } else 0L

    val layoutSettlingDurationMs: Long
        get() {
            val start = if (keyboardDismissedAtMs > 0L) keyboardDismissedAtMs else stakeSyncCompletedAtMs
            return if (layoutSettledAtMs > 0L && layoutSettledAtMs >= start && start >= 0L) {
                (layoutSettledAtMs - start).coerceAtLeast(0L)
            } else 0L
        }

    val betButtonValidationDurationMs: Long
        get() {
            val start = if (freshScreenScanCompletedAtMs > 0L) freshScreenScanCompletedAtMs else ownershipAcquiredAtMs
            return if (betButtonValidatedAtMs > 0L && betButtonValidatedAtMs >= start && start >= 0L) {
                (betButtonValidatedAtMs - start).coerceAtLeast(0L)
            } else 0L
        }

    val tapDispatchDelayMs: Long
        get() = if (betTapDispatchedAtMs > 0L && stakeVerifiedAtMs >= 0L && betTapDispatchedAtMs >= stakeVerifiedAtMs) {
            (betTapDispatchedAtMs - stakeVerifiedAtMs).coerceAtLeast(0L)
        } else 0L

    val betDispatchDurationMs: Long
        get() = tapDispatchDelayMs

    val qualificationToTapTotalMs: Long
        get() {
            val qualified = if (signalQualifiedAtMs > 0L) signalQualifiedAtMs else signalDetectedAtMs
            return if (betTapDispatchedAtMs > 0L && qualified >= 0L && betTapDispatchedAtMs >= qualified) {
                (betTapDispatchedAtMs - qualified).coerceAtLeast(0L)
            } else 0L
        }

    val signalToTapTotalMs: Long
        get() = if (betTapDispatchedAtMs > 0L && signalDetectedAtMs >= 0L && betTapDispatchedAtMs >= signalDetectedAtMs) {
            (betTapDispatchedAtMs - signalDetectedAtMs).coerceAtLeast(0L)
        } else 0L

    val totalSignalToBetMs: Long
        get() = signalToTapTotalMs

    val acceptanceConfirmDurationMs: Long
        get() = if (betAcceptanceConfirmedAtMs > 0L && betTapDispatchedAtMs > 0L && betAcceptanceConfirmedAtMs >= betTapDispatchedAtMs) {
            (betAcceptanceConfirmedAtMs - betTapDispatchedAtMs).coerceAtLeast(0L)
        } else 0L

    fun stagesTimingSummary(): String {
        return "1.SignalRecog=${signalRecognitionDurationMs}ms, " +
            "2.StrategyEval=${strategyEvaluationDurationMs}ms, " +
            "3.StakeCalc=${stakeCalculationDurationMs}ms, " +
            "4.StakePrep=${stakePreparationDurationMs}ms, " +
            "5.StakeSync=${stakeSyncDurationMs}ms, " +
            "6.StakeVerify=${stakeVerifyDurationMs}ms, " +
            "7.KeyboardDismiss=${keyboardDismissalDurationMs}ms, " +
            "8.LayoutSettle=${layoutSettlingDurationMs}ms, " +
            "9.BetBtnVerify=${betButtonValidationDurationMs}ms, " +
            "10.BetDispatch=${betDispatchDurationMs}ms | " +
            "strategyToRequest=${strategyToRequestMs}ms, lockWait=${ownershipWaitMs}ms, " +
            "preEditWait=${preEditWaitMs}ms, stakeSync=${stakeSyncDurationMs}ms, " +
            "readBack=${stakeVerifyDurationMs}ms, layoutSettle=${layoutSettlingDurationMs}ms, " +
            "freshScan=${freshScanDurationMs}ms, progressionCheck=${progressionCheckDurationMs}ms, " +
            "betTap=${betDispatchDurationMs}ms, tapToConfirmation=${acceptanceConfirmDurationMs}ms, " +
            "totalSignalToTap=${signalToTapTotalMs}ms | " +
            "Total signalToBet=${signalToTapTotalMs}ms"
    }
}

data class BetAttemptResult(
    val placed: Boolean,
    val confirmed: Boolean,
    val stakeWanted: Double,
    val stakeReadBack: String = "",
    val reason: String,
    val usingHandIndex: Int = 1,
    val verifiedAutoCashOutState: com.example.service.SwitchState = com.example.service.SwitchState.UNREADABLE,
    val verifiedAutoCashOutTarget: Double? = null,
    val tapDispatched: Boolean = false,
    val timings: BetExecutionTimings = BetExecutionTimings(),
    val operationOrder: List<String> = emptyList()
)

/**
 * Single verified bet sequence (Section 5 & Section 6) with a 7-second pre-tap preparation budget.
 * Post-tap confirmation runs in its own separate polling window and never retries/duplicates the tap.
 * Focused purely on placing bets (no cash out logic).
 */
class BetSequence(
    private val driver: AutoTouchDriver,
    private val scheduler: ScanScheduler,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val onLog: suspend (LogCategory, String, String) -> Unit = { _, _, _ -> },
    private val authoritativeProgressionProvider: (() -> AuthoritativeProgression)? = null,
    private val hasContinuousRecoveryOwnerProvider: (() -> Boolean)? = null,
    private val onRecoveryStageChanged: ((RecoveryStageState) -> Unit)? = null
) {
    companion object {
        /**
         * Hard bound for the QUALIFIED → CALCULATE → EDIT → VERIFY → BET window. There is no
         * 12-second budget: the whole verified sequence must finish (or safely skip) inside this.
         */
        const val EXECUTION_WINDOW_MS = 3_500L
        const val TARGET_SIGNAL_TO_TAP_MS = 3_000L
        const val MAX_SYNC_ATTEMPTS = 2
    }

    val lastOperationOrder = mutableListOf<String>()
    val operationOrder: List<String> get() = lastOperationOrder.toList()

    suspend fun execute(
        config: StrategyConfig,
        stake: Double,
        isRunning: Boolean,
        hasActiveBet: Boolean,
        handLockedForRound: Boolean,
        todayProfit: Double,
        decision: StrategyDecision,
        isManualTrigger: Boolean = false,
        preferredBetBounds: RectBounds? = null,
        signalDetectedAtMs: Long = -1L,
        executionRequestedAtMs: Long = -1L,
        ownershipAcquiredAtMs: Long = -1L,
        authoritativeProgressionProvider: (() -> AuthoritativeProgression)? = null,
        hasContinuousRecoveryOwnerProvider: (() -> Boolean)? = null,
        onRecoveryStageChanged: ((RecoveryStageState) -> Unit)? = null,
        onTapDispatched: (() -> Unit)? = null,
        signalQualifiedAtMs: Long = -1L,
        ownershipRequestedAtMs: Long = -1L,
        gameId: String = "",
        sessionPackage: String = "",
        sessionGeneration: Long = 0L,
        preparedAutoCashOutState: com.example.service.SwitchState? = null,
        preparedAutoCashOutTarget: Double? = null,
        isRoundTransitionLocked: Boolean = false,
        strategyEvaluatedAtMs: Long = -1L,
        stakeCalculatedAtMs: Long = -1L,
        stakePreparedAtMs: Long = -1L,
        preEditWaitMs: Long = 0L
    ): BetAttemptResult {
        return try {
            executeInternal(
                config = config,
                stake = stake,
                isRunning = isRunning,
                hasActiveBet = hasActiveBet,
                handLockedForRound = handLockedForRound,
                todayProfit = todayProfit,
                decision = decision,
                isManualTrigger = isManualTrigger,
                preferredBetBounds = preferredBetBounds,
                signalDetectedAtMs = signalDetectedAtMs,
                executionRequestedAtMs = executionRequestedAtMs,
                ownershipAcquiredAtMs = ownershipAcquiredAtMs,
                authoritativeProgressionProvider = authoritativeProgressionProvider,
                hasContinuousRecoveryOwnerProvider = hasContinuousRecoveryOwnerProvider,
                onRecoveryStageChanged = onRecoveryStageChanged,
                onTapDispatched = onTapDispatched,
                signalQualifiedAtMs = signalQualifiedAtMs,
                ownershipRequestedAtMs = ownershipRequestedAtMs,
                gameId = gameId,
                sessionPackage = sessionPackage,
                sessionGeneration = sessionGeneration,
                preparedAutoCashOutState = preparedAutoCashOutState,
                preparedAutoCashOutTarget = preparedAutoCashOutTarget,
                isRoundTransitionLocked = isRoundTransitionLocked,
                strategyEvaluatedAtMs = strategyEvaluatedAtMs,
                stakeCalculatedAtMs = stakeCalculatedAtMs,
                stakePreparedAtMs = stakePreparedAtMs,
                preEditWaitMs = preEditWaitMs
            )
        } finally {
            if (driver.hasImeWindow()) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    driver.ensureImeDismissed(timeoutMs = 500L)
                }
            }
        }
    }

    private suspend fun executeInternal(
        config: StrategyConfig,
        stake: Double,
        isRunning: Boolean,
        hasActiveBet: Boolean,
        handLockedForRound: Boolean,
        todayProfit: Double,
        decision: StrategyDecision,
        isManualTrigger: Boolean = false,
        preferredBetBounds: RectBounds? = null,
        signalDetectedAtMs: Long = -1L,
        executionRequestedAtMs: Long = -1L,
        ownershipAcquiredAtMs: Long = -1L,
        authoritativeProgressionProvider: (() -> AuthoritativeProgression)? = null,
        hasContinuousRecoveryOwnerProvider: (() -> Boolean)? = null,
        onRecoveryStageChanged: ((RecoveryStageState) -> Unit)? = null,
        onTapDispatched: (() -> Unit)? = null,
        signalQualifiedAtMs: Long = -1L,
        ownershipRequestedAtMs: Long = -1L,
        gameId: String = "",
        sessionPackage: String = "",
        sessionGeneration: Long = 0L,
        preparedAutoCashOutState: com.example.service.SwitchState? = null,
        preparedAutoCashOutTarget: Double? = null,
        isRoundTransitionLocked: Boolean = false,
        strategyEvaluatedAtMs: Long = -1L,
        stakeCalculatedAtMs: Long = -1L,
        stakePreparedAtMs: Long = -1L,
        preEditWaitMs: Long = 0L
    ): BetAttemptResult {
        val timings = ExecutionTimingsBuilder(
            signalDetectedAtMs = if (signalDetectedAtMs >= 0L) signalDetectedAtMs else timeProvider(),
            signalQualifiedAtMs = if (signalQualifiedAtMs >= 0L) signalQualifiedAtMs else (if (signalDetectedAtMs >= 0L) signalDetectedAtMs else timeProvider()),
            executionRequestedAtMs = executionRequestedAtMs,
            ownershipRequestedAtMs = ownershipRequestedAtMs,
            ownershipAcquiredAtMs = if (ownershipAcquiredAtMs >= 0L) ownershipAcquiredAtMs else timeProvider(),
            strategyEvaluatedAtMs = strategyEvaluatedAtMs,
            stakeCalculatedAtMs = stakeCalculatedAtMs,
            stakePreparedAtMs = stakePreparedAtMs,
            preEditWaitMs = preEditWaitMs.coerceAtLeast(0L)
        )
        val acquiredAtMs = timings.ownershipAcquiredAtMs

        fun currentTimings(): BetExecutionTimings = timings.build()

        // Execution budget starts only after the valid signal is accepted and execution ownership is acquired.
        fun budgetExpired(): Boolean = (timeProvider() - acquiredAtMs) >= EXECUTION_WINDOW_MS

        // 1. Pre-checks
        if (!isRunning && !isManualTrigger) {
            return abort(stake, "Engine is paused", LogCategory.SKIP, timings = currentTimings())
        }
        if (hasActiveBet) {
            return abort(stake, "Bet already active for this round", LogCategory.SKIP, timings = currentTimings())
        }
        if (isRoundTransitionLocked) {
            return abort(stake, "Round transition lock active — waiting for confirmed new round", LogCategory.SKIP, timings = currentTimings())
        }
        if (stake <= 0.0) {
            return abort(stake, "Invalid stake amount", LogCategory.ERROR, timings = currentTimings())
        }
        if (config.dailyLossLimit > 0.0 && todayProfit <= -config.dailyLossLimit) {
            return abort(stake, "Stopped: daily loss limit reached", LogCategory.SKIP, timings = currentTimings())
        }
        if (config.dailyProfitTarget > 0.0 && todayProfit >= config.dailyProfitTarget) {
            return abort(stake, "Stopped: daily profit target reached", LogCategory.SKIP, timings = currentTimings())
        }

        // 2. Strategy decision
        if (!decision.shouldBet) {
            return abort(stake, decision.reason, LogCategory.SKIP, timings = currentTimings())
        }

        if (budgetExpired()) {
            return abort(stake, "Bet window budget expired waiting for execution", LogCategory.SKIP, timings = currentTimings())
        }

        if (driver.hasImeWindow()) {
            val imeClosed = driver.ensureImeDismissed(timeoutMs = 600L)
            if (!imeClosed) {
                return abort(
                    stake,
                    "Keyboard could not be closed before bet — aborting attempt cleanly",
                    LogCategory.SKIP,
                    timings = currentTimings()
                )
            }
        }

        // 3. Fresh lightweight scan (S2) to validate current betting window, stake node, and enabled BET button.
        timings.freshScanStartedAtMs = timeProvider()
        val scan = runFreshPreBetScan(config, preferredBetBounds, acquiredAtMs)
        timings.freshScreenScanCompletedAtMs = timeProvider()
        driver.lastScreenContext = scan
        if (!scan.gameWindowFound) {
            return abort(stake, "Game window not found", LogCategory.SKIP, timings = currentTimings())
        }
        if (scan.panelCount > 1) {
            onLog(
                LogCategory.DETECTION,
                "using hand ${scan.usingHandIndex}",
                "Detected ${scan.panelCount} bet panels; targeting panel ${scan.usingHandIndex}"
            )
        }
        if (scan.conflictReason != null) {
            return abort(stake, scan.conflictReason, LogCategory.ERROR, timings = currentTimings())
        }
        if (scan.phase != GamePhase.BETTING_OPEN) {
            return abort(stake, "Betting window closed before execution (${scan.phase.name})", LogCategory.SKIP, timings = currentTimings())
        }
        if (scan.liveMultiplier != null || scan.cashOutButton != null || scan.cancelButton != null) {
            return abort(stake, "Flight or active bet indicator present — blocking Bet tap", LogCategory.SKIP, timings = currentTimings())
        }

        val initialBetButton = scan.betButton
            ?: buildCalibratedBetTarget(scan, preferredBetBounds)
            ?: return abort(stake, "Bet button not found", LogCategory.SKIP, timings = currentTimings())
        if (!initialBetButton.isEnabled || !initialBetButton.isVisible) {
            return abort(stake, "Bet button disabled or hidden", LogCategory.SKIP, timings = currentTimings())
        }
        timings.betButtonValidatedAtMs = timeProvider()
        // Balance floor check (authoritative stake balance check follows Step 1 authoritative read)
        if (config.balanceFloor > 0.0) {
            val bal = scan.balance
            if (bal == null) {
                return abort(stake, "Balance unreadable while balance floor is active", LogCategory.SKIP, timings = currentTimings())
            }
            if (bal < config.balanceFloor) {
                return abort(stake, "Stopped: balance ${StakeCalculator.formatStake(bal)} below floor", LogCategory.SKIP, timings = currentTimings())
            }
        }

        if (budgetExpired()) {
            return abort(stake, "Bet window budget expired", LogCategory.SKIP, timings = currentTimings())
        }

        // 3.5 Rely on already-established built-in Game Auto Cash Out state from Cash Out preparation / ScreenMap.
        // Never toggle, edit, delay, or rescan Auto Cashout controls inside the short betting window.
        val verifiedAutoCashOutState = if (scan.autoCashOutState != com.example.service.SwitchState.UNREADABLE) {
            scan.autoCashOutState
        } else {
            preparedAutoCashOutState ?: com.example.service.SwitchState.UNREADABLE
        }
        val verifiedAutoCashOutTarget = scan.autoCashOutTarget ?: preparedAutoCashOutTarget

        val initialStakeField = scan.stakeField
        if (initialStakeField == null) {
            val tolerance = config.stakeTolerance.coerceAtLeast(0.01)
            val cachedStake = driver.lastVerifiedStake
            val stakeAlreadyVerified = cachedStake != null &&
                cachedStake.verified &&
                abs(cachedStake.value - stake) <= tolerance &&
                !driver.hasImeWindow()
            if (!stakeAlreadyVerified) {
                if (cachedStake != null && abs(cachedStake.value - stake) > tolerance) {
                    driver.invalidateVerifiedStakeCache()
                }
                // Never force an unverified tap: skip this opportunity and let the next scan retry.
                return abort(
                    stake,
                    "Stake field not resolvable in this scan and no verified ${StakeCalculator.formatStake(stake)} " +
                        "cached — skipping opportunity safely (will retry automatically)",
                    LogCategory.SKIP,
                    timings = currentTimings()
                )
            }
            return executeCalibratedDirectBetTap(
                scan = scan,
                betButton = initialBetButton,
                preferredBetBounds = preferredBetBounds,
                stake = stake,
                verifiedAutoCashOutState = verifiedAutoCashOutState,
                verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
                authoritativeProgressionProvider = authoritativeProgressionProvider,
                hasContinuousRecoveryOwnerProvider = hasContinuousRecoveryOwnerProvider,
                onRecoveryStageChanged = onRecoveryStageChanged,
                onTapDispatched = onTapDispatched,
                decision = decision,
                config = config,
                timings = timings,
                currentTimings = ::currentTimings,
                budgetExpired = ::budgetExpired
            )
        }
        val latestScanForIme = scan

        // 4. Mandatory fresh stake synchronization sequence before Bet tap:
        val authProvider = authoritativeProgressionProvider ?: this.authoritativeProgressionProvider
        val continuousOwnerProvider = hasContinuousRecoveryOwnerProvider ?: this.hasContinuousRecoveryOwnerProvider
        val recoveryStageCallback = onRecoveryStageChanged ?: this.onRecoveryStageChanged

        fun resolveRecovery(auth: AuthoritativeProgression?): AuthoritativeRecoveryState {
            val hasContOwner = decision.isContinuousRecovery || (continuousOwnerProvider?.invoke() == true)
            return if (auth != null) {
                StakeCalculator.resolveAuthoritativeRecovery(config, auth, hasContOwner)
            } else {
                val inferredLosses = if (decision.isContinuousRecovery || stake > config.baseStake + config.stakeTolerance) 1 else 0
                val fallbackAuth = AuthoritativeProgression(
                    currentStake = stake,
                    consecutiveLosses = inferredLosses,
                    recoveryDeficit = if (inferredLosses > 0) (stake - config.baseStake).coerceAtLeast(0.01) else 0.0,
                    version = 0L
                )
                StakeCalculator.resolveAuthoritativeRecovery(config, fallbackAuth, hasContOwner)
            }
        }

        // STEP 1: AUTHORITATIVE STAKE READ
        lastOperationOrder.clear()
        lastOperationOrder.add("AUTHORITATIVE STAKE READ")
        driver.lastOperationOrder = lastOperationOrder.toList()
        onLog(LogCategory.STAKE, "AUTHORITATIVE STAKE READ", "Reading latest authoritative progression")

        val initialAuth = authProvider?.invoke()
        var currentAuthVersion = initialAuth?.version ?: -1L
        var currentRecoveryState = resolveRecovery(initialAuth)
        var targetStake = currentRecoveryState.targetStake
        timings.stakeCalculatedAtMs = timeProvider()
        if (!targetStake.isFinite() || targetStake <= 0.0) {
            return abort(stake, "Invalid authoritative recovery stake state", LogCategory.ERROR, timings = currentTimings())
        }
        var formattedStake = StakeCalculator.formatStake(targetStake)
        if (currentRecoveryState.isRecoveryActive) {
            recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_STAKE_CALCULATED)
        } else {
            recoveryStageCallback?.invoke(RecoveryStageState.NO_RECOVERY_REQUIRED)
        }

        if (scan.balance != null && scan.balance < targetStake) {
            return abort(
                targetStake,
                "Insufficient balance (${StakeCalculator.formatStake(scan.balance)} < $formattedStake)",
                LogCategory.SKIP,
                timings = currentTimings()
            )
        }

        if (budgetExpired()) {
            return abort(
                targetStake,
                "Bet window budget expired before stake entry",
                LogCategory.SKIP,
                initialStakeField.primaryText(),
                timings = currentTimings()
            )
        }

        var freshStakeReadBack: String
        var freshBetButton: com.example.service.UiTarget
        var usingHandIndex: Int
        var verifiedScreenForTap: com.example.service.ScreenMap
        var touchTapUsedForStake = false

        var activeScan = latestScanForIme
        var activeStakeField = activeScan.stakeField ?: initialStakeField
        var activeBetBtn = activeScan.betButton ?: buildCalibratedBetTarget(activeScan, preferredBetBounds) ?: initialBetButton
        val preKeyboardBetBounds = if (!activeScan.hasImeWindow && !driver.hasImeWindow()) {
            activeBetBtn.bounds
        } else {
            null
        }

        val resolvedGameId = gameId.ifBlank { activeScan.detectedGameId?.takeIf { it.isNotBlank() } ?: activeScan.gameName }
        val resolvedPackageName = sessionPackage.ifBlank { activeScan.packageName }

        var syncAttempts = 0
        var syncResult: StakeSyncResult
        while (true) {
            syncAttempts++
            if (syncAttempts > 1) {
                if (budgetExpired()) {
                    return abort(
                        targetStake,
                        "Bet window budget expired before re-synchronization",
                        LogCategory.SKIP,
                        timings = currentTimings()
                    )
                }
                val retryScan = scheduler.runScan(
                    reason = ScanReason.PRE_BET_S2,
                    preferredBetPanelBounds = preferredBetBounds,
                    skipOcr = !activeScan.treeEmpty && !activeStakeField.nodeId.startsWith("ocr_")
                )
                driver.lastScreenContext = retryScan
                if (!retryScan.gameWindowFound) {
                    return abort(targetStake, "Game window disappeared during stake re-sync", LogCategory.SKIP, timings = currentTimings())
                }
                if (retryScan.phase != GamePhase.BETTING_OPEN) {
                    return abort(targetStake, "Betting window closed during stake re-sync (${retryScan.phase.name})", LogCategory.SKIP, timings = currentTimings())
                }
                if (retryScan.liveMultiplier != null || retryScan.cashOutButton != null || retryScan.cancelButton != null) {
                    return abort(targetStake, "Flight or active bet indicator appeared during stake re-sync", LogCategory.SKIP, timings = currentTimings())
                }
                activeScan = retryScan
                activeStakeField = retryScan.stakeField
                    ?: return abort(targetStake, "Stake box disappeared during stake re-sync", LogCategory.ERROR, timings = currentTimings())
                activeBetBtn = retryScan.betButton
                    ?: buildCalibratedBetTarget(retryScan, preferredBetBounds)
                    ?: return abort(targetStake, "Bet button disappeared during stake re-sync", LogCategory.SKIP, timings = currentTimings())
                if (!activeBetBtn.isEnabled || !activeBetBtn.isVisible) {
                    return abort(targetStake, "Bet button disabled during stake re-sync", LogCategory.SKIP, timings = currentTimings())
                }
            }

            if (activeScan.balance != null && activeScan.balance < targetStake) {
                return abort(
                    targetStake,
                    "Insufficient balance (${StakeCalculator.formatStake(activeScan.balance)} < $formattedStake)",
                    LogCategory.SKIP,
                    timings = currentTimings()
                )
            }

            // Fast-path check: reuse verified pre-edit if progression, game/session, and live field still match.
            val preparedValidation = if (syncAttempts == 1) {
                driver.validatePreparedStake(
                    expectedValue = targetStake,
                    tolerance = config.stakeTolerance,
                    expectedProgressionVersion = currentAuthVersion,
                    expectedGameId = resolvedGameId,
                    expectedPackageName = resolvedPackageName,
                    expectedSessionGeneration = sessionGeneration,
                    liveField = activeStakeField
                )
            } else {
                com.example.service.PreparedStakeValidationResult(
                    valid = false,
                    reason = "Re-synchronization attempt requires active field write"
                )
            }

            val directLiveText = activeStakeField.text.ifBlank { activeStakeField.contentDescription }
            val directLiveVal = AccessibilityController.parseNumericValue(directLiveText)
            val directFieldMatches = syncAttempts == 1 &&
                directLiveVal != null &&
                abs(directLiveVal - targetStake) <= config.stakeTolerance

            if ((preparedValidation.valid || directFieldMatches) &&
                activeScan.phase == GamePhase.BETTING_OPEN &&
                activeBetBtn.isEnabled &&
                activeBetBtn.isVisible
            ) {
                timings.preparedStakeValidatedAtMs = timeProvider()
                timings.usedPreparedStakeFastPath = true
                val reusedText = if (preparedValidation.valid) {
                    preparedValidation.liveReadBackText
                } else {
                    directLiveText
                }
                val reusedValue = if (preparedValidation.valid) {
                    preparedValidation.liveReadBackValue
                } else {
                    directLiveVal
                }
                if (preparedValidation.valid) {
                    onLog(
                        LogCategory.STAKE,
                        "PREPARED STAKE REUSED",
                        "Reusing verified stake $formattedStake (v$currentAuthVersion) without duplicate edit"
                    )
                } else {
                    onLog(
                        LogCategory.STAKE,
                        "STAKE ALREADY MATCHED",
                        "Live field '$reusedText' already matches $formattedStake — skipping edit"
                    )
                }
                syncResult = StakeSyncResult(
                    success = true,
                    alreadySynced = true,
                    readBackText = reusedText,
                    readBackValue = reusedValue,
                    usedTouchTap = false
                )

                // STEP 3: STAKE READ-BACK VERIFICATION (zero extra edit when value already matches)
                lastOperationOrder.add("STAKE READ-BACK VERIFICATION")
                driver.lastOperationOrder = lastOperationOrder.toList()
                val immediateVerify = if (directFieldMatches && !preparedValidation.valid) {
                    val verifiedAt = timeProvider()
                    timings.stakeVerifiedAtMs = verifiedAt
                    com.example.service.PreTapStakeVerification(
                        verified = true,
                        readBackText = reusedText,
                        readBackValue = reusedValue,
                        verifiedAtMs = verifiedAt
                    )
                } else {
                    val verified = driver.verifyStakeImmediatelyBeforeTap(
                        fieldTarget = activeStakeField,
                        expectedValue = targetStake,
                        tolerance = config.stakeTolerance,
                        syncResult = syncResult,
                        preferredBetPanelBounds = preferredBetBounds,
                        requireLiveReadBack = true,
                        knownLiveField = activeStakeField
                    )
                    timings.stakeVerifiedAtMs = verified.verifiedAtMs
                    verified
                }
                if (!immediateVerify.verified) {
                    timings.usedPreparedStakeFastPath = false
                    driver.invalidateVerifiedStakeCache()
                    if (syncAttempts < MAX_SYNC_ATTEMPTS) {
                        continue
                    }
                    return abort(
                        targetStake,
                        immediateVerify.reason ?: "Prepared stake verification failed before tap (field shows ${immediateVerify.readBackText})",
                        LogCategory.ERROR,
                        immediateVerify.readBackText,
                        timings = currentTimings()
                    )
                }
                freshStakeReadBack = immediateVerify.readBackText

                // STEP 4: PROGRESSION VERSION VALIDATION
                lastOperationOrder.add("PROGRESSION VERSION VALIDATION")
                driver.lastOperationOrder = lastOperationOrder.toList()
                val latestAuth = authProvider?.invoke()
                if (latestAuth != null) {
                    val latestRecovery = resolveRecovery(latestAuth)
                    val latestTargetStake = latestRecovery.targetStake
                    if (!latestTargetStake.isFinite() || latestTargetStake <= 0.0) {
                        return abort(
                            targetStake,
                            "Invalid authoritative recovery stake on version validation",
                            LogCategory.ERROR,
                            stakeReadBack = freshStakeReadBack,
                            timings = currentTimings()
                        )
                    }
                    if (latestAuth.version != currentAuthVersion || abs(latestTargetStake - targetStake) > config.stakeTolerance) {
                        timings.usedPreparedStakeFastPath = false
                        driver.invalidateVerifiedStakeCache()
                        if (syncAttempts >= MAX_SYNC_ATTEMPTS) {
                            return abort(
                                latestTargetStake,
                                "Progression changed on final sync attempt (v$currentAuthVersion -> v${latestAuth.version}) — aborting bet safely",
                                LogCategory.SKIP,
                                stakeReadBack = freshStakeReadBack,
                                timings = currentTimings()
                            )
                        }
                        onLog(
                            LogCategory.STAKE,
                            "PROGRESSION VERSION CHANGED: v$currentAuthVersion -> v${latestAuth.version}",
                            "Switching from prepared stake $formattedStake to ${StakeCalculator.formatStake(latestTargetStake)}"
                        )
                        currentAuthVersion = latestAuth.version
                        currentRecoveryState = latestRecovery
                        targetStake = latestTargetStake
                        formattedStake = StakeCalculator.formatStake(targetStake)
                        if (currentRecoveryState.isRecoveryActive) {
                            recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_STAKE_CALCULATED)
                        } else {
                            recoveryStageCallback?.invoke(RecoveryStageState.NO_RECOVERY_REQUIRED)
                        }
                        continue
                    }
                }

                freshBetButton = activeBetBtn
                usingHandIndex = activeScan.usingHandIndex
                verifiedScreenForTap = activeScan
                break
            }

            // Fallback path when no valid prepared stake exists (e.g. progression changed, stale, or never pre-edited):
            timings.usedPreparedStakeFastPath = false
            // STEP 2: STAKE FIELD SYNCHRONIZATION (actively write and verify live displayed field)
            lastOperationOrder.add("STAKE FIELD SYNCHRONIZATION")
            driver.lastOperationOrder = lastOperationOrder.toList()
            val preEditedValue = AccessibilityController.parseNumericValue(
                activeStakeField.text.ifBlank { activeStakeField.contentDescription }
            )
            val stakeNeedsLog = preEditedValue == null || abs(preEditedValue - targetStake) > config.stakeTolerance
            if (stakeNeedsLog) {
                onLog(LogCategory.STAKE, "Setting stake $formattedStake", "Target bounds ${activeStakeField.bounds}")
            }
            syncResult = driver.synchronizeStakeField(
                sourceFunction = "BetSequence.execute.syncStake",
                fieldTarget = activeStakeField,
                expectedValue = targetStake,
                formattedStake = formattedStake,
                tolerance = config.stakeTolerance,
                preferredBetPanelBounds = preferredBetBounds,
                fastOnly = false,
                allowAlreadySyncedWithImeOpen = true,
                forceWriteAndVerify = syncAttempts > 1,
                progressionVersion = currentAuthVersion,
                gameId = resolvedGameId,
                packageName = resolvedPackageName,
                sessionGeneration = sessionGeneration
            )
            timings.stakeSyncCompletedAtMs = timeProvider()
            if (timings.stakePreparedAtMs <= 0L) {
                timings.stakePreparedAtMs = timings.stakeSyncCompletedAtMs
            }
            touchTapUsedForStake = syncResult.usedTouchTap
            if (!syncResult.success) {
                return abort(
                    targetStake,
                    syncResult.errorReason ?: "stake could not be set (field shows ${syncResult.readBackText})",
                    LogCategory.ERROR,
                    stakeReadBack = syncResult.readBackText,
                    dismissImeIfOpened = true,
                    timings = currentTimings()
                )
            }

            // STEP 3: STAKE READ-BACK VERIFICATION
            lastOperationOrder.add("STAKE READ-BACK VERIFICATION")
            driver.lastOperationOrder = lastOperationOrder.toList()
            val readBackVal = syncResult.readBackValue ?: AccessibilityController.parseNumericValue(syncResult.readBackText)
            val readBackMatches = readBackVal != null && abs(readBackVal - targetStake) <= config.stakeTolerance
            if (!readBackMatches) {
                return abort(
                    targetStake,
                    "Stake read-back verification failed (field shows '${syncResult.readBackText}', wanted $formattedStake)",
                    LogCategory.ERROR,
                    stakeReadBack = syncResult.readBackText,
                    dismissImeIfOpened = true,
                    timings = currentTimings()
                )
            }
            freshStakeReadBack = syncResult.readBackText
            // Force close keyboard immediately after any stake write (not only touch-tap edits) before settle/Bet tap.
            dismissImeAfterStakeWrite(acquiredAtMs)

            // STEP 4: PROGRESSION VERSION VALIDATION (NEVER skipped on the final permitted attempt)
            lastOperationOrder.add("PROGRESSION VERSION VALIDATION")
            driver.lastOperationOrder = lastOperationOrder.toList()
            val latestAuth = authProvider?.invoke()
            if (latestAuth != null) {
                val latestRecovery = resolveRecovery(latestAuth)
                val latestTargetStake = latestRecovery.targetStake
                if (!latestTargetStake.isFinite() || latestTargetStake <= 0.0) {
                    return abort(
                        targetStake,
                        "Invalid authoritative recovery stake on version validation",
                        LogCategory.ERROR,
                        stakeReadBack = freshStakeReadBack,
                        dismissImeIfOpened = touchTapUsedForStake,
                        timings = currentTimings()
                    )
                }
                if (latestAuth.version != currentAuthVersion || abs(latestTargetStake - targetStake) > config.stakeTolerance) {
                    if (syncAttempts >= MAX_SYNC_ATTEMPTS) {
                        driver.invalidateVerifiedStakeCache()
                        return abort(
                            latestTargetStake,
                            "Progression changed on final sync attempt (v$currentAuthVersion -> v${latestAuth.version}) — aborting bet safely",
                            LogCategory.SKIP,
                            stakeReadBack = freshStakeReadBack,
                            dismissImeIfOpened = touchTapUsedForStake,
                            timings = currentTimings()
                        )
                    }
                    onLog(
                        LogCategory.STAKE,
                        "PROGRESSION VERSION CHANGED: v$currentAuthVersion -> v${latestAuth.version}",
                        "Re-synchronizing stake $formattedStake -> ${StakeCalculator.formatStake(latestTargetStake)}"
                    )
                    currentAuthVersion = latestAuth.version
                    currentRecoveryState = latestRecovery
                    targetStake = latestTargetStake
                    formattedStake = StakeCalculator.formatStake(targetStake)
                    if (currentRecoveryState.isRecoveryActive) {
                        recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_STAKE_CALCULATED)
                    } else {
                        recoveryStageCallback?.invoke(RecoveryStageState.NO_RECOVERY_REQUIRED)
                    }
                    driver.invalidateVerifiedStakeCache()
                    continue
                }
            }

            // Layout settle / live pre-tap verification immediately before Bet click
            val settleOutcome = settleLayoutAndVerifyStake(
                config = config,
                targetStake = targetStake,
                activeScan = activeScan,
                activeStakeField = activeStakeField,
                activeBetBtn = activeBetBtn,
                syncResult = syncResult,
                preferredBetBounds = preferredBetBounds,
                preKeyboardBetBounds = preKeyboardBetBounds,
                acquiredAtMs = acquiredAtMs,
                touchTapUsedForStake = touchTapUsedForStake,
                currentTimings = ::currentTimings
            )
            timings.stakeVerifiedAtMs = settleOutcome.verifiedAtMs
            if (settleOutcome.keyboardDismissedAtMs > 0L) {
                timings.keyboardDismissedAtMs = settleOutcome.keyboardDismissedAtMs
            }
            if (settleOutcome.layoutSettledAtMs > 0L) {
                timings.layoutSettledAtMs = settleOutcome.layoutSettledAtMs
            }
            if (settleOutcome.abortResult != null) {
                return settleOutcome.abortResult
            }
            freshStakeReadBack = settleOutcome.freshStakeReadBack
            freshBetButton = settleOutcome.freshBetButton!!
            usingHandIndex = settleOutcome.usingHandIndex
            verifiedScreenForTap = settleOutcome.verifiedScreenForTap!!

            val finalReadBackVal = AccessibilityController.parseNumericValue(freshStakeReadBack)
            if (finalReadBackVal == null || abs(finalReadBackVal - targetStake) > config.stakeTolerance) {
                return abort(
                    targetStake,
                    "Stake mismatch before tap: wanted $formattedStake, field shows '$freshStakeReadBack'",
                    LogCategory.ERROR,
                    freshStakeReadBack,
                    timings = currentTimings()
                )
            }

            // Final pre-click authoritative progression check: Bet click cannot happen between verification and a progression update
            val preClickAuth = authProvider?.invoke()
            if (preClickAuth != null) {
                val preClickRecovery = resolveRecovery(preClickAuth)
                val preClickStake = preClickRecovery.targetStake
                if (!preClickStake.isFinite() || preClickStake <= 0.0) {
                    return abort(
                        targetStake,
                        "Invalid authoritative stake right before Bet click",
                        LogCategory.ERROR,
                        freshStakeReadBack,
                        dismissImeIfOpened = touchTapUsedForStake,
                        timings = currentTimings()
                    )
                }
                if (preClickAuth.version != currentAuthVersion || abs(preClickStake - targetStake) > config.stakeTolerance) {
                    driver.invalidateVerifiedStakeCache()
                    if (syncAttempts >= MAX_SYNC_ATTEMPTS) {
                        return abort(
                            preClickStake,
                            "Progression updated right before Bet click on final attempt (v$currentAuthVersion -> v${preClickAuth.version}) — aborting safely",
                            LogCategory.SKIP,
                            freshStakeReadBack,
                            dismissImeIfOpened = touchTapUsedForStake,
                            timings = currentTimings()
                        )
                    }
                    onLog(
                        LogCategory.STAKE,
                        "PROGRESSION CHANGED BEFORE CLICK: v$currentAuthVersion -> v${preClickAuth.version}",
                        "Re-synchronizing stake $formattedStake -> ${StakeCalculator.formatStake(preClickStake)}"
                    )
                    currentAuthVersion = preClickAuth.version
                    currentRecoveryState = preClickRecovery
                    targetStake = preClickStake
                    formattedStake = StakeCalculator.formatStake(targetStake)
                    if (currentRecoveryState.isRecoveryActive) {
                        recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_STAKE_CALCULATED)
                    } else {
                        recoveryStageCallback?.invoke(RecoveryStageState.NO_RECOVERY_REQUIRED)
                    }
                    continue
                }
            }
            timings.progressionCheckCompletedAtMs = timeProvider()

            break
        }

        if (currentRecoveryState.isRecoveryActive) {
            recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_STAKE_SYNCHRONIZED)
        }

        if (budgetExpired()) {
            return abort(
                targetStake,
                "Bet window budget expired before tap",
                LogCategory.SKIP,
                freshStakeReadBack,
                dismissImeIfOpened = touchTapUsedForStake,
                timings = currentTimings()
            )
        }

        // STEP 5: BET BUTTON CLICK (must never fire while IME is still open)
        if (driver.hasImeWindow() || verifiedScreenForTap.hasImeWindow) {
            val (postImeScan, postImeErr) = closeImeBeforeBetTap(acquiredAtMs, preferredBetBounds)
            if (postImeScan == null) {
                return abort(
                    targetStake,
                    postImeErr ?: "Keyboard refused to close before Bet tap",
                    LogCategory.SKIP,
                    freshStakeReadBack,
                    timings = currentTimings()
                )
            }
            val refreshedBtn = postImeScan.betButton ?: buildCalibratedBetTarget(postImeScan, preferredBetBounds)
            if (refreshedBtn == null || !refreshedBtn.isEnabled || !refreshedBtn.isVisible) {
                return abort(
                    targetStake,
                    "Bet button unavailable after keyboard close",
                    LogCategory.SKIP,
                    freshStakeReadBack,
                    timings = currentTimings()
                )
            }
            freshBetButton = refreshedBtn
            verifiedScreenForTap = postImeScan
            usingHandIndex = postImeScan.usingHandIndex
        }

        val freshBtnLower = freshBetButton.primaryText().trim().lowercase()
        if (freshBtnLower.contains("cancel") || freshBtnLower.contains("cash")) {
            return abort(
                targetStake,
                "Bet button already switched to '${freshBetButton.primaryText()}'",
                LogCategory.SKIP,
                freshStakeReadBack,
                timings = currentTimings()
            )
        }

        lastOperationOrder.add("BET BUTTON CLICK")
        driver.lastOperationOrder = lastOperationOrder.toList()
        onLog(LogCategory.BET, "BET BUTTON CLICK", "Clicking Bet button with verified stake $formattedStake")

        val tapResult = driver.clickTarget(
            target = freshBetButton,
            allowDebounceSkip = true,
            debounceMs = 150L,
            debounceGroup = "bet",
            sourceFunction = "BetSequence.execute.tapBet",
            actionType = com.example.service.TouchActionType.BET_TAP,
            knownScreen = verifiedScreenForTap
        )
        if (tapResult.outcome == com.example.service.ClickOutcome.UNCERTAIN_TIMEOUT) {
            timings.betTapDispatchedAtMs = timeProvider()
            onTapDispatched?.invoke()
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.OUTCOME_PENDING_VERIFICATION)
            }
            onLog(
                LogCategory.BET,
                "Bet tap callback timed out — treating as uncertain",
                "Round locked against retry (${tapResult.reason})"
            )
            return BetAttemptResult(
                placed = false,
                confirmed = false,
                stakeWanted = targetStake,
                stakeReadBack = freshStakeReadBack,
                reason = tapResult.reason,
                usingHandIndex = usingHandIndex,
                verifiedAutoCashOutState = verifiedAutoCashOutState,
                verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
                tapDispatched = true,
                timings = currentTimings(),
                operationOrder = lastOperationOrder.toList()
            )
        }
        if (!tapResult.isProceedable) {
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_ACTIVE)
            }
            return abort(
                targetStake,
                "Bet tap failed: ${tapResult.reason}",
                LogCategory.ERROR,
                freshStakeReadBack,
                timings = currentTimings()
            )
        }
        if (!tapResult.isDispatched) {
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_ACTIVE)
            }
            driver.lastOperationOrder = lastOperationOrder.toList()
            return BetAttemptResult(
                placed = false,
                confirmed = false,
                stakeWanted = targetStake,
                stakeReadBack = freshStakeReadBack,
                reason = "Bet tap skipped by debounce (not dispatched)",
                usingHandIndex = usingHandIndex,
                verifiedAutoCashOutState = verifiedAutoCashOutState,
                verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
                tapDispatched = false,
                timings = currentTimings(),
                operationOrder = lastOperationOrder.toList()
            )
        }
        timings.betTapDispatchedAtMs = timeProvider()
        val finalTimings = currentTimings()
        onTapDispatched?.invoke()

        val targetNote = if (finalTimings.signalToTapTotalMs > TARGET_SIGNAL_TO_TAP_MS) {
            " [OVER ${TARGET_SIGNAL_TO_TAP_MS}ms target]"
        } else {
            ""
        }
        onLog(
            LogCategory.BET,
            "Bet tapped $formattedStake$targetNote",
            "Wanted $formattedStake, read back '$freshStakeReadBack', method=${tapResult.outcome} | " +
                "STAGES: [${finalTimings.stagesTimingSummary()}] (target<=${TARGET_SIGNAL_TO_TAP_MS}ms, " +
                "lockWait=${finalTimings.ownershipWaitMs}ms, " +
                "sync=${finalTimings.stakeSyncDurationMs}ms, verify=${finalTimings.stakeVerifyDurationMs}ms, " +
                "tap=${finalTimings.tapDispatchDelayMs}ms, reusedPrepared=${timings.usedPreparedStakeFastPath})"
        )

        return confirmBetPlacement(
            preBetScan = scan,
            preferredBetBounds = preferredBetBounds,
            targetStake = targetStake,
            formattedStake = formattedStake,
            freshStakeReadBack = freshStakeReadBack,
            usingHandIndex = usingHandIndex,
            verifiedAutoCashOutState = verifiedAutoCashOutState,
            verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
            currentRecoveryState = currentRecoveryState,
            recoveryStageCallback = recoveryStageCallback,
            timings = timings
        )
    }

    private class ExecutionTimingsBuilder(
        val signalDetectedAtMs: Long,
        val signalQualifiedAtMs: Long,
        executionRequestedAtMs: Long,
        ownershipRequestedAtMs: Long,
        val ownershipAcquiredAtMs: Long,
        strategyEvaluatedAtMs: Long,
        stakeCalculatedAtMs: Long,
        stakePreparedAtMs: Long,
        val preEditWaitMs: Long = 0L
    ) {
        val executionRequestedAtMs: Long = if (executionRequestedAtMs >= 0L) executionRequestedAtMs else signalQualifiedAtMs
        val ownershipRequestedAtMs: Long = if (ownershipRequestedAtMs >= 0L) ownershipRequestedAtMs else this.executionRequestedAtMs
        val strategyEvaluatedAtMs: Long = if (strategyEvaluatedAtMs >= 0L) strategyEvaluatedAtMs else signalQualifiedAtMs
        var stakeCalculatedAtMs: Long = if (stakeCalculatedAtMs >= 0L) stakeCalculatedAtMs else this.strategyEvaluatedAtMs
        var stakePreparedAtMs: Long = if (stakePreparedAtMs >= 0L) stakePreparedAtMs else 0L
        var preparedStakeValidatedAtMs: Long = 0L
        var freshScanStartedAtMs: Long = 0L
        var freshScreenScanCompletedAtMs: Long = 0L
        var betButtonValidatedAtMs: Long = 0L
        var stakeSyncCompletedAtMs: Long = 0L
        var stakeVerifiedAtMs: Long = 0L
        var keyboardDismissedAtMs: Long = 0L
        var layoutSettledAtMs: Long = 0L
        var progressionCheckCompletedAtMs: Long = 0L
        var betTapDispatchedAtMs: Long = 0L
        var betAcceptanceConfirmedAtMs: Long = 0L
        var usedPreparedStakeFastPath: Boolean = false

        fun build(): BetExecutionTimings = BetExecutionTimings(
            signalDetectedAtMs = signalDetectedAtMs,
            signalQualifiedAtMs = signalQualifiedAtMs,
            executionRequestedAtMs = executionRequestedAtMs,
            ownershipRequestedAtMs = ownershipRequestedAtMs,
            ownershipAcquiredAtMs = ownershipAcquiredAtMs,
            strategyEvaluatedAtMs = strategyEvaluatedAtMs,
            stakeCalculatedAtMs = stakeCalculatedAtMs,
            stakePreparedAtMs = if (usedPreparedStakeFastPath && preparedStakeValidatedAtMs > 0L) preparedStakeValidatedAtMs else stakePreparedAtMs,
            preparedStakeValidatedAtMs = preparedStakeValidatedAtMs,
            freshScreenScanCompletedAtMs = freshScreenScanCompletedAtMs,
            betButtonValidatedAtMs = betButtonValidatedAtMs,
            stakeSyncCompletedAtMs = stakeSyncCompletedAtMs,
            stakeVerifiedAtMs = stakeVerifiedAtMs,
            keyboardDismissedAtMs = keyboardDismissedAtMs,
            layoutSettledAtMs = layoutSettledAtMs,
            betTapDispatchedAtMs = betTapDispatchedAtMs,
            betAcceptanceConfirmedAtMs = betAcceptanceConfirmedAtMs,
            usedPreparedStakeFastPath = usedPreparedStakeFastPath,
            preEditWaitMs = preEditWaitMs,
            freshScanStartedAtMs = freshScanStartedAtMs,
            progressionCheckCompletedAtMs = progressionCheckCompletedAtMs
        )
    }

    private data class SettleVerifyOutcome(
        val verifiedAtMs: Long = 0L,
        val freshStakeReadBack: String = "",
        val freshBetButton: com.example.service.UiTarget? = null,
        val usingHandIndex: Int = 1,
        val verifiedScreenForTap: com.example.service.ScreenMap? = null,
        val keyboardDismissedAtMs: Long = 0L,
        val layoutSettledAtMs: Long = 0L,
        val abortResult: BetAttemptResult? = null
    )

    private fun buildCalibratedBetTarget(
        currentScan: com.example.service.ScreenMap,
        preferredBetBounds: RectBounds?
    ): com.example.service.UiTarget? {
        if (preferredBetBounds == null || preferredBetBounds.isEmpty) return null
        if (!currentScan.gameWindowFound || currentScan.phase != GamePhase.BETTING_OPEN) return null
        if (currentScan.cancelButton != null || currentScan.cashOutButton != null) return null
        return com.example.service.UiTarget(
            nodeId = "",
            viewId = "calibrated_bet_target",
            text = "BET",
            contentDescription = "Calibrated BET coordinate",
            bounds = preferredBetBounds,
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )
    }

    private suspend fun executeCalibratedDirectBetTap(
        scan: com.example.service.ScreenMap,
        betButton: com.example.service.UiTarget,
        preferredBetBounds: RectBounds?,
        stake: Double,
        verifiedAutoCashOutState: com.example.service.SwitchState,
        verifiedAutoCashOutTarget: Double?,
        authoritativeProgressionProvider: (() -> AuthoritativeProgression)?,
        hasContinuousRecoveryOwnerProvider: (() -> Boolean)?,
        onRecoveryStageChanged: ((RecoveryStageState) -> Unit)?,
        onTapDispatched: (() -> Unit)?,
        decision: StrategyDecision,
        config: StrategyConfig,
        timings: ExecutionTimingsBuilder,
        currentTimings: () -> BetExecutionTimings,
        budgetExpired: () -> Boolean
    ): BetAttemptResult {
        val authProvider = authoritativeProgressionProvider ?: this.authoritativeProgressionProvider
        val continuousOwnerProvider = hasContinuousRecoveryOwnerProvider ?: this.hasContinuousRecoveryOwnerProvider
        val recoveryStageCallback = onRecoveryStageChanged ?: this.onRecoveryStageChanged
        val preClickAuth = authProvider?.invoke()
        val hasContOwner = decision.isContinuousRecovery || (continuousOwnerProvider?.invoke() == true)
        val currentRecoveryState = if (preClickAuth != null) {
            StakeCalculator.resolveAuthoritativeRecovery(config, preClickAuth, hasContOwner)
        } else {
            AuthoritativeRecoveryState(
                stage = RecoveryStageState.NO_RECOVERY_REQUIRED,
                isRecoveryActive = false,
                targetStake = stake,
                consecutiveLosses = 0,
                recoveryDeficit = 0.0,
                version = 0L
            )
        }
        val targetStake = if (preClickAuth != null) currentRecoveryState.targetStake else stake
        if (!targetStake.isFinite() || targetStake <= 0.0) {
            return abort(stake, "Invalid authoritative stake before calibrated Bet click", LogCategory.ERROR, timings = currentTimings())
        }
        timings.progressionCheckCompletedAtMs = timeProvider()
        if (budgetExpired()) {
            return abort(targetStake, "Bet window budget expired before calibrated tap", LogCategory.SKIP, timings = currentTimings())
        }
        var activeCalibratedBetBtn = betButton
        var activeCalibratedScan = scan
        if (driver.hasImeWindow()) {
            val remainingMs = (EXECUTION_WINDOW_MS - (timeProvider() - timings.ownershipAcquiredAtMs)).coerceAtLeast(150L)
            val imeSettle = driver.closeKeyboardAndWaitLayoutSettleDetailed(
                settleIntervalMs = 20L,
                timeoutMs = minOf(800L, remainingMs),
                preferredBetPanelBounds = preferredBetBounds,
                preKeyboardBetBounds = null
            )
            val postImeScan = imeSettle.scan
            if (postImeScan == null || driver.hasImeWindow()) {
                return abort(
                    targetStake,
                    imeSettle.failureReason ?: "Keyboard refused to close before calibrated Bet tap",
                    LogCategory.SKIP,
                    timings = currentTimings()
                )
            }
            if (postImeScan.phase != GamePhase.BETTING_OPEN ||
                postImeScan.liveMultiplier != null ||
                postImeScan.cashOutButton != null ||
                postImeScan.cancelButton != null
            ) {
                return abort(
                    targetStake,
                    "Betting window changed while closing keyboard (${postImeScan.phase.name})",
                    LogCategory.SKIP,
                    timings = currentTimings()
                )
            }
            val refreshedBtn = postImeScan.betButton ?: buildCalibratedBetTarget(postImeScan, preferredBetBounds)
            if (refreshedBtn == null || !refreshedBtn.isEnabled || !refreshedBtn.isVisible) {
                return abort(
                    targetStake,
                    "Calibrated Bet button unavailable after keyboard close",
                    LogCategory.SKIP,
                    timings = currentTimings()
                )
            }
            activeCalibratedBetBtn = refreshedBtn
            activeCalibratedScan = postImeScan
        }
        val btnLower = activeCalibratedBetBtn.primaryText().trim().lowercase()
        if (btnLower.contains("cancel") || btnLower.contains("cash")) {
            return abort(
                targetStake,
                "Bet button already switched to '${activeCalibratedBetBtn.primaryText()}'",
                LogCategory.SKIP,
                timings = currentTimings()
            )
        }
        val formattedStake = StakeCalculator.formatStake(targetStake)
        lastOperationOrder.add("BET BUTTON CLICK")
        driver.lastOperationOrder = lastOperationOrder.toList()
        onLog(
            LogCategory.BET,
            "BET BUTTON CLICK (calibrated hand)",
            "Stake box not exposed by game; clicking calibrated BET hand target (stake=$formattedStake)"
        )
        val tapResult = driver.clickTarget(
            target = activeCalibratedBetBtn,
            allowDebounceSkip = true,
            debounceMs = 150L,
            debounceGroup = "bet",
            sourceFunction = "BetSequence.execute.calibratedTapBet",
            actionType = com.example.service.TouchActionType.BET_TAP,
            knownScreen = activeCalibratedScan
        )
        if (tapResult.outcome == com.example.service.ClickOutcome.UNCERTAIN_TIMEOUT) {
            timings.betTapDispatchedAtMs = timeProvider()
            onTapDispatched?.invoke()
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.OUTCOME_PENDING_VERIFICATION)
            }
            onLog(
                LogCategory.BET,
                "Calibrated Bet tap timed out — treating as uncertain",
                "Round locked against retry (${tapResult.reason})"
            )
            return BetAttemptResult(
                placed = false,
                confirmed = false,
                stakeWanted = targetStake,
                stakeReadBack = "",
                reason = tapResult.reason,
                usingHandIndex = scan.usingHandIndex,
                verifiedAutoCashOutState = verifiedAutoCashOutState,
                verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
                tapDispatched = true,
                timings = currentTimings(),
                operationOrder = lastOperationOrder.toList()
            )
        }
        if (!tapResult.isProceedable) {
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_ACTIVE)
            }
            return abort(
                targetStake,
                "Bet tap failed: ${tapResult.reason}",
                LogCategory.ERROR,
                timings = currentTimings()
            )
        }
        if (!tapResult.isDispatched) {
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.RECOVERY_ACTIVE)
            }
            driver.lastOperationOrder = lastOperationOrder.toList()
            return BetAttemptResult(
                placed = false,
                confirmed = false,
                stakeWanted = targetStake,
                stakeReadBack = "",
                reason = "Bet tap skipped by debounce (not dispatched)",
                usingHandIndex = scan.usingHandIndex,
                verifiedAutoCashOutState = verifiedAutoCashOutState,
                verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
                tapDispatched = false,
                timings = currentTimings(),
                operationOrder = lastOperationOrder.toList()
            )
        }
        timings.betTapDispatchedAtMs = timeProvider()
        onTapDispatched?.invoke()
        return confirmBetPlacement(
            preBetScan = scan,
            preferredBetBounds = preferredBetBounds,
            targetStake = targetStake,
            formattedStake = formattedStake,
            freshStakeReadBack = "",
            usingHandIndex = scan.usingHandIndex,
            verifiedAutoCashOutState = verifiedAutoCashOutState,
            verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
            currentRecoveryState = currentRecoveryState,
            recoveryStageCallback = recoveryStageCallback,
            timings = timings
        )
    }

    private suspend fun runFreshPreBetScan(
        config: StrategyConfig,
        preferredBetBounds: RectBounds?,
        acquiredAtMs: Long
    ): com.example.service.ScreenMap {
        val prevScan = scheduler.lastScreenMap
        val prevScanAgeMs = if (prevScan != null && prevScan.timestampMs > 0L) {
            val delta = timeProvider() - prevScan.timestampMs
            if (delta in 0L..60_000L) delta else Long.MAX_VALUE
        } else {
            Long.MAX_VALUE
        }
        val canReuseOcrFromRecentScan = prevScan != null &&
            !prevScan.treeEmpty &&
            prevScan.stakeField?.nodeId?.startsWith("ocr_") != true &&
            prevScan.betButton?.nodeId?.startsWith("ocr_") != true &&
            prevScan.gameWindowFound &&
            prevScan.phase == GamePhase.BETTING_OPEN &&
            prevScanAgeMs in 0L..750L &&
            (config.balanceFloor <= 0.0 || prevScan.balance != null)
        var scan = scheduler.runScan(
            reason = ScanReason.PRE_BET_S2,
            preferredBetPanelBounds = preferredBetBounds,
            skipOcr = canReuseOcrFromRecentScan
        )
        if (canReuseOcrFromRecentScan && prevScan != null) {
            scan = scan.copy(
                balance = scan.balance ?: prevScan.balance,
                currency = scan.currency.ifBlank { prevScan.currency },
                autoCashOutState = if (scan.autoCashOutState != com.example.service.SwitchState.UNREADABLE) {
                    scan.autoCashOutState
                } else {
                    prevScan.autoCashOutState
                },
                autoCashOutStateSource = if (scan.autoCashOutState != com.example.service.SwitchState.UNREADABLE) {
                    scan.autoCashOutStateSource
                } else {
                    prevScan.autoCashOutStateSource
                },
                autoCashOutTarget = scan.autoCashOutTarget ?: prevScan.autoCashOutTarget,
                autoCashOutTargetSource = if (scan.autoCashOutTarget != null) {
                    scan.autoCashOutTargetSource
                } else {
                    prevScan.autoCashOutTargetSource
                },
                ribbonMultipliers = scan.ribbonMultipliers.ifEmpty { prevScan.ribbonMultipliers }
            )
            val budgetExpiredNow = (timeProvider() - acquiredAtMs) >= EXECUTION_WINDOW_MS
            if ((!scan.gameWindowFound ||
                    scan.stakeField == null ||
                    (scan.betButton == null && scan.cancelButton == null && preferredBetBounds == null)) &&
                !budgetExpiredNow
            ) {
                scan = scheduler.runScan(
                    reason = ScanReason.PRE_BET_S2,
                    preferredBetPanelBounds = preferredBetBounds,
                    skipOcr = false,
                    bypassOcrThrottle = true
                )
            }
        }
        return scan
    }

    private suspend fun settleLayoutAndVerifyStake(
        config: StrategyConfig,
        targetStake: Double,
        activeScan: com.example.service.ScreenMap,
        activeStakeField: com.example.service.UiTarget,
        activeBetBtn: com.example.service.UiTarget,
        syncResult: StakeSyncResult,
        preferredBetBounds: RectBounds?,
        preKeyboardBetBounds: RectBounds?,
        acquiredAtMs: Long,
        touchTapUsedForStake: Boolean,
        currentTimings: () -> BetExecutionTimings
    ): SettleVerifyOutcome {
        val imeClosedAfterSync = !driver.hasImeWindow() && !activeScan.hasImeWindow
        val fastPathNoLayoutSettle = imeClosedAfterSync &&
            activeScan.phase == GamePhase.BETTING_OPEN &&
            activeBetBtn.isEnabled &&
            activeBetBtn.isVisible

        if (fastPathNoLayoutSettle) {
            if ((timeProvider() - acquiredAtMs) >= EXECUTION_WINDOW_MS) {
                return SettleVerifyOutcome(
                    abortResult = abort(
                        targetStake,
                        "Bet window budget expired before tap",
                        LogCategory.SKIP,
                        activeStakeField.primaryText(),
                        timings = currentTimings()
                    )
                )
            }
            val immediateVerify = driver.verifyStakeImmediatelyBeforeTap(
                fieldTarget = activeStakeField,
                expectedValue = targetStake,
                tolerance = config.stakeTolerance,
                syncResult = syncResult,
                preferredBetPanelBounds = preferredBetBounds,
                requireLiveReadBack = true,
                knownLiveField = activeStakeField.takeIf { syncResult.alreadySynced }
            )
            if (!immediateVerify.verified) {
                return SettleVerifyOutcome(
                    verifiedAtMs = immediateVerify.verifiedAtMs,
                    abortResult = abort(
                        targetStake,
                        immediateVerify.reason ?: "Stake verification failed before tap (field shows ${immediateVerify.readBackText})",
                        LogCategory.ERROR,
                        immediateVerify.readBackText,
                        timings = currentTimings()
                    )
                )
            }
            val nowMs = timeProvider()
            return SettleVerifyOutcome(
                verifiedAtMs = immediateVerify.verifiedAtMs,
                freshStakeReadBack = immediateVerify.readBackText,
                freshBetButton = activeBetBtn,
                usingHandIndex = activeScan.usingHandIndex,
                verifiedScreenForTap = activeScan,
                keyboardDismissedAtMs = nowMs,
                layoutSettledAtMs = nowMs
            )
        }

        val stakeReadText = syncResult.readBackText
        if ((timeProvider() - acquiredAtMs) >= EXECUTION_WINDOW_MS) {
            return SettleVerifyOutcome(
                abortResult = abort(
                    targetStake,
                    "Bet window budget expired before layout settle",
                    LogCategory.SKIP,
                    stakeReadText,
                    dismissImeIfOpened = touchTapUsedForStake,
                    timings = currentTimings()
                )
            )
        }
        val hasIme = driver.hasImeWindow() || activeScan.hasImeWindow
        val remainingPreTapMs = (EXECUTION_WINDOW_MS - (timeProvider() - acquiredAtMs)).coerceAtLeast(120L)
        val settleResult = driver.closeKeyboardAndWaitLayoutSettleDetailed(
            settleIntervalMs = if (hasIme) 20L else 0L,
            timeoutMs = minOf(if (hasIme) 1200L else 200L, remainingPreTapMs),
            preferredBetPanelBounds = preferredBetBounds,
            preKeyboardBetBounds = preKeyboardBetBounds
        )
        val layoutSettledAtMs = timeProvider()
        val keyboardDismissedAtMs = if (hasIme) layoutSettledAtMs else timeProvider()
        val settledScan = settleResult.scan ?: return SettleVerifyOutcome(
            keyboardDismissedAtMs = keyboardDismissedAtMs,
            layoutSettledAtMs = layoutSettledAtMs,
            abortResult = abort(
                targetStake,
                settleResult.failureReason ?: "Layout did not settle after keyboard close",
                LogCategory.ERROR,
                stakeReadText,
                dismissImeIfOpened = touchTapUsedForStake,
                timings = currentTimings()
            )
        )
        driver.lastScreenContext = settledScan

        if (settledScan.phase != GamePhase.BETTING_OPEN ||
            settledScan.liveMultiplier != null ||
            settledScan.cashOutButton != null ||
            settledScan.cancelButton != null
        ) {
            return SettleVerifyOutcome(
                abortResult = abort(
                    targetStake,
                    if (settledScan.phase != GamePhase.BETTING_OPEN) {
                        "Phase closed before Bet tap (${settledScan.phase.name})"
                    } else {
                        "Flight or active bet indicator appeared after settle"
                    },
                    LogCategory.SKIP,
                    stakeReadText,
                    dismissImeIfOpened = touchTapUsedForStake,
                    timings = currentTimings()
                )
            )
        }

        val settledBetBtn = settledScan.betButton
            ?: buildCalibratedBetTarget(settledScan, preferredBetBounds)
            ?: return SettleVerifyOutcome(
                abortResult = abort(
                    targetStake,
                    "Bet button vanished after settle",
                    LogCategory.ERROR,
                    stakeReadText,
                    dismissImeIfOpened = touchTapUsedForStake,
                    timings = currentTimings()
                )
            )
        if (!settledBetBtn.isEnabled || !settledBetBtn.isVisible) {
            return SettleVerifyOutcome(
                abortResult = abort(
                    targetStake,
                    "Bet button disabled after settle",
                    LogCategory.SKIP,
                    stakeReadText,
                    dismissImeIfOpened = touchTapUsedForStake,
                    timings = currentTimings()
                )
            )
        }

        val settledField = settledScan.stakeField
        if (settledField != null && settledField.primaryText().isNotBlank()) {
            val scannedVal = AccessibilityController.parseNumericValue(settledField.primaryText())
            if (scannedVal == null || abs(scannedVal - targetStake) > config.stakeTolerance) {
                return SettleVerifyOutcome(
                    abortResult = abort(
                        targetStake,
                        "stake could not be verified after settle (field shows ${settledField.primaryText()})",
                        LogCategory.ERROR,
                        settledField.primaryText(),
                        dismissImeIfOpened = touchTapUsedForStake,
                        timings = currentTimings()
                    )
                )
            }
        }
        val immediateVerify = driver.verifyStakeImmediatelyBeforeTap(
            fieldTarget = settledField ?: activeStakeField,
            expectedValue = targetStake,
            tolerance = config.stakeTolerance,
            syncResult = syncResult,
            preferredBetPanelBounds = preferredBetBounds,
            requireLiveReadBack = true,
            knownLiveField = settledField
        )
        if (!immediateVerify.verified) {
            return SettleVerifyOutcome(
                verifiedAtMs = immediateVerify.verifiedAtMs,
                abortResult = abort(
                    targetStake,
                    immediateVerify.reason ?: "Stake verification failed before tap (field shows ${immediateVerify.readBackText})",
                    LogCategory.ERROR,
                    immediateVerify.readBackText,
                    dismissImeIfOpened = touchTapUsedForStake,
                    timings = currentTimings()
                )
            )
        }

        return SettleVerifyOutcome(
            verifiedAtMs = immediateVerify.verifiedAtMs,
            freshStakeReadBack = immediateVerify.readBackText,
            freshBetButton = settledBetBtn,
            usingHandIndex = settledScan.usingHandIndex,
            verifiedScreenForTap = settledScan,
            keyboardDismissedAtMs = keyboardDismissedAtMs,
            layoutSettledAtMs = layoutSettledAtMs
        )
    }

    private suspend fun confirmBetPlacement(
        preBetScan: com.example.service.ScreenMap,
        preferredBetBounds: RectBounds?,
        targetStake: Double,
        formattedStake: String,
        freshStakeReadBack: String,
        usingHandIndex: Int,
        verifiedAutoCashOutState: com.example.service.SwitchState,
        verifiedAutoCashOutTarget: Double?,
        currentRecoveryState: AuthoritativeRecoveryState,
        recoveryStageCallback: ((RecoveryStageState) -> Unit)?,
        timings: ExecutionTimingsBuilder
    ): BetAttemptResult {
        // 7. Confirm (S3): Require positive bet-acceptance evidence (Cancel, Cash Out, or stake balance deduction).
        // Never treat IN_FLIGHT alone as confirmed, because a delayed tap after betting closes ("stage out")
        // lands on IN_FLIGHT without an active bet.
        var confirmed = false
        var timedOutStageOut = false
        var betAcceptanceConfirmedAtMs = 0L
        val ocrRequiredGame = preBetScan.ocrEvidence != null || preBetScan.treeEmpty
        for (poll in 1..8) {
            val pollDelay = when (poll) {
                1 -> 20L
                2 -> 30L
                3 -> 45L
                4 -> 60L
                5 -> 75L
                6 -> 90L
                7 -> 100L
                else -> 110L
            }
            delay(pollDelay)
            val skipOcrThisPoll = if (ocrRequiredGame) poll == 1 else poll < 4
            var confirmScan = scheduler.runScan(
                reason = ScanReason.CONFIRM_S3,
                preferredBetPanelBounds = preferredBetBounds,
                skipOcr = skipOcrThisPoll,
                bypassOcrThrottle = !skipOcrThisPoll
            )
            var balanceDeducted = preBetScan.balance != null && confirmScan.balance != null &&
                (preBetScan.balance - confirmScan.balance) >= targetStake * 0.90
            val confirmingCashOut = confirmScan.cashOutButton != null &&
                !(confirmScan.phase == GamePhase.BETTING_OPEN && confirmScan.betButton?.isEnabled == true)
            val confirmingBalanceDeduction = balanceDeducted &&
                !(confirmScan.phase == GamePhase.BETTING_OPEN &&
                    confirmScan.betButton?.isEnabled == true &&
                    confirmScan.cancelButton == null)
            if (confirmScan.cancelButton != null || confirmingCashOut || confirmingBalanceDeduction) {
                betAcceptanceConfirmedAtMs = timeProvider()
                confirmed = true
                break
            }
            var stageOutInFlight = confirmScan.phase == GamePhase.IN_FLIGHT
            if (stageOutInFlight && skipOcrThisPoll) {
                confirmScan = scheduler.runScan(
                    reason = ScanReason.CONFIRM_S3,
                    preferredBetPanelBounds = preferredBetBounds,
                    skipOcr = false,
                    bypassOcrThrottle = true
                )
                balanceDeducted = preBetScan.balance != null && confirmScan.balance != null &&
                    (preBetScan.balance - confirmScan.balance) >= targetStake * 0.90
                val confirmingCashOutRetry = confirmScan.cashOutButton != null &&
                    !(confirmScan.phase == GamePhase.BETTING_OPEN && confirmScan.betButton?.isEnabled == true)
                val confirmingBalanceDeductionRetry = balanceDeducted &&
                    !(confirmScan.phase == GamePhase.BETTING_OPEN &&
                        confirmScan.betButton?.isEnabled == true &&
                        confirmScan.cancelButton == null)
                if (confirmScan.cancelButton != null || confirmingCashOutRetry || confirmingBalanceDeductionRetry) {
                    betAcceptanceConfirmedAtMs = timeProvider()
                    confirmed = true
                    break
                }
                stageOutInFlight = confirmScan.phase == GamePhase.IN_FLIGHT
            }
            if (stageOutInFlight) {
                timedOutStageOut = true
                break
            }
        }

        timings.betAcceptanceConfirmedAtMs = betAcceptanceConfirmedAtMs
        val finalTimings = timings.build()

        return if (confirmed) {
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.BET_PLACED_WITH_RECOVERY_STAKE)
            }
            onLog(
                LogCategory.BET,
                "Bet placed $formattedStake",
                "Bet confirmed successfully (fastPath=${timings.usedPreparedStakeFastPath}, totalSignalToTap=${finalTimings.signalToTapTotalMs}ms, tapToConfirmation=${finalTimings.acceptanceConfirmDurationMs}ms, preEditWait=${finalTimings.preEditWaitMs}ms, lockWait=${finalTimings.ownershipWaitMs}ms)"
            )
            BetAttemptResult(
                placed = true,
                confirmed = true,
                stakeWanted = targetStake,
                stakeReadBack = freshStakeReadBack,
                reason = "Bet placed $formattedStake",
                usingHandIndex = usingHandIndex,
                verifiedAutoCashOutState = verifiedAutoCashOutState,
                verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
                tapDispatched = true,
                timings = finalTimings,
                operationOrder = lastOperationOrder.toList()
            )
        } else {
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.OUTCOME_PENDING_VERIFICATION)
            }
            val failReason = if (timedOutStageOut) {
                "Bet timed out (stage out before acceptance)"
            } else {
                "bet not confirmed"
            }
            onLog(
                LogCategory.SKIP,
                failReason,
                if (timedOutStageOut) {
                    "Round entered flight before bet was accepted; keeping recovery progression intact"
                } else {
                    "Cancel, Cash Out, or balance deduction not detected; waiting for next round"
                }
            )
            BetAttemptResult(
                placed = false,
                confirmed = false,
                stakeWanted = targetStake,
                stakeReadBack = freshStakeReadBack,
                reason = failReason,
                usingHandIndex = usingHandIndex,
                verifiedAutoCashOutState = verifiedAutoCashOutState,
                verifiedAutoCashOutTarget = verifiedAutoCashOutTarget,
                tapDispatched = true,
                timings = finalTimings,
                operationOrder = lastOperationOrder.toList()
            )
        }
    }

    private suspend fun dismissImeAfterStakeWrite(acquiredAtMs: Long) {
        if (driver.hasImeWindow()) {
            val imeRemainingMs = (EXECUTION_WINDOW_MS - (timeProvider() - acquiredAtMs)).coerceAtLeast(150L)
            driver.ensureImeDismissed(timeoutMs = minOf(600L, imeRemainingMs))
        }
    }

    private suspend fun closeImeBeforeBetTap(
        acquiredAtMs: Long,
        preferredBetBounds: RectBounds?
    ): Pair<com.example.service.ScreenMap?, String?> {
        val remainingMs = (EXECUTION_WINDOW_MS - (timeProvider() - acquiredAtMs)).coerceAtLeast(150L)
        val imeSettle = driver.closeKeyboardAndWaitLayoutSettleDetailed(
            settleIntervalMs = 20L,
            timeoutMs = minOf(800L, remainingMs),
            preferredBetPanelBounds = preferredBetBounds,
            preKeyboardBetBounds = null
        )
        val postImeScan = imeSettle.scan
        if (postImeScan == null || driver.hasImeWindow()) {
            return null to (imeSettle.failureReason ?: "Keyboard refused to close before Bet tap")
        }
        if (postImeScan.phase != GamePhase.BETTING_OPEN ||
            postImeScan.liveMultiplier != null ||
            postImeScan.cashOutButton != null ||
            postImeScan.cancelButton != null
        ) {
            return null to "Betting window changed while closing keyboard (${postImeScan.phase.name})"
        }
        return postImeScan to null
    }

    private suspend fun abort(
        stake: Double,
        reason: String,
        category: LogCategory,
        stakeReadBack: String = "",
        dismissImeIfOpened: Boolean = false,
        timings: BetExecutionTimings = BetExecutionTimings()
    ): BetAttemptResult {
        if (driver.hasImeWindow()) {
            driver.ensureImeDismissed(timeoutMs = 500L)
        }
        driver.clearDebounceGroup("bet")
        driver.lastOperationOrder = lastOperationOrder.toList()
        val timingNote = if (timings.signalDetectedAtMs > 0L) " | ${timings.stagesTimingSummary()}" else ""
        onLog(category, reason, "Wanted ${StakeCalculator.formatStake(stake)}$timingNote")
        return BetAttemptResult(
            placed = false,
            confirmed = false,
            stakeWanted = stake,
            stakeReadBack = stakeReadBack,
            reason = reason,
            timings = timings,
            operationOrder = lastOperationOrder.toList()
        )
    }
}
