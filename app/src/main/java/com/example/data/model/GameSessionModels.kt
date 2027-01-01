package com.example.data.model

import com.example.service.SwitchState
import org.json.JSONObject

/**
 * Independent state machine describing the automatic game session recovery lifecycle.
 * Never replaces StrategyConfig, BettingMode, or AutomationEngine's betting/signal state.
 */
enum class GameRecoveryState {
    IDLE,
    SESSION_ACTIVE,
    GAME_MISSING,
    RECOVERY_PENDING,
    REOPENING_GAME,
    VERIFYING_GAME,
    RESTORING_SESSION,
    READY_TO_RESUME,
    RECOVERY_FAILED;

    val isInRecoveryFlow: Boolean
        get() = this == GAME_MISSING ||
            this == RECOVERY_PENDING ||
            this == REOPENING_GAME ||
            this == VERIFYING_GAME ||
            this == RESTORING_SESSION ||
            this == READY_TO_RESUME ||
            this == RECOVERY_FAILED
}

data class PersistedBetSnapshot(
    val roundSignature: String,
    val stake: Double,
    val targetMultiplier: Double,
    val strategyName: String? = null,
    val placedAtMs: Long = 0L,
    val balanceBeforeBet: Double? = null,
    val balanceAfterConfirm: Double? = null,
    val autoCashOutStateAtBet: SwitchState = SwitchState.UNREADABLE,
    val autoCashOutTargetAtBet: Double? = null,
    val observedCashOutMultiplier: Double? = null,
    val observedWinAmount: Double? = null,
    val latestObservedBalance: Double? = null,
    val strategyDbId: Long? = null,
    val canonicalStrategyId: String? = null,
    val isTapUncertain: Boolean = false,
    val roundEpochId: Long = 0L,
    val awaitingDelayedCrashRead: Boolean = false,
    val baseStakeAtBet: Double? = null,
    val afterLossModeAtBet: AfterLossMode? = null,
    val addAmountAtBet: Double? = null,
    val stopAfterLossesAtBet: Int? = null,
    val resetAfterWinAtBet: Boolean? = null,
    val continuousRecoveryEnabledAtBet: Boolean? = null,
    val timedAutoCashOutEnabledAtBet: Boolean? = null,
    val gameId: String = "",
    val progressionVersionAtBet: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("roundSignature", roundSignature)
        put("stake", stake)
        put("targetMultiplier", targetMultiplier)
        put("strategyName", strategyName ?: JSONObject.NULL)
        put("placedAtMs", placedAtMs)
        put("balanceBeforeBet", balanceBeforeBet ?: JSONObject.NULL)
        put("balanceAfterConfirm", balanceAfterConfirm ?: JSONObject.NULL)
        put("autoCashOutStateAtBet", autoCashOutStateAtBet.name)
        put("autoCashOutTargetAtBet", autoCashOutTargetAtBet ?: JSONObject.NULL)
        put("observedCashOutMultiplier", observedCashOutMultiplier ?: JSONObject.NULL)
        put("observedWinAmount", observedWinAmount ?: JSONObject.NULL)
        put("latestObservedBalance", latestObservedBalance ?: JSONObject.NULL)
        put("strategyDbId", strategyDbId ?: JSONObject.NULL)
        put("canonicalStrategyId", canonicalStrategyId ?: JSONObject.NULL)
        put("isTapUncertain", isTapUncertain)
        put("roundEpochId", roundEpochId)
        put("awaitingDelayedCrashRead", awaitingDelayedCrashRead)
        put("baseStakeAtBet", baseStakeAtBet ?: JSONObject.NULL)
        put("afterLossModeAtBet", afterLossModeAtBet?.name ?: JSONObject.NULL)
        put("addAmountAtBet", addAmountAtBet ?: JSONObject.NULL)
        put("stopAfterLossesAtBet", stopAfterLossesAtBet ?: JSONObject.NULL)
        put("resetAfterWinAtBet", resetAfterWinAtBet ?: JSONObject.NULL)
        put("continuousRecoveryEnabledAtBet", continuousRecoveryEnabledAtBet ?: JSONObject.NULL)
        put("timedAutoCashOutEnabledAtBet", timedAutoCashOutEnabledAtBet ?: JSONObject.NULL)
        put("gameId", gameId)
        put("progressionVersionAtBet", progressionVersionAtBet)
    }

    companion object {
        fun fromJson(obj: JSONObject?): PersistedBetSnapshot? {
            if (obj == null) return null
            val sig = obj.optString("roundSignature", "")
            if (sig.isBlank()) return null
            return PersistedBetSnapshot(
                roundSignature = sig,
                stake = obj.optDouble("stake", 0.0),
                targetMultiplier = obj.optDouble("targetMultiplier", 2.0),
                strategyName = obj.optString("strategyName").takeIf { !obj.isNull("strategyName") && it.isNotBlank() },
                placedAtMs = obj.optLong("placedAtMs", 0L),
                balanceBeforeBet = if (obj.isNull("balanceBeforeBet")) null else obj.optDouble("balanceBeforeBet"),
                balanceAfterConfirm = if (obj.isNull("balanceAfterConfirm")) null else obj.optDouble("balanceAfterConfirm"),
                autoCashOutStateAtBet = runCatching {
                    SwitchState.valueOf(obj.optString("autoCashOutStateAtBet", SwitchState.UNREADABLE.name))
                }.getOrDefault(SwitchState.UNREADABLE),
                autoCashOutTargetAtBet = if (obj.isNull("autoCashOutTargetAtBet")) null else obj.optDouble("autoCashOutTargetAtBet"),
                observedCashOutMultiplier = if (obj.isNull("observedCashOutMultiplier")) null else obj.optDouble("observedCashOutMultiplier"),
                observedWinAmount = if (obj.isNull("observedWinAmount")) null else obj.optDouble("observedWinAmount"),
                latestObservedBalance = if (obj.isNull("latestObservedBalance")) null else obj.optDouble("latestObservedBalance"),
                strategyDbId = if (obj.isNull("strategyDbId")) null else obj.optLong("strategyDbId"),
                canonicalStrategyId = obj.optString("canonicalStrategyId").takeIf { !obj.isNull("canonicalStrategyId") && it.isNotBlank() },
                isTapUncertain = obj.optBoolean("isTapUncertain", false),
                roundEpochId = obj.optLong("roundEpochId", 0L),
                awaitingDelayedCrashRead = obj.optBoolean("awaitingDelayedCrashRead", false),
                baseStakeAtBet = if (obj.isNull("baseStakeAtBet")) null else obj.optDouble("baseStakeAtBet"),
                afterLossModeAtBet = obj.optString("afterLossModeAtBet")
                    .takeIf { !obj.isNull("afterLossModeAtBet") && it.isNotBlank() }
                    ?.let { raw -> runCatching { AfterLossMode.valueOf(raw) }.getOrNull() },
                addAmountAtBet = if (obj.isNull("addAmountAtBet")) null else obj.optDouble("addAmountAtBet"),
                stopAfterLossesAtBet = if (obj.isNull("stopAfterLossesAtBet")) null else obj.optInt("stopAfterLossesAtBet"),
                resetAfterWinAtBet = if (obj.isNull("resetAfterWinAtBet")) null else obj.optBoolean("resetAfterWinAtBet"),
                continuousRecoveryEnabledAtBet = if (obj.isNull("continuousRecoveryEnabledAtBet")) null else obj.optBoolean("continuousRecoveryEnabledAtBet"),
                timedAutoCashOutEnabledAtBet = if (obj.isNull("timedAutoCashOutEnabledAtBet")) null else obj.optBoolean("timedAutoCashOutEnabledAtBet"),
                gameId = obj.optString("gameId", ""),
                progressionVersionAtBet = obj.optLong("progressionVersionAtBet", 0L)
            )
        }
    }
}

