package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import com.example.service.SwitchState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.engine.AcoChipState
import com.example.data.engine.EngineUiState
import com.example.data.engine.PatternSignalStage
import com.example.data.engine.StakeCalculator
import com.example.data.engine.UiPresentationMapper
import com.example.data.engine.UiSystemState
import com.example.data.engine.UiSystemStateStabilizer
import com.example.data.model.CashOutMode
import com.example.data.model.RoundRecord
import com.example.data.model.StrategyConfig
import com.example.ui.components.BmButton
import com.example.ui.components.BmButtonKind
import com.example.ui.theme.CoralDanger
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GoldAccent
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StateAcoBlue
import com.example.ui.theme.StateFindingAmber
import com.example.ui.theme.StateInRoundPurple
import com.example.ui.theme.StateSafetyRed
import com.example.ui.theme.StateStoppedGrey
import com.example.ui.theme.StateWatchingGreen

@Composable
fun SimpleHomeScreen(
    engineState: EngineUiState,
    config: StrategyConfig,
    lastFiveResults: List<RoundRecord>,
    pendingUnverifiedCount: Int = 0,
    keepScreenAwake: Boolean = false,
    onToggleStartStop: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleFloatingHand: (Boolean) -> Unit,
    onToggleHandAutoBet: (Boolean) -> Unit = {},
    onToggleKeepScreenAwake: (Boolean) -> Unit = {},
    onCancelAlarm: () -> Unit = {},
    onSwitchToOverlay: () -> Unit = {},
    onExitApp: () -> Unit = {},
    onClearHistory: () -> Unit = {},
    onRestartSession: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showClearHistoryDialog by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var showRestartSessionDialog by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val cashOutMode = config.resolvedCashOutMode()
    val acoPresentation = UiPresentationMapper.mapAcoChip(
        enabled = cashOutMode == CashOutMode.GAME_ACO,
        status = engineState.gameAutoCashOutStatus,
        switchState = engineState.gameAutoCashOutState,
        requestedTarget = engineState.gameAutoCashOutRequestedTarget ?: config.gameAutoCashOutTarget.takeIf { cashOutMode == CashOutMode.GAME_ACO },
        verifiedTarget = engineState.gameAutoCashOutVerifiedTarget,
        warning = engineState.gameAutoCashOutWarning
    )
    val isSafetyBlocked = engineState.isSafetyStopped ||
        UiPresentationMapper.isSafetyStopped(engineState.monitorStatusLabel, engineState.statusLine)
    val isOperationallyActive = UiPresentationMapper.isOperationallyActive(
        serviceConnected = engineState.serviceConnected,
        isRunning = engineState.isRunning,
        isHeartbeatActive = engineState.isHeartbeatActive,
        isSafetyStopped = isSafetyBlocked,
        isPausedReconnecting = engineState.isPausedReconnecting
    )
    val homeStateStabilizer = androidx.compose.runtime.remember { UiSystemStateStabilizer() }
    val rawUiSystemState = UiPresentationMapper.resolveSystemState(
        serviceConnected = engineState.serviceConnected,
        isRunning = engineState.isRunning,
        isAlarmActive = engineState.isAlarmActive,
        isSafetyStopped = isSafetyBlocked,
        recoveryState = engineState.recoveryState,
        cashOutMode = cashOutMode,
        acoChipState = acoPresentation.state,
        inRound = UiPresentationMapper.isInRound(engineState.phase, engineState.betLifecycleState),
        isHeartbeatActive = engineState.isHeartbeatActive,
        isPausedReconnecting = engineState.isPausedReconnecting
    )
    val nowMs = System.currentTimeMillis()
    val uiSystemState = androidx.compose.runtime.remember(
        rawUiSystemState,
        acoPresentation.state,
        engineState.gameAutoCashOutStatus,
        engineState.gameAutoCashOutState,
        engineState.lastScanAtMs
    ) {
        homeStateStabilizer.resolveState(
            rawState = rawUiSystemState,
            acoChipState = acoPresentation.state,
            acoStatus = engineState.gameAutoCashOutStatus,
            acoSwitchState = engineState.gameAutoCashOutState,
            nowMs = nowMs
        )
    }
    val isScanStale = engineState.isRunning && engineState.lastScanAtMs > 0L && (nowMs - engineState.lastScanAtMs) >= 4_000L
    val scanAgeMs = if (engineState.lastScanAtMs > 0L) (nowMs - engineState.lastScanAtMs).coerceAtLeast(0L) else 0L
    val debtJustCleared = engineState.debtClearedAtMs > 0L && (nowMs - engineState.debtClearedAtMs) in 0L..12_000L &&
        engineState.consecutiveLosses == 0 && engineState.recoveryDeficit <= 0.01
    val shortSubtitle = UiPresentationMapper.resolveShortSubtitle(
        uiState = uiSystemState,
        isAlarmActive = engineState.isAlarmActive,
        activeAlarmTitle = engineState.activeAlarmTitle,
        acoPresentation = acoPresentation,
        rawStatusLine = engineState.statusLine,
        isScanStale = isScanStale,
        lastScanAgeMs = scanAgeMs,
        debtJustCleared = debtJustCleared,
        isRunning = engineState.isRunning,
        isHeartbeatActive = engineState.isHeartbeatActive,
        handAutoBetEnabled = engineState.handAutoBetEnabled
    )
    val effectiveBase = engineState.effectiveBaseStake.takeIf { it.isFinite() && it > 0.0 } ?: config.baseStake
    val recoveryStrip = UiPresentationMapper.buildRecoveryStrip(
        baseStake = effectiveBase,
        nextStake = engineState.currentStake,
        consecutiveLosses = engineState.consecutiveLosses,
        recoveryDeficit = engineState.recoveryDeficit,
        currency = engineState.currency,
        debtJustCleared = debtJustCleared
    )
    val statusColor by animateColorAsState(
        targetValue = when (uiSystemState) {
            UiSystemState.STOPPED -> StateStoppedGrey
            UiSystemState.DISCONNECTED -> CoralDanger
            UiSystemState.RECONNECTING -> StateFindingAmber
            UiSystemState.FINDING_GAME -> StateFindingAmber
            UiSystemState.ACO_SETUP -> StateAcoBlue
            UiSystemState.WATCHING -> StateWatchingGreen
            UiSystemState.IN_ROUND -> StateInRoundPurple
            UiSystemState.BLOCKED_SAFETY -> StateSafetyRed
        },
        label = "statusColor"
    )
    val pillLabel = if (engineState.isAlarmActive) "STOP ALARM" else uiSystemState.label

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "BetManager",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "${engineState.gameName} · ${engineState.siteUrl}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (engineState.serviceConnected) {
                            androidx.compose.material3.OutlinedButton(
                                onClick = onSwitchToOverlay,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("overlay_mode_button")
                            ) {
                                Text("Overlay", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        Surface(
                            color = statusColor.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(statusColor)
                                )
                                Text(
                                    text = pillLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = statusColor,
                                    maxLines = 1,
                                    modifier = Modifier.testTag("home_primary_status_pill")
                                )
                            }
                        }
                    }
                }
            }

            if (engineState.isAlarmActive) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CoralDanger.copy(alpha = 0.16f)),
                        border = BorderStroke(1.5.dp, CoralDanger),
                        modifier = Modifier.testTag("cancel_alarm_banner")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = engineState.activeAlarmTitle ?: "Pattern Alarm Ringing",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = CoralDanger
                                )
                                Text(
                                    text = "Tap Stop Alarm to silence sound and notification.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            BmButton(
                                text = "Stop Alarm",
                                onClick = onCancelAlarm,
                                kind = BmButtonKind.STOP,
                                icon = Icons.Filled.Stop,
                                modifier = Modifier.testTag("cancel_alarm_button")
                            )
                        }
                    }
                }
            }

            if (!engineState.serviceConnected) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                        ),
                        border = BorderStroke(1.dp, CoralDanger.copy(alpha = 0.45f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AccessibilityNew,
                                    contentDescription = "Accessibility required",
                                    tint = CoralDanger
                                )
                                Text(
                                    text = "Enable BetManager Automation",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "Turn on BetManager Automation in Android Accessibility Settings so BetManager can track current crashes and tap verified bets.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            BmButton(
                                text = "Open Accessibility Settings",
                                onClick = onOpenAccessibilitySettings,
                                kind = BmButtonKind.SOFT,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("enable_accessibility_button")
                            )
                        }
                    }
                }
            }

            // Primary Start/Stop, Exit & Floating BET Hand Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = uiSystemState.label.uppercase(),
                                style = MaterialTheme.typography.labelMedium,
                                color = statusColor
                            )
                            Text(
                                text = cashOutMode.shortLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("home_cashout_mode_badge")
                            )
                        }
                        Text(
                            text = shortSubtitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("home_status_line")
                        )

                        // Shared Recovery Strip: Base -> Next, Losses, Debt (+ Cont. rec. chip beside, never over pattern)
                        Surface(
                            color = if (recoveryStrip.debtJustCleared) EmeraldPrimary.copy(alpha = 0.14f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (recoveryStrip.debtJustCleared) EmeraldPrimary.copy(alpha = 0.45f)
                                else if (recoveryStrip.hasDebt) GoldAccent.copy(alpha = 0.45f)
                                else MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_recovery_strip")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = recoveryStrip.toHomeLine(),
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (recoveryStrip.debtJustCleared) EmeraldPrimary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (recoveryStrip.debtJustCleared) {
                                    Surface(
                                        color = EmeraldPrimary.copy(alpha = 0.18f),
                                        shape = RoundedCornerShape(50),
                                        modifier = Modifier.padding(start = 6.dp)
                                    ) {
                                        Text(
                                            text = "Debt cleared",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = EmeraldPrimary,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                } else if (engineState.continuousRecoveryEnabled) {
                                    val crColor = if (engineState.isContinuousRecoveryActive) GoldAccent else EmeraldPrimary
                                    Surface(
                                        color = crColor.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(50),
                                        border = BorderStroke(1.dp, crColor.copy(alpha = 0.45f)),
                                        modifier = Modifier
                                            .padding(start = 6.dp)
                                            .testTag("continuous_recovery_home_status")
                                    ) {
                                        Text(
                                            text = if (engineState.isContinuousRecoveryActive) "Cont. rec. ON" else "Cont. rec.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = crColor,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BmButton(
                                text = if (engineState.isRunning) "Stop" else "Start",
                                onClick = onToggleStartStop,
                                kind = if (engineState.isRunning) BmButtonKind.STOP else BmButtonKind.GO,
                                icon = if (engineState.isRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("start_stop_button")
                            )
                            BmButton(
                                text = "Exit",
                                onClick = onExitApp,
                                kind = BmButtonKind.STOP,
                                icon = Icons.AutoMirrored.Filled.ExitToApp,
                                modifier = Modifier
                                    .weight(0.68f)
                                    .testTag("exit_app_button")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.TouchApp,
                                        contentDescription = "Floating BET hand",
                                        tint = EmeraldPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = if (cashOutMode == CashOutMode.TIMED) {
                                            "Floating BET & CASH Hands"
                                        } else {
                                            "Floating BET Hand"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = engineState.betTargetSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (engineState.betTargetDetected) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (cashOutMode == CashOutMode.TIMED) {
                                    Text(
                                        text = engineState.cashOutTargetSummary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (engineState.cashOutTargetDetected) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Switch(
                                checked = config.showFloatingHand,
                                onCheckedChange = onToggleFloatingHand,
                                modifier = Modifier.testTag("floating_hand_toggle")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto Bet (BET Hand)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                val autoSubtitle = when {
                                    engineState.handAutoBetEnabled && isOperationallyActive ->
                                        "Automatically taps calibrated BET hand each trigger"
                                    engineState.handAutoBetEnabled && (uiSystemState == UiSystemState.RECONNECTING || engineState.isPausedReconnecting) ->
                                        "Paused while reconnecting — not betting"
                                    engineState.handAutoBetEnabled ->
                                        "Monitoring inactive — not betting"
                                    isSafetyBlocked ->
                                        "Blocked by safety stop — fix limits or balance"
                                    !engineState.serviceConnected ->
                                        "Enable Accessibility Service first"
                                    else ->
                                        "Manual tap only — enable for automatic hand betting"
                                }
                                val autoColor = when {
                                    engineState.handAutoBetEnabled && isOperationallyActive -> EmeraldPrimary
                                    engineState.handAutoBetEnabled -> GoldAccent
                                    isSafetyBlocked -> CoralDanger
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Text(
                                    text = autoSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = autoColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = engineState.handAutoBetEnabled,
                                onCheckedChange = onToggleHandAutoBet,
                                modifier = Modifier.testTag("auto_bet_hand_toggle")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.BrightnessHigh,
                                        contentDescription = "Never sleep keep screen active",
                                        tint = if (keepScreenAwake) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Never Sleep (Keep Screen On)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = if (keepScreenAwake) {
                                        "Screen stays active while watching and betting"
                                    } else {
                                        "Allow normal Android screen timeout"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (keepScreenAwake) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = keepScreenAwake,
                                onCheckedChange = onToggleKeepScreenAwake,
                                modifier = Modifier.testTag("never_sleep_toggle")
                            )
                        }
                    }
                }
            }

            // Unified Cash-Out Mode / 4-State ACO Chip Card
            item {
                val (acoBg, acoBorder, acoAccent) = when (acoPresentation.state) {
                    AcoChipState.OFF -> Triple(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.onSurfaceVariant)
                    AcoChipState.SETUP -> Triple(StateAcoBlue.copy(alpha = 0.12f), StateAcoBlue, StateAcoBlue)
                    AcoChipState.READY -> Triple(EmeraldPrimary.copy(alpha = 0.14f), EmeraldPrimary, EmeraldPrimary)
                    AcoChipState.FIX_NEEDED -> Triple(CoralDanger.copy(alpha = 0.14f), CoralDanger, CoralDanger)
                }
                val iconVector = when (acoPresentation.state) {
                    AcoChipState.FIX_NEEDED -> Icons.Filled.Warning
                    AcoChipState.READY -> Icons.Filled.CheckCircle
                    else -> Icons.Outlined.Info
                }
                val reqTargetText = when (cashOutMode) {
                    CashOutMode.GAME_ACO -> "${com.example.data.engine.AutoCashOutEnforcer.formatTarget(config.gameAutoCashOutTarget)}×"
                    CashOutMode.TIMED -> "${com.example.data.engine.StakeCalculator.formatStake(config.timedAutoCashOutSeconds)}s"
                    CashOutMode.MANUAL -> "Manual"
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = acoBg),
                    border = BorderStroke(1.5.dp, acoBorder),
                    modifier = Modifier.fillMaxWidth().testTag("auto_cash_out_warning_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = iconVector,
                            contentDescription = "Cash-out status",
                            tint = acoAccent,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "CASH-OUT · ${cashOutMode.label}",
                                style = MaterialTheme.typography.labelMedium,
                                color = acoAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when (cashOutMode) {
                                    CashOutMode.GAME_ACO -> acoPresentation.shortReason
                                    CashOutMode.TIMED -> "Floating CASH hand triggers after $reqTargetText flight"
                                    CashOutMode.MANUAL -> "No automatic cash-out active"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (acoPresentation.state == AcoChipState.FIX_NEEDED) CoralDanger else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            color = acoAccent.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, acoAccent.copy(alpha = 0.45f)),
                            modifier = Modifier.testTag("home_aco_chip")
                        ) {
                            Text(
                                text = when (cashOutMode) {
                                    CashOutMode.GAME_ACO -> acoPresentation.chipText
                                    CashOutMode.TIMED -> "Timed $reqTargetText"
                                    CashOutMode.MANUAL -> "Off"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = acoAccent,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // Recorded Multipliers & Strategy Pattern Tracker Box
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.testTag("pattern_tracker_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "RECORDED CRASHES & PATTERNS",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            val (badgeText, badgeBg, badgeTextCol) = when {
                                engineState.isContinuousRecoveryActive ->
                                    Triple("RECOVERY TAKEOVER", GoldAccent.copy(alpha = 0.22f), GoldAccent)
                                engineState.patternSignalStage == PatternSignalStage.HIGH_SIGNAL ->
                                    Triple("🔔 TIME TO BET!", EmeraldPrimary.copy(alpha = 0.18f), EmeraldPrimary)
                                engineState.patternSignalStage == PatternSignalStage.PRE_SIGNAL ->
                                    Triple("⚠️ PRE-SIGNAL (1 AWAY)", GoldAccent.copy(alpha = 0.18f), GoldAccent)
                                config.bettingMode == com.example.data.model.BettingMode.BET_EVERY_ROUND ->
                                    Triple("BET EVERY ROUND", MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), MaterialTheme.colorScheme.primary)
                                else ->
                                    Triple("WATCHING", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                            }

                            Surface(
                                color = badgeBg,
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, badgeTextCol.copy(alpha = 0.45f))
                            ) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = badgeTextCol,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        // Recorded Multipliers horizontal row
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Live Multipliers (${engineState.recordedMultipliers.size} recorded)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Newest ← Oldest",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (engineState.recordedMultipliers.isEmpty()) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp)),
                                    color = MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Text(
                                        text = if (engineState.isRunning) "Watching game screen for crashed multipliers..." else "Press Start to monitor crashed multipliers",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            } else {
                                LazyRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("recorded_multipliers_row"),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(engineState.recordedMultipliers) { mult ->
                                        val (pillBg, pillStroke, pillText) = when {
                                            mult < 2.0 -> Triple(Color(0xFFD8E4F0), Color(0xFF5B88C4), Color(0xFF1C4278))
                                            mult < 10.0 -> Triple(Color(0xFFE8DCF0), Color(0xFF9668B8), Color(0xFF58287A))
                                            else -> Triple(Color(0xFFF2D8E6), Color(0xFFC25B96), Color(0xFF821A58))
                                        }
                                        Surface(
                                            color = pillBg,
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, pillStroke)
                                        ) {
                                            Text(
                                                text = "${StakeCalculator.formatStake(mult)}x",
                                                fontFamily = MonoFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = pillText,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Pattern Progress and Trigger Status
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = engineState.patternProgress.ruleName.ifBlank { "Strategy Pattern" },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${engineState.patternProgress.matchedCount}/${engineState.patternProgress.requiredCount}",
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (engineState.isPatternMatched) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            LinearProgressIndicator(
                                progress = { engineState.patternProgress.progressPercent },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp)),
                                color = if (engineState.isPatternMatched) EmeraldPrimary else if (engineState.patternSignalStage == PatternSignalStage.PRE_SIGNAL) GoldAccent else EmeraldPrimary.copy(alpha = 0.7f),
                                trackColor = MaterialTheme.colorScheme.surface
                            )

                            Text(
                                text = engineState.patternProgress.statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("pattern_progress_text")
                            )
                        }
                    }
                }
            }

            // Telemetry Metrics Grid
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val afterLossLabel = when (config.afterLoss) {
                        com.example.data.model.AfterLossMode.DOUBLE -> "Double"
                        com.example.data.model.AfterLossMode.ADD -> "Add"
                        com.example.data.model.AfterLossMode.KEEP -> "Keep"
                    }
                    MetricTile(
                        label = "CURRENT STAKE",
                        value = "${StakeCalculator.formatStake(engineState.currentStake)} ${engineState.currency}",
                        subtitle = if (engineState.consecutiveLosses > 0) {
                            "${engineState.consecutiveLosses} loss streak · $afterLossLabel"
                        } else {
                            "$afterLossLabel · Win > ${StakeCalculator.formatStake(config.cashOutTarget)}x"
                        },
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "LAST CRASH",
                        value = engineState.latestCrashMultiplier?.let {
                            "${StakeCalculator.formatStake(it)}x"
                        } ?: "--",
                        subtitle = "${engineState.monitoredCrashCount} new tracked",
                        accentColor = EmeraldPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MetricTile(
                        label = "BALANCE",
                        value = engineState.balance?.let {
                            "${StakeCalculator.formatStake(it)} ${engineState.currency}"
                        } ?: "Not visible",
                        subtitle = if (config.balanceFloor > 0.0) {
                            "Floor ${StakeCalculator.formatStake(config.balanceFloor)}"
                        } else {
                            "Non-blocking read"
                        },
                        modifier = Modifier.weight(1f)
                    )
                    val cleanDebt = if (engineState.recoveryDeficit > 0.01) engineState.recoveryDeficit else 0.0
                    val debtValueText = if (cleanDebt > 0.0) {
                        "-${StakeCalculator.formatStake(cleanDebt)} ${engineState.currency}"
                    } else {
                        "0.00 ${engineState.currency}"
                    }
                    val debtSubtitle = if (cleanDebt > 0.0 || engineState.consecutiveLosses > 0) {
                        "L:${engineState.consecutiveLosses} · Recovery active"
                    } else {
                        "Clear · At base stake"
                    }
                    MetricTile(
                        label = "RECOVERY DEBT",
                        value = debtValueText,
                        subtitle = debtSubtitle,
                        accentColor = if (cleanDebt > 0.0) CoralDanger else EmeraldPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Last 5 Results
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "LAST 5 CONFIRMED RESULTS",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (pendingUnverifiedCount > 0) {
                                Surface(
                                    color = GoldAccent.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.45f)),
                                    modifier = Modifier.testTag("pending_unverified_badge")
                                ) {
                                    Text(
                                        text = "$pendingUnverifiedCount unverified",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GoldAccent,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        if (lastFiveResults.isEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Info,
                                    contentDescription = "No results yet",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "No bets settled yet. Placed bets and crash results will appear here.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            lastFiveResults.forEach { record ->
                                val isWin = record.won == true
                                val isUnknown = record.won == null
                                val badgeColor = when (record.won) {
                                    true -> EmeraldPrimary
                                    false -> CoralDanger
                                    null -> GoldAccent
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isUnknown) Icons.Outlined.Info else Icons.Filled.CheckCircle,
                                            contentDescription = when (record.won) {
                                                true -> "Win"
                                                false -> "Loss"
                                                null -> "Unknown"
                                            },
                                            tint = badgeColor,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column {
                                            Text(
                                                text = when (record.won) {
                                                    true -> "WIN"
                                                    false -> "LOSS"
                                                    null -> "UNKNOWN"
                                                },
                                                style = MaterialTheme.typography.labelLarge,
                                                color = badgeColor
                                            )
                                            Text(
                                                text = "Crash ${StakeCalculator.formatStake(record.crashMultiplier)}x · Stake ${StakeCalculator.formatStake(record.stakePlaced ?: 0.0)}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (isUnknown) "--" else formatSignedProfit(record.profitDelta, engineState.currency),
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeColor
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            androidx.compose.material3.OutlinedButton(
                                onClick = { showClearHistoryDialog = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clear_history_button")
                            ) {
                                Text("Clear History")
                            }
                            androidx.compose.material3.OutlinedButton(
                                onClick = { showRestartSessionDialog = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("restart_session_button")
                            ) {
                                Text("Restart Session")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearHistoryDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            title = { Text("Clear Observation History") },
            text = { Text("Historical crash, multiplier, and pattern observation records will be deleted. Saved strategies, preferences, current balance, and today's settled profits remain preserved.") },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        showClearHistoryDialog = false
                        onClearHistory()
                    },
                    modifier = Modifier.testTag("confirm_clear_history_button")
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showClearHistoryDialog = false }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showRestartSessionDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showRestartSessionDialog = false },
            title = { Text("Restart Play Session") },
            text = { Text("Current automation will stop. Session progress, recovery state, and tracked session balance will be reset to configured starting values. Daily settled records and strategies remain preserved.") },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        showRestartSessionDialog = false
                        onRestartSession()
                    },
                    modifier = Modifier.testTag("confirm_restart_session_button"),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = CoralDanger)
                ) {
                    Text("Restart")
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showRestartSessionDialog = false }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    accentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleLarge,
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatSignedProfit(amount: Double, currency: String): String {
    val prefix = if (amount >= 0.0) "+" else "-"
    return "$prefix${StakeCalculator.formatStake(kotlin.math.abs(amount))} $currency"
}

