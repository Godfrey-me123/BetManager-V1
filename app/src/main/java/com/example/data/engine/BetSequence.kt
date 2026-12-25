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
    val preparedStakeValidatedAtMs: Long = 0L,
    val freshScreenScanCompletedAtMs: Long = 0L,
    val betButtonValidatedAtMs: Long = 0L,
    val stakeSyncCompletedAtMs: Long = 0L,
    val stakeVerifiedAtMs: Long = 0L,
    val betTapDispatchedAtMs: Long = 0L,
    val betAcceptanceConfirmedAtMs: Long = 0L,
    val usedPreparedStakeFastPath: Boolean = false
) {
    val ownershipWaitMs: Long
        get() {
            val req = if (ownershipRequestedAtMs > 0L) ownershipRequestedAtMs else executionRequestedAtMs
            return if (ownershipAcquiredAtMs >= req && req >= 0L) {
                (ownershipAcquiredAtMs - req).coerceAtLeast(0L)
            } else 0L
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

    val tapDispatchDelayMs: Long
        get() = if (betTapDispatchedAtMs > 0L && stakeVerifiedAtMs >= 0L && betTapDispatchedAtMs >= stakeVerifiedAtMs) {
            (betTapDispatchedAtMs - stakeVerifiedAtMs).coerceAtLeast(0L)
        } else 0L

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

    val acceptanceConfirmDurationMs: Long
        get() = if (betAcceptanceConfirmedAtMs > 0L && betTapDispatchedAtMs > 0L && betAcceptanceConfirmedAtMs >= betTapDispatchedAtMs) {
            (betAcceptanceConfirmedAtMs - betTapDispatchedAtMs).coerceAtLeast(0L)
        } else 0L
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
        const val BUDGET_MS = 7000L
        const val MAX_SYNC_ATTEMPTS = 3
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
        isRoundTransitionLocked: Boolean = false
    ): BetAttemptResult {
        val detectedAtMs = if (signalDetectedAtMs >= 0L) signalDetectedAtMs else timeProvider()
        val qualifiedAtMs = if (signalQualifiedAtMs >= 0L) signalQualifiedAtMs else detectedAtMs
        val requestedAtMs = if (executionRequestedAtMs >= 0L) executionRequestedAtMs else qualifiedAtMs
        val ownRequestedAtMs = if (ownershipRequestedAtMs >= 0L) ownershipRequestedAtMs else requestedAtMs
        val acquiredAtMs = if (ownershipAcquiredAtMs >= 0L) ownershipAcquiredAtMs else timeProvider()
        var preparedStakeValidatedAtMs = 0L
        var freshScreenScanCompletedAtMs = 0L
        var betButtonValidatedAtMs = 0L
        var stakeSyncCompletedAtMs = 0L
        var stakeVerifiedAtMs = 0L
        var betTapDispatchedAtMs = 0L
        var betAcceptanceConfirmedAtMs = 0L
        var usedPreparedStakeFastPath = false

        fun currentTimings() = BetExecutionTimings(
            signalDetectedAtMs = detectedAtMs,
            signalQualifiedAtMs = qualifiedAtMs,
            executionRequestedAtMs = requestedAtMs,
            ownershipRequestedAtMs = ownRequestedAtMs,
            ownershipAcquiredAtMs = acquiredAtMs,
            preparedStakeValidatedAtMs = preparedStakeValidatedAtMs,
            freshScreenScanCompletedAtMs = freshScreenScanCompletedAtMs,
            betButtonValidatedAtMs = betButtonValidatedAtMs,
            stakeSyncCompletedAtMs = stakeSyncCompletedAtMs,
            stakeVerifiedAtMs = stakeVerifiedAtMs,
            betTapDispatchedAtMs = betTapDispatchedAtMs,
            betAcceptanceConfirmedAtMs = betAcceptanceConfirmedAtMs,
            usedPreparedStakeFastPath = usedPreparedStakeFastPath
        )

        // Execution budget starts only after the valid signal is accepted and execution ownership is acquired.
        fun budgetExpired(): Boolean = (timeProvider() - acquiredAtMs) >= BUDGET_MS

        // 1. Pre-checks
        if (!isRunning && !isManualTrigger) {
            return abort(stake, "Engine is paused", LogCategory.SKIP, timings = currentTimings())
        }
        if (hasActiveBet || handLockedForRound) {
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

        // 3. Fresh lightweight scan (S2) to validate current betting window, stake node, and enabled BET button.
        val scan = runFreshPreBetScan(config, preferredBetBounds, acquiredAtMs)
        freshScreenScanCompletedAtMs = timeProvider()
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
        betButtonValidatedAtMs = timeProvider()
        val initialStakeField = scan.stakeField
            ?: return abort(stake, "Stake box not found", LogCategory.ERROR, timings = currentTimings())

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

            if (preparedValidation.valid &&
                activeScan.phase == GamePhase.BETTING_OPEN &&
                activeBetBtn.isEnabled &&
                activeBetBtn.isVisible
            ) {
                preparedStakeValidatedAtMs = timeProvider()
                usedPreparedStakeFastPath = true
                onLog(
                    LogCategory.STAKE,
                    "PREPARED STAKE REUSED",
                    "Reusing verified stake $formattedStake (v$currentAuthVersion) without duplicate edit"
                )
                syncResult = StakeSyncResult(
                    success = true,
                    alreadySynced = true,
                    readBackText = preparedValidation.liveReadBackText,
                    readBackValue = preparedValidation.liveReadBackValue,
                    usedTouchTap = false
                )

                // STEP 3: STAKE READ-BACK VERIFICATION (against fresh scan field + live focus check, zero extra edit)
                lastOperationOrder.add("STAKE READ-BACK VERIFICATION")
                driver.lastOperationOrder = lastOperationOrder.toList()
                val immediateVerify = driver.verifyStakeImmediatelyBeforeTap(
                    fieldTarget = activeStakeField,
                    expectedValue = targetStake,
                    tolerance = config.stakeTolerance,
                    syncResult = syncResult,
                    preferredBetPanelBounds = preferredBetBounds,
                    requireLiveReadBack = true,
                    knownLiveField = activeStakeField
                )
                stakeVerifiedAtMs = immediateVerify.verifiedAtMs
                if (!immediateVerify.verified) {
                    usedPreparedStakeFastPath = false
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
                        usedPreparedStakeFastPath = false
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
            usedPreparedStakeFastPath = false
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
                forceWriteAndVerify = true,
                progressionVersion = currentAuthVersion,
                gameId = resolvedGameId,
                packageName = resolvedPackageName,
                sessionGeneration = sessionGeneration
            )
            stakeSyncCompletedAtMs = timeProvider()
            touchTapUsedForStake = syncResult.usedTouchTap
            if (!syncResult.success) {
                return abort(
                    targetStake,
                    syncResult.errorReason ?: "stake could not be set (field shows ${syncResult.readBackText})",
                    LogCategory.ERROR,
                    stakeReadBack = syncResult.readBackText,
                    dismissImeIfOpened = touchTapUsedForStake,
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
                    dismissImeIfOpened = touchTapUsedForStake,
                    timings = currentTimings()
                )
            }
            freshStakeReadBack = syncResult.readBackText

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
            stakeVerifiedAtMs = settleOutcome.verifiedAtMs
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

        // STEP 5: BET BUTTON CLICK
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
            betTapDispatchedAtMs = timeProvider()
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
        betTapDispatchedAtMs = timeProvider()
        val finalTimings = currentTimings()
        onTapDispatched?.invoke()

        onLog(
            LogCategory.BET,
            "Bet tapped $formattedStake",
            "Wanted $formattedStake, read back '$freshStakeReadBack', method=${tapResult.outcome} | " +
                "signalToTap=${finalTimings.signalToTapTotalMs}ms (lockWait=${finalTimings.ownershipWaitMs}ms, " +
                "sync=${finalTimings.stakeSyncDurationMs}ms, verify=${finalTimings.stakeVerifyDurationMs}ms, " +
                "tap=${finalTimings.tapDispatchDelayMs}ms)"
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
            usedPreparedStakeFastPath = usedPreparedStakeFastPath,
            detectedAtMs = detectedAtMs,
            qualifiedAtMs = qualifiedAtMs,
            requestedAtMs = requestedAtMs,
            ownRequestedAtMs = ownRequestedAtMs,
            acquiredAtMs = acquiredAtMs,
            preparedStakeValidatedAtMs = preparedStakeValidatedAtMs,
            freshScreenScanCompletedAtMs = freshScreenScanCompletedAtMs,
            betButtonValidatedAtMs = betButtonValidatedAtMs,
            stakeSyncCompletedAtMs = stakeSyncCompletedAtMs,
            stakeVerifiedAtMs = stakeVerifiedAtMs,
            betTapDispatchedAtMs = betTapDispatchedAtMs
        )
    }

    private data class SettleVerifyOutcome(
        val verifiedAtMs: Long = 0L,
        val freshStakeReadBack: String = "",
        val freshBetButton: com.example.service.UiTarget? = null,
        val usingHandIndex: Int = 1,
        val verifiedScreenForTap: com.example.service.ScreenMap? = null,
        val abortResult: BetAttemptResult? = null
    )

    private fun buildCalibratedBetTarget(
        currentScan: com.example.service.ScreenMap,
        preferredBetBounds: RectBounds?
    ): com.example.service.UiTarget? {
        if (preferredBetBounds == null || preferredBetBounds.isEmpty) return null
        if (!currentScan.gameWindowFound || currentScan.phase != GamePhase.BETTING_OPEN) return null
        if (currentScan.cancelButton != null || currentScan.cashOutButton != null || currentScan.stakeField == null) return null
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

    private suspend fun runFreshPreBetScan(
        config: StrategyConfig,
        preferredBetBounds: RectBounds?,
        acquiredAtMs: Long
    ): com.example.service.ScreenMap {
        val prevScan = scheduler.lastScreenMap
        val prevScanAgeMs = if (prevScan != null && prevScan.timestampMs > 0L) {
            (timeProvider() - prevScan.timestampMs).coerceAtLeast(0L)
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
            val budgetExpiredNow = (timeProvider() - acquiredAtMs) >= BUDGET_MS
            if ((!scan.gameWindowFound ||
                    (scan.betButton == null && scan.cancelButton == null && preferredBetBounds == null)) &&
                !budgetExpiredNow
            ) {
                scan = scheduler.runScan(
                    reason = ScanReason.PRE_BET_S2,
                    preferredBetPanelBounds = preferredBetBounds,
                    skipOcr = false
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
        val imeClosedAfterSync = !driver.hasImeWindow()
        val fastPathNoLayoutSettle = !syncResult.usedTouchTap &&
            imeClosedAfterSync &&
            activeScan.phase == GamePhase.BETTING_OPEN &&
            activeBetBtn.isEnabled &&
            activeBetBtn.isVisible

        if (fastPathNoLayoutSettle) {
            if ((timeProvider() - acquiredAtMs) >= BUDGET_MS) {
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
                knownLiveField = activeStakeField.takeIf { it.nodeId.startsWith("ocr_") && syncResult.alreadySynced }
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
            return SettleVerifyOutcome(
                verifiedAtMs = immediateVerify.verifiedAtMs,
                freshStakeReadBack = immediateVerify.readBackText,
                freshBetButton = activeBetBtn,
                usingHandIndex = activeScan.usingHandIndex,
                verifiedScreenForTap = activeScan
            )
        }

        val stakeReadText = syncResult.readBackText
        if ((timeProvider() - acquiredAtMs) >= BUDGET_MS) {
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
        val hasIme = driver.hasImeWindow()
        val remainingPreTapMs = (BUDGET_MS - (timeProvider() - acquiredAtMs)).coerceAtLeast(120L)
        val settleResult = driver.closeKeyboardAndWaitLayoutSettleDetailed(
            settleIntervalMs = if (hasIme) 20L else 0L,
            timeoutMs = minOf(if (hasIme) 1200L else 500L, remainingPreTapMs),
            preferredBetPanelBounds = preferredBetBounds,
            preKeyboardBetBounds = preKeyboardBetBounds
        )
        val settledScan = settleResult.scan ?: return SettleVerifyOutcome(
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
            knownLiveField = settledField?.takeIf { it.nodeId.startsWith("ocr_") }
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
            verifiedScreenForTap = settledScan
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
        usedPreparedStakeFastPath: Boolean,
        detectedAtMs: Long,
        qualifiedAtMs: Long,
        requestedAtMs: Long,
        ownRequestedAtMs: Long,
        acquiredAtMs: Long,
        preparedStakeValidatedAtMs: Long,
        freshScreenScanCompletedAtMs: Long,
        betButtonValidatedAtMs: Long,
        stakeSyncCompletedAtMs: Long,
        stakeVerifiedAtMs: Long,
        betTapDispatchedAtMs: Long
    ): BetAttemptResult {
        // 7. Confirm (S3): Require positive bet-acceptance evidence (Cancel, Cash Out, or stake balance deduction).
        // Never treat IN_FLIGHT alone as confirmed, because a delayed tap after betting closes ("stage out")
        // lands on IN_FLIGHT without an active bet.
        var confirmed = false
        var timedOutStageOut = false
        var betAcceptanceConfirmedAtMs = 0L
        for (poll in 1..13) {
            val pollDelay = when (poll) {
                1 -> 25L
                2 -> 40L
                3 -> 60L
                else -> 80L
            }
            delay(pollDelay)
            val skipOcrThisPoll = poll < 7
            var confirmScan = scheduler.runScan(
                reason = ScanReason.CONFIRM_S3,
                preferredBetPanelBounds = preferredBetBounds,
                skipOcr = skipOcrThisPoll
            )
            var balanceDeducted = preBetScan.balance != null && confirmScan.balance != null &&
                (preBetScan.balance - confirmScan.balance) >= targetStake * 0.90
            if (confirmScan.cancelButton != null || confirmScan.cashOutButton != null || balanceDeducted) {
                betAcceptanceConfirmedAtMs = timeProvider()
                confirmed = true
                break
            }
            var stageOutInFlight = confirmScan.phase == GamePhase.IN_FLIGHT
            if (stageOutInFlight && skipOcrThisPoll) {
                confirmScan = scheduler.runScan(
                    reason = ScanReason.CONFIRM_S3,
                    preferredBetPanelBounds = preferredBetBounds,
                    skipOcr = false
                )
                balanceDeducted = preBetScan.balance != null && confirmScan.balance != null &&
                    (preBetScan.balance - confirmScan.balance) >= targetStake * 0.90
                if (confirmScan.cancelButton != null || confirmScan.cashOutButton != null || balanceDeducted) {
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

        val finalTimings = BetExecutionTimings(
            signalDetectedAtMs = detectedAtMs,
            signalQualifiedAtMs = qualifiedAtMs,
            executionRequestedAtMs = requestedAtMs,
            ownershipRequestedAtMs = ownRequestedAtMs,
            ownershipAcquiredAtMs = acquiredAtMs,
            preparedStakeValidatedAtMs = preparedStakeValidatedAtMs,
            freshScreenScanCompletedAtMs = freshScreenScanCompletedAtMs,
            betButtonValidatedAtMs = betButtonValidatedAtMs,
            stakeSyncCompletedAtMs = stakeSyncCompletedAtMs,
            stakeVerifiedAtMs = stakeVerifiedAtMs,
            betTapDispatchedAtMs = betTapDispatchedAtMs,
            betAcceptanceConfirmedAtMs = betAcceptanceConfirmedAtMs,
            usedPreparedStakeFastPath = usedPreparedStakeFastPath
        )

        return if (confirmed) {
            if (currentRecoveryState.isRecoveryActive) {
                recoveryStageCallback?.invoke(RecoveryStageState.BET_PLACED_WITH_RECOVERY_STAKE)
            }
            onLog(
                LogCategory.BET,
                "Bet placed $formattedStake",
                "Bet confirmed successfully (fastPath=$usedPreparedStakeFastPath, signalToTap=${finalTimings.signalToTapTotalMs}ms, confirm=${finalTimings.acceptanceConfirmDurationMs}ms)"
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

    private suspend fun abort(
        stake: Double,
        reason: String,
        category: LogCategory,
        stakeReadBack: String = "",
        dismissImeIfOpened: Boolean = false,
        timings: BetExecutionTimings = BetExecutionTimings()
    ): BetAttemptResult {
        if (dismissImeIfOpened && driver.hasImeWindow()) {
            driver.closeKeyboardAndWaitLayoutSettleDetailed(50L, 500L, null)
        }
        driver.clearDebounceGroup("bet")
        driver.lastOperationOrder = lastOperationOrder.toList()
        onLog(category, reason, "Wanted ${StakeCalculator.formatStake(stake)}")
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