/**
 * Persisted snapshot of an active betting game session used to automatically recover
 * the previously selected game when the user exits, logs out, or navigates within the same platform.
 *
 * NOTE (Single Source of Truth): [intentionallyStopped], [handAutoBetEnabled], [currentStake],
 * [consecutiveLosses], and [recoveryDeficit] are persisted mirrors for UI/recovery context only —
 * never primary authorities over [BetManagerRepository.getAuthoritativeProgression],
 * `KEY_APP_EXITED`, or `KEY_HAND_AUTO_BET`.
 */
data class GameSessionSnapshot(
    val sessionActive: Boolean = false,
    val intentionallyStopped: Boolean = false,
    val wasAutomationRunning: Boolean = false,
    val handAutoBetEnabled: Boolean = false,
    val platformPackage: String = "",
    val platformHost: String? = null,
    val siteName: String = "",
    val isBrowserPlatform: Boolean = false,
    val gameId: String = "",
    val gameTitle: String = "",
    val fullGameUrl: String? = null,
    val navigationLabel: String? = null,
    val lastCrashMultiplier: Double? = null,
    val lastRoundId: String? = null,
    val bettingMode: BettingMode = BettingMode.USE_STRATEGY_RULES,
    val activeStrategyName: String? = null,
    val baseStake: Double = 20.0,
    val currentStake: Double = 20.0,
    val consecutiveLosses: Int = 0,
    val recoveryDeficit: Double = 0.0,
    val afterLossMode: AfterLossMode = AfterLossMode.DOUBLE,
    val addAmount: Double = 10.0,
    val stopAfterLosses: Int = 0,
    val targetMultiplier: Double = 2.0,
    val autoCashOutEnabled: Boolean = false,
    val autoCashOutTarget: Double = 2.0,
    val activeBet: PersistedBetSnapshot? = null,
    val pendingSettlementBet: PersistedBetSnapshot? = null,
    val pendingSettlementBets: List<PersistedBetSnapshot> = emptyList(),
    val pendingCreatedAtMs: Long = 0L,
    val recoveryState: GameRecoveryState = GameRecoveryState.IDLE,
    val recoveryStatusMessage: String = "",
    val recoveryAttemptCount: Int = 0,
    val urlFailureCount: Int = 0,
    val lastRecoveryAttemptMs: Long = 0L,
    val gameMissingSinceMs: Long = 0L,
    val missingScanCount: Int = 0,
    val lastActiveGameSeenAtMs: Long = 0L,
    val suspectedExitNormX: Float = -1f,
    val suspectedExitNormY: Float = -1f,
    val suspectedExitGameId: String = "",
    val updatedAtMs: Long = 0L
) {
    val hasIdentifiedGameAndPlatform: Boolean
        get() = platformPackage.isNotBlank() && gameTitle.isNotBlank()

    fun toJsonString(): String = JSONObject().apply {
        put("sessionActive", sessionActive)
        put("intentionallyStopped", intentionallyStopped)
        put("wasAutomationRunning", wasAutomationRunning)
        put("handAutoBetEnabled", handAutoBetEnabled)
        put("platformPackage", platformPackage)
        put("platformHost", platformHost ?: JSONObject.NULL)
        put("siteName", siteName)
        put("isBrowserPlatform", isBrowserPlatform)
        put("gameId", gameId)
        put("gameTitle", gameTitle)
        put("fullGameUrl", fullGameUrl ?: JSONObject.NULL)
        put("navigationLabel", navigationLabel ?: JSONObject.NULL)
        put("lastCrashMultiplier", lastCrashMultiplier ?: JSONObject.NULL)
        put("lastRoundId", lastRoundId ?: JSONObject.NULL)
        put("bettingMode", bettingMode.name)
        put("activeStrategyName", activeStrategyName ?: JSONObject.NULL)
        put("baseStake", baseStake)
        put("currentStake", currentStake)
        put("consecutiveLosses", consecutiveLosses)
        put("recoveryDeficit", recoveryDeficit)
        put("afterLossMode", afterLossMode.name)
        put("addAmount", addAmount)
        put("stopAfterLosses", stopAfterLosses)
        put("targetMultiplier", targetMultiplier)
        put("autoCashOutEnabled", autoCashOutEnabled)
        put("autoCashOutTarget", autoCashOutTarget)
        put("activeBet", activeBet?.toJson() ?: JSONObject.NULL)
        put("pendingSettlementBet", pendingSettlementBet?.toJson() ?: JSONObject.NULL)
        put(
            "pendingSettlementBets",
            org.json.JSONArray().apply {
                pendingSettlementBets.forEach { put(it.toJson()) }
            }
        )
        put("pendingCreatedAtMs", pendingCreatedAtMs)
        put("recoveryState", recoveryState.name)
        put("recoveryStatusMessage", recoveryStatusMessage)
        put("recoveryAttemptCount", recoveryAttemptCount)
        put("urlFailureCount", urlFailureCount)
        put("lastRecoveryAttemptMs", lastRecoveryAttemptMs)
        put("gameMissingSinceMs", gameMissingSinceMs)
        put("missingScanCount", missingScanCount)
        put("lastActiveGameSeenAtMs", lastActiveGameSeenAtMs)
        put("suspectedExitNormX", suspectedExitNormX.toDouble())
        put("suspectedExitNormY", suspectedExitNormY.toDouble())
        put("suspectedExitGameId", suspectedExitGameId)
        put("updatedAtMs", updatedAtMs)
    }.toString()

    companion object {
        fun fromJsonString(raw: String?): GameSessionSnapshot? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val obj = JSONObject(raw)
                    val legacyPending = PersistedBetSnapshot.fromJson(obj.optJSONObject("pendingSettlementBet"))
                    val parsedPendingList = obj.optJSONArray("pendingSettlementBets")?.let { arr ->
                        (0 until arr.length()).mapNotNull { idx ->
                            PersistedBetSnapshot.fromJson(arr.optJSONObject(idx))
                        }
                    }.orEmpty().ifEmpty { listOfNotNull(legacyPending) }
                    GameSessionSnapshot(
                    sessionActive = obj.optBoolean("sessionActive", false),
                    intentionallyStopped = obj.optBoolean("intentionallyStopped", false),
                    wasAutomationRunning = obj.optBoolean("wasAutomationRunning", false),
                    handAutoBetEnabled = obj.optBoolean("handAutoBetEnabled", false),
                    platformPackage = obj.optString("platformPackage", ""),
                    platformHost = obj.optString("platformHost").takeIf { !obj.isNull("platformHost") && it.isNotBlank() },
                    siteName = obj.optString("siteName", ""),
                    isBrowserPlatform = obj.optBoolean("isBrowserPlatform", false),
                    gameId = obj.optString("gameId", ""),
                    gameTitle = obj.optString("gameTitle", ""),
                    fullGameUrl = obj.optString("fullGameUrl").takeIf { !obj.isNull("fullGameUrl") && it.isNotBlank() },
                    navigationLabel = obj.optString("navigationLabel").takeIf { !obj.isNull("navigationLabel") && it.isNotBlank() },
                    lastCrashMultiplier = if (obj.isNull("lastCrashMultiplier")) null else obj.optDouble("lastCrashMultiplier"),
                    lastRoundId = obj.optString("lastRoundId").takeIf { !obj.isNull("lastRoundId") && it.isNotBlank() },
                    bettingMode = runCatching {
                        BettingMode.valueOf(obj.optString("bettingMode", BettingMode.USE_STRATEGY_RULES.name))
                    }.getOrDefault(BettingMode.USE_STRATEGY_RULES),
                    activeStrategyName = obj.optString("activeStrategyName").takeIf { !obj.isNull("activeStrategyName") && it.isNotBlank() },
                    baseStake = obj.optDouble("baseStake", 20.0),
                    currentStake = obj.optDouble("currentStake", 20.0),
                    consecutiveLosses = obj.optInt("consecutiveLosses", 0),
                    recoveryDeficit = obj.optDouble("recoveryDeficit", 0.0),
                    afterLossMode = runCatching {
                        AfterLossMode.valueOf(obj.optString("afterLossMode", AfterLossMode.DOUBLE.name))
                    }.getOrDefault(AfterLossMode.DOUBLE),
                    addAmount = obj.optDouble("addAmount", 10.0),
                    stopAfterLosses = obj.optInt("stopAfterLosses", 0),
                    targetMultiplier = obj.optDouble("targetMultiplier", 2.0),
                    autoCashOutEnabled = obj.optBoolean("autoCashOutEnabled", false),
                    autoCashOutTarget = obj.optDouble("autoCashOutTarget", 2.0),
                    activeBet = PersistedBetSnapshot.fromJson(obj.optJSONObject("activeBet")),
                    pendingSettlementBet = legacyPending ?: parsedPendingList.firstOrNull(),
                    pendingSettlementBets = parsedPendingList,
                    pendingCreatedAtMs = obj.optLong("pendingCreatedAtMs", 0L),
                    recoveryState = runCatching {
                        GameRecoveryState.valueOf(obj.optString("recoveryState", GameRecoveryState.IDLE.name))
                    }.getOrDefault(GameRecoveryState.IDLE),
                    recoveryStatusMessage = obj.optString("recoveryStatusMessage", ""),
                    recoveryAttemptCount = obj.optInt("recoveryAttemptCount", 0),
                    urlFailureCount = obj.optInt("urlFailureCount", 0),
                    lastRecoveryAttemptMs = obj.optLong("lastRecoveryAttemptMs", 0L),
                    gameMissingSinceMs = obj.optLong("gameMissingSinceMs", 0L),
                    missingScanCount = obj.optInt("missingScanCount", 0),
                    lastActiveGameSeenAtMs = obj.optLong("lastActiveGameSeenAtMs", 0L),
                    suspectedExitNormX = obj.optDouble("suspectedExitNormX", -1.0).toFloat(),
                    suspectedExitNormY = obj.optDouble("suspectedExitNormY", -1.0).toFloat(),
                    suspectedExitGameId = obj.optString("suspectedExitGameId", ""),
                    updatedAtMs = obj.optLong("updatedAtMs", 0L)
                )
            }.getOrNull()
        }
    }
}
