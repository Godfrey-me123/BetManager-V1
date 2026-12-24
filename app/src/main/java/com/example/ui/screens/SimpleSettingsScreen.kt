package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.ui.theme.EmeraldPrimary

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import com.example.service.AlarmAudioController
import android.media.RingtoneManager
import android.content.Intent
import android.net.Uri

@Composable
fun SimpleSettingsScreen(
    config: StrategyConfig,
    isAlarmActive: Boolean = false,
    alarmHighSignalEnabled: Boolean = true,
    preSignalNotificationEnabled: Boolean = true,
    alertSoundEnabled: Boolean = true,
    alertVibrationEnabled: Boolean = true,
    gameExitAlarmEnabled: Boolean = true,
    alarmSoundUri: String = "",
    onAlarmSoundUriChange: (String) -> Unit = {},
    onBaseStakeChange: (Double) -> Unit = {},
    onAfterLossModeChange: (AfterLossMode) -> Unit = {},
    onAddAmountChange: (Double) -> Unit = {},
    onStopAfterLossesChange: (Int) -> Unit = {},
    onCashOutTargetChange: (Double) -> Unit = {},
    onBettingModeChange: (BettingMode) -> Unit = {},
    onDailyLossLimitChange: (Double) -> Unit = {},
    onDailyProfitTargetChange: (Double) -> Unit = {},
    onBalanceFloorChange: (Double) -> Unit = {},
    onHeartbeatMsChange: (Long) -> Unit = {},
    onStakeToleranceChange: (Double) -> Unit = {},
    onResetOverlayPosition: () -> Unit = {},
    onResetStakeToBase: () -> Unit = {},
    onCancelAlarm: () -> Unit = {},
    onToggleAlarmHighSignal: (Boolean) -> Unit = {},
    onTogglePreSignalNotification: (Boolean) -> Unit = {},
    onToggleAlertSound: (Boolean) -> Unit = {},
    onToggleAlertVibration: (Boolean) -> Unit = {},
    onToggleGameExitAlarm: (Boolean) -> Unit = {},
    onToggleContinuousRecovery: (Boolean) -> Unit = {},
    onToggleTimedAutoCashOut: (Boolean) -> Unit = {},
    onTimedAutoCashOutSecondsChange: (Double) -> Unit = {},
    onSaveConfig: ((StrategyConfig) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val systemSoundLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val pickedUri: Uri? = result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            onAlarmSoundUriChange(pickedUri?.toString().orEmpty())
        }
    }
    val personalMusicLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            onAlarmSoundUriChange(uri.toString())
        }
    }
    var baseStakeText by remember { mutableStateOf(config.baseStake.toString()) }
    var addAmountText by remember { mutableStateOf(config.addAmount.toString()) }
    var stopLossesText by remember { mutableStateOf(config.stopAfterLosses.toString()) }
    var cashOutTargetText by remember { mutableStateOf(config.cashOutTarget.toString()) }
    var timedCashOutSecondsText by remember {
        mutableStateOf(formatTimedSecondsInput(config.timedAutoCashOutSeconds))
    }
    var autoBalanceBaseStakeEnabled by remember(config.autoBalanceBaseStakeEnabled) {
        mutableStateOf(config.autoBalanceBaseStakeEnabled)
    }
    var startingBalanceText by remember(config.startingBalance) {
        mutableStateOf(config.startingBalance.toString())
    }
    var baseStakePercentageText by remember(config.baseStakePercentage) {
        mutableStateOf(config.baseStakePercentage.toString())
    }
    var growthRecalcPercentageText by remember(config.balanceGrowthRecalcPercentage) {
        mutableStateOf(config.balanceGrowthRecalcPercentage.toString())
    }
    var dropRecalcPercentageText by remember(config.balanceDropRecalcPercentage) {
        mutableStateOf(config.balanceDropRecalcPercentage.toString())
    }
    var minPermittedBaseStakeText by remember(config.minPermittedBaseStake) {
        mutableStateOf(config.minPermittedBaseStake.toString())
    }
    var dailyLossText by remember { mutableStateOf(config.dailyLossLimit.toString()) }
    var dailyProfitText by remember { mutableStateOf(config.dailyProfitTarget.toString()) }
    var balanceFloorText by remember { mutableStateOf(config.balanceFloor.toString()) }
    var heartbeatText by remember { mutableStateOf(config.scanHeartbeatMs.toString()) }
    var toleranceText by remember { mutableStateOf(config.stakeTolerance.toString()) }
    var selectedAfterLossMode by remember(config.afterLoss) { mutableStateOf(config.afterLoss) }
    var selectedBettingMode by remember(config.bettingMode) { mutableStateOf(config.bettingMode) }
    var selectedContinuousRecovery by remember(config.continuousRecoveryPinkAbove10x) {
        mutableStateOf(config.continuousRecoveryPinkAbove10x)
    }
    var selectedTimedAutoCashOut by remember(config.timedAutoCashOutEnabled) {
        mutableStateOf(config.timedAutoCashOutEnabled)
    }
    var selectedGameAutoCashOut by remember(config.gameAutoCashOutEnabled) {
        mutableStateOf(config.gameAutoCashOutEnabled)
    }
    var gameAutoCashOutTargetText by remember {
        mutableStateOf(config.gameAutoCashOutTarget.toString())
    }
    var isSavedMessageVisible by remember { mutableStateOf(false) }
    var moreExpanded by remember { mutableStateOf(false) }

    val parsedTimedSeconds = timedCashOutSecondsText.toDoubleOrNull()
    val isTimedSecondsValid = parsedTimedSeconds != null &&
        parsedTimedSeconds.isFinite() &&
        parsedTimedSeconds >= 0.5 &&
        parsedTimedSeconds <= 300.0

    val parsedGameTarget = gameAutoCashOutTargetText.toDoubleOrNull()
    val isGameTargetValid = parsedGameTarget != null &&
        parsedGameTarget.isFinite() &&
        parsedGameTarget >= 1.01

    LaunchedEffect(config.baseStake) {
        if (baseStakeText.toDoubleOrNull() != config.baseStake) baseStakeText = config.baseStake.toString()
    }
    LaunchedEffect(config.addAmount) {
        if (addAmountText.toDoubleOrNull() != config.addAmount) addAmountText = config.addAmount.toString()
    }
    LaunchedEffect(config.stopAfterLosses) {
        if (stopLossesText.toIntOrNull() != config.stopAfterLosses) stopLossesText = config.stopAfterLosses.toString()
    }
    LaunchedEffect(config.cashOutTarget) {
        if (cashOutTargetText.toDoubleOrNull() != config.cashOutTarget) cashOutTargetText = config.cashOutTarget.toString()
    }
    LaunchedEffect(config.timedAutoCashOutSeconds) {
        if (timedCashOutSecondsText.toDoubleOrNull() != config.timedAutoCashOutSeconds) {
            timedCashOutSecondsText = formatTimedSecondsInput(config.timedAutoCashOutSeconds)
        }
    }
    LaunchedEffect(config.gameAutoCashOutTarget) {
        if (gameAutoCashOutTargetText.toDoubleOrNull() != config.gameAutoCashOutTarget) {
            gameAutoCashOutTargetText = config.gameAutoCashOutTarget.toString()
        }
    }
    LaunchedEffect(config.startingBalance) {
        if (startingBalanceText.toDoubleOrNull() != config.startingBalance) {
            startingBalanceText = config.startingBalance.toString()
        }
    }
    LaunchedEffect(config.baseStakePercentage) {
        if (baseStakePercentageText.toDoubleOrNull() != config.baseStakePercentage) {
            baseStakePercentageText = config.baseStakePercentage.toString()
        }
    }
    LaunchedEffect(config.balanceGrowthRecalcPercentage) {
        if (growthRecalcPercentageText.toDoubleOrNull() != config.balanceGrowthRecalcPercentage) {
            growthRecalcPercentageText = config.balanceGrowthRecalcPercentage.toString()
        }
    }
    LaunchedEffect(config.balanceDropRecalcPercentage) {
        if (dropRecalcPercentageText.toDoubleOrNull() != config.balanceDropRecalcPercentage) {
            dropRecalcPercentageText = config.balanceDropRecalcPercentage.toString()
        }
    }
    LaunchedEffect(config.minPermittedBaseStake) {
        if (minPermittedBaseStakeText.toDoubleOrNull() != config.minPermittedBaseStake) {
            minPermittedBaseStakeText = config.minPermittedBaseStake.toString()
        }
    }

    fun handleSave() {
        val bStake = baseStakeText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: config.baseStake
        val aAmount = addAmountText.toDoubleOrNull()?.takeIf { it >= 0.0 } ?: config.addAmount
        val sLosses = stopLossesText.toIntOrNull()?.takeIf { it >= 0 } ?: config.stopAfterLosses
        val cTarget = cashOutTargetText.toDoubleOrNull()?.takeIf { it >= 1.01 } ?: config.cashOutTarget
        val tCashOutSeconds = parsedTimedSeconds?.takeIf { isTimedSecondsValid } ?: config.timedAutoCashOutSeconds
        val gTarget = parsedGameTarget?.takeIf { isGameTargetValid } ?: config.gameAutoCashOutTarget
        val dLoss = dailyLossText.toDoubleOrNull()?.takeIf { it >= 0.0 } ?: config.dailyLossLimit
        val dProfit = dailyProfitText.toDoubleOrNull()?.takeIf { it >= 0.0 } ?: config.dailyProfitTarget
        val bFloor = balanceFloorText.toDoubleOrNull()?.takeIf { it >= 0.0 } ?: config.balanceFloor
        val hBeat = heartbeatText.toLongOrNull()?.coerceIn(2000L, 15000L) ?: config.scanHeartbeatMs
        val tol = toleranceText.toDoubleOrNull()?.coerceIn(0.01, 1.0) ?: config.stakeTolerance
        val sBal = startingBalanceText.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: config.startingBalance
        val bStakePct = baseStakePercentageText.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: config.baseStakePercentage
        val gPct = growthRecalcPercentageText.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: config.balanceGrowthRecalcPercentage
        val dPct = dropRecalcPercentageText.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: config.balanceDropRecalcPercentage
        val mPermitted = minPermittedBaseStakeText.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: config.minPermittedBaseStake

        val updated = config.copy(
            baseStake = bStake,
            afterLoss = selectedAfterLossMode,
            addAmount = aAmount,
            stopAfterLosses = sLosses,
            cashOutTarget = cTarget,
            targetMultiplier = cTarget,
            timedAutoCashOutEnabled = selectedTimedAutoCashOut,
            timedAutoCashOutSeconds = tCashOutSeconds,
            gameAutoCashOutEnabled = selectedGameAutoCashOut,
            gameAutoCashOutTarget = gTarget,
            bettingMode = selectedBettingMode,
            dailyLossLimit = dLoss,
            dailyProfitTarget = dProfit,
            balanceFloor = bFloor,
            scanHeartbeatMs = hBeat,
            stakeTolerance = tol,
            continuousRecoveryPinkAbove10x = selectedContinuousRecovery,
            startingBalance = sBal,
            baseStakePercentage = bStakePct,
            balanceGrowthRecalcPercentage = gPct,
            balanceDropRecalcPercentage = dPct,
            autoBalanceBaseStakeEnabled = autoBalanceBaseStakeEnabled,
            minPermittedBaseStake = mPermitted
        ).syncProgressionFromLegacy()
        if (!isTimedSecondsValid) {
            timedCashOutSecondsText = formatTimedSecondsInput(tCashOutSeconds)
        }
        if (!isGameTargetValid) {
            gameAutoCashOutTargetText = gTarget.toString()
        }
        if (onSaveConfig != null) {
            onSaveConfig(updated)
        } else {
            onBaseStakeChange(bStake)
            onAfterLossModeChange(selectedAfterLossMode)
            onAddAmountChange(aAmount)
            onStopAfterLossesChange(sLosses)
            onCashOutTargetChange(cTarget)
            onToggleTimedAutoCashOut(selectedTimedAutoCashOut)
            onTimedAutoCashOutSecondsChange(tCashOutSeconds)
            onBettingModeChange(selectedBettingMode)
            onDailyLossLimitChange(dLoss)
            onDailyProfitTargetChange(dProfit)
            onBalanceFloorChange(bFloor)
            onHeartbeatMsChange(hBeat)
            onStakeToleranceChange(tol)
        }
        isSavedMessageVisible = true
    }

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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Button(
                        onClick = { handleSave() },
                        modifier = Modifier.testTag("save_settings_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Save")
                    }
                }
            }

            if (isSavedMessageVisible) {
                item {
                    Surface(
                        color = EmeraldPrimary.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = EmeraldPrimary)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Settings saved successfully and synced with engine",
                                style = MaterialTheme.typography.bodyMedium,
                                color = EmeraldPrimary
                            )
                        }
                    }
                }
            }

            // 4.1 Stake
            item {
                SettingsSectionCard(title = "1. Stake & Progression") {
                    OutlinedTextField(
                        value = baseStakeText,
                        onValueChange = { raw ->
                            baseStakeText = raw
                        },
                        label = { Text("Base stake") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("base_stake_input")
                    )

                    Text(
                        text = "After a loss",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        val options = listOf(
                            AfterLossMode.DOUBLE to "Double",
                            AfterLossMode.ADD to "Add amount",
                            AfterLossMode.KEEP to "Keep same"
                        )
                        options.forEachIndexed { index, (mode, label) ->
                            SegmentedButton(
                                selected = selectedAfterLossMode == mode,
                                onClick = { selectedAfterLossMode = mode },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                                modifier = Modifier.testTag("after_loss_${mode.name.lowercase()}")
                            ) {
                                Text(label, maxLines = 1)
                            }
                        }
                    }

                    AnimatedVisibility(visible = selectedAfterLossMode == AfterLossMode.ADD) {
                        OutlinedTextField(
                            value = addAmountText,
                            onValueChange = { raw ->
                                addAmountText = raw
                            },
                            label = { Text("Add amount after loss") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("add_amount_input")
                        )
                    }

                    Text(
                        text = "After a win: automatically returns to base stake.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = EmeraldPrimary
                    )

                    OutlinedTextField(
                        value = stopLossesText,
                        onValueChange = { raw ->
                            stopLossesText = raw
                        },
                        label = { Text("Stop after N losses in a row (0 = never)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("stop_after_losses_input")
                    )

                    OutlinedTextField(
                        value = cashOutTargetText,
                        onValueChange = { raw ->
                            cashOutTargetText = raw
                        },
                        label = { Text("Target win multiplier (e.g. 2.0x)") },
                        supportingText = {
                            Text("Crash >= target counts as WIN (resets to base); crash < target triggers Double / Add / Keep.")
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("target_multiplier_input")
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = "Timed Auto Cashout (CASHOUT Hand)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (selectedTimedAutoCashOut) {
                                    "ON: CASHOUT hand requests Cash Out after ${formatTimedSecondsInput(parsedTimedSeconds?.takeIf { isTimedSecondsValid } ?: config.timedAutoCashOutSeconds)}s of confirmed upward flight"
                                } else {
                                    "OFF: Separate from multiplier Auto Cash Out; existing BET & game Auto Cash Out rules apply"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selectedTimedAutoCashOut) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = selectedTimedAutoCashOut,
                            onCheckedChange = { checked ->
                                selectedTimedAutoCashOut = checked
                                onToggleTimedAutoCashOut(checked)
                            },
                            modifier = Modifier.testTag("timed_cashout_toggle")
                        )
                    }

                    OutlinedTextField(
                        value = timedCashOutSecondsText,
                        onValueChange = { raw ->
                            timedCashOutSecondsText = raw
                        },
                        label = { Text("Cashout Time (seconds)") },
                        isError = !isTimedSecondsValid,
                        supportingText = {
                            Text(
                                if (isTimedSecondsValid) {
                                    "Default: 6s. CASHOUT hand waits this many seconds after active flight and moving multiplier confirm (0.5s - 300s)."
                                } else {
                                    "Enter a positive number between 0.5 and 300 seconds."
                                }
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("timed_cashout_seconds_input")
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = "Built-in Game Auto Cash Out",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (selectedGameAutoCashOut) {
                                    "ON: Verifies game switch is ON and target is set before placing bet"
                                } else {
                                    "OFF: Game Auto Cash Out configuration skipped"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selectedGameAutoCashOut) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = selectedGameAutoCashOut,
                            onCheckedChange = { checked ->
                                selectedGameAutoCashOut = checked
                            },
                            modifier = Modifier.testTag("game_autocashout_toggle")
                        )
                    }

                    OutlinedTextField(
                        value = gameAutoCashOutTargetText,
                        onValueChange = { raw -> gameAutoCashOutTargetText = raw },
                        label = { Text("Game Auto Cash Out target (e.g. 2.50x)") },
                        isError = !isGameTargetValid,
                        supportingText = {
                            Text(if (isGameTargetValid) "Configured on game before bet placement." else "Enter target >= 1.01")
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("game_autocashout_target_input")
                    )
                }
            }

            // 2. Balance-Based Staking
            item {
                SettingsSectionCard(title = "2. Balance-Based Staking") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = "Auto Balance-Based Base Stake",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (autoBalanceBaseStakeEnabled) {
                                    "ON: Dynamically recalculates base stake from live balance"
                                } else {
                                    "OFF: Uses fixed base stake above"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (autoBalanceBaseStakeEnabled) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoBalanceBaseStakeEnabled,
                            onCheckedChange = { autoBalanceBaseStakeEnabled = it },
                            modifier = Modifier.testTag("auto_balance_stake_toggle")
                        )
                    }

                    OutlinedTextField(
                        value = startingBalanceText,
                        onValueChange = { startingBalanceText = it },
                        label = { Text("Starting balance (TSh)") },
                        supportingText = { Text("Recommended default: 5,000 TSh") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("starting_balance_input")
                    )

                    OutlinedTextField(
                        value = baseStakePercentageText,
                        onValueChange = { baseStakePercentageText = it },
                        label = { Text("Base stake percentage (%)") },
                        supportingText = { Text("Example: 0.03% on 5,000 TSh = 1.50 TSh") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("base_stake_percentage_input")
                    )

                    OutlinedTextField(
                        value = growthRecalcPercentageText,
                        onValueChange = { growthRecalcPercentageText = it },
                        label = { Text("Balance growth recalculation threshold (%)") },
                        supportingText = { Text("Recommended default: 20%") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("growth_recalc_percentage_input")
                    )

                    OutlinedTextField(
                        value = dropRecalcPercentageText,
                        onValueChange = { dropRecalcPercentageText = it },
                        label = { Text("Balance drop recalculation threshold (%)") },
                        supportingText = { Text("Recommended default: 40%") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("drop_recalc_percentage_input")
                    )

                    OutlinedTextField(
                        value = minPermittedBaseStakeText,
                        onValueChange = { minPermittedBaseStakeText = it },
                        label = { Text("Minimum permitted base stake (TSh)") },
                        supportingText = { Text("Downward recalculations are protected by 1 TSh max drop") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("min_permitted_base_stake_input")
                    )
                }
            }

            // 4.3 When to bet
            item {
                SettingsSectionCard(title = "3. When to Bet") {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        val modes = listOf(
                            BettingMode.BET_EVERY_ROUND to "Bet every round",
                            BettingMode.USE_STRATEGY_RULES to "Use strategy rules"
                        )
                        modes.forEachIndexed { index, (mode, label) ->
                            SegmentedButton(
                                selected = selectedBettingMode == mode,
                                onClick = { selectedBettingMode = mode },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                                modifier = Modifier.testTag("betting_mode_${mode.name.lowercase()}")
                            ) {
                                Text(label, maxLines = 1)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = "Continuous Recovery — Pink & Above 10x",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (selectedContinuousRecovery) {
                                    "ON: After Pink or Above 10x triggers and loses, recovery continues every round until win or stop limit"
                                } else {
                                    "OFF: Pink & Above 10x wait for a fresh pattern signal before every recovery bet"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selectedContinuousRecovery) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = selectedContinuousRecovery,
                            onCheckedChange = { checked ->
                                selectedContinuousRecovery = checked
                                onToggleContinuousRecovery(checked)
                            },
                            modifier = Modifier.testTag("continuous_recovery_toggle")
                        )
                    }
                }
            }

            // Pattern Alerts & Alarms
            item {
                SettingsSectionCard(title = "3. Pattern Alerts & Alarms") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Alarm: High Signal (Time to Bet)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Fires when full strategy pattern is met — exact time to bet",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = alarmHighSignalEnabled,
                            onCheckedChange = onToggleAlarmHighSignal,
                            modifier = Modifier.testTag("alarm_high_signal_toggle")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Notification: Pre-Signal (1 Away)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Early warning 1 crash before higher signal to prepare next bet",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = preSignalNotificationEnabled,
                            onCheckedChange = onTogglePreSignalNotification,
                            modifier = Modifier.testTag("presignal_notification_toggle")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sound Alerts",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Play alarm ringtone on high signal and tone on pre-signal",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = alertSoundEnabled,
                            onCheckedChange = onToggleAlertSound,
                            modifier = Modifier.testTag("alert_sound_toggle")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Vibration Alerts",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Distinct haptic vibrations on pattern alerts",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = alertVibrationEnabled,
                            onCheckedChange = onToggleAlertVibration,
                            modifier = Modifier.testTag("alert_vibration_toggle")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = "Game Exit Warning Alarm",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (gameExitAlarmEnabled) {
                                    "ON: Rings on accidental game exit even when other notifications or alarms are OFF"
                                } else {
                                    "OFF: Silent during automatic game session recovery"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (gameExitAlarmEnabled) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = gameExitAlarmEnabled,
                            onCheckedChange = onToggleGameExitAlarm,
                            modifier = Modifier.testTag("game_exit_alarm_toggle")
                        )
                    }

                    Text(
                        text = "Alarm Sound",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (alarmSoundUri.isBlank()) "Current: Default System Alarm Sound" else "Current: $alarmSoundUri",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM or RingtoneManager.TYPE_NOTIFICATION)
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select Alarm Sound")
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, alarmSoundUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
                                }
                                systemSoundLauncher.launch(intent)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("choose_system_sound_button")
                        ) {
                            Text("System Sound", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                personalMusicLauncher.launch(arrayOf("audio/*"))
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("choose_my_music_button")
                        ) {
                            Text("My Music", maxLines = 1)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                AlarmAudioController.previewSoundUri(context, alarmSoundUri)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("preview_alarm_sound_button")
                        ) {
                            Text("Preview Sound", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                onAlarmSoundUriChange("")
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("restore_default_sound_button")
                        ) {
                            Text("Restore Default", maxLines = 1)
                        }
                    }

                    if (isAlarmActive) {
                        OutlinedButton(
                            onClick = onCancelAlarm,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("settings_stop_alarm_button")
                        ) {
                            Text("Stop Active Alarm", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // 4.4 Safety
            item {
                SettingsSectionCard(title = "4. Safety Limits") {
                    OutlinedTextField(
                        value = dailyLossText,
                        onValueChange = { raw -> dailyLossText = raw },
                        label = { Text("Stop when today's loss reaches (0 = off)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = dailyProfitText,
                        onValueChange = { raw -> dailyProfitText = raw },
                        label = { Text("Stop when today's profit reaches (0 = off)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = balanceFloorText,
                        onValueChange = { raw -> balanceFloorText = raw },
                        label = { Text("Balance floor: stop if balance < (0 = off)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // 4.5 More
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clickable { moreExpanded = !moreExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "More",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Icon(
                                imageVector = if (moreExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = "Toggle more settings"
                            )
                        }

                        AnimatedVisibility(visible = moreExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedTextField(
                                    value = heartbeatText,
                                    onValueChange = { raw -> heartbeatText = raw },
                                    label = { Text("Heartbeat scan interval (ms)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = toleranceText,
                                    onValueChange = { raw -> toleranceText = raw },
                                    label = { Text("Stake read-back tolerance") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = onResetStakeToBase,
                                        modifier = Modifier
                                            .weight(1f)
                                             .height(48.dp)
                                    ) {
                                        Icon(Icons.Filled.RestartAlt, contentDescription = null)
                                        Text(" Reset Stake")
                                    }
                                    OutlinedButton(
                                        onClick = onResetOverlayPosition,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                    ) {
                                        Text("Reset Hand Pos")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = { handleSave() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("save_settings_bottom_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Save Configuration")
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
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
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            content()
        }
    }
}

private fun formatTimedSecondsInput(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "6"
    return if (seconds % 1.0 == 0.0) seconds.toInt().toString() else seconds.toString()
}
