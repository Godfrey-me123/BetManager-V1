package com.example.data.engine

import com.example.data.model.GameRecoveryState
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.LogCategory
import com.example.service.AccessibilityController
import com.example.service.AutoTouchDriver
import com.example.service.GamePhase
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScreenMap
import com.example.service.UiTarget
import java.util.Locale

data class RecoveryEvaluation(
    val updatedSnapshot: GameSessionSnapshot?,
    val recoveryState: GameRecoveryState,
    val statusMessage: String? = null,
    val blockAutoBet: Boolean = false,
    val pauseCrashTracking: Boolean = false,
    val suppressStaleBetClear: Boolean = false,
    val justRecoveredGame: Boolean = false,
    val logMessage: String? = null,
    val logCategory: LogCategory = LogCategory.DETECTION
)

sealed class RecoveryActionPlan {
    data object None : RecoveryActionPlan()
    data class LaunchAppOrUrl(
        val packageName: String,
        val fullUrl: String?,
        val reason: String
    ) : RecoveryActionPlan()
    data class TapTarget(
        val target: UiTarget,
        val description: String
    ) : RecoveryActionPlan()
    data class NavigateBack(
        val reason: String
    ) : RecoveryActionPlan()
}

/**
 * Coordinates automatic recovery of the previously selected game when an active betting
 * session loses the game screen while remaining inside the same betting platform.
 *
 * Reuses AutoTouchDriver / AccessibilityController / GameAdapterRegistry and never
 * duplicates betting execution, Martingale progression, or strategy evaluation.
 */
class GameSessionRecoveryManager {

    companion object {
        const val CONFIRM_MISSING_MS = 2_000L
        const val MAX_CONFIRM_MISSING_MS = 1_200L
        const val LOADING_GRACE_MS = 2_000L
        const val RETRY_COOLDOWN_MS = 1_000L
        const val MAX_URL_FAILURES = 2

        fun cooldownMsForAttempt(attemptCount: Int, isHardError: Boolean): Long {
            if (attemptCount <= 0) return 0L
            return if (isHardError) {
                if (attemptCount == 1) 1_000L else 1_500L
            } else {
                if (attemptCount <= 2) 1_000L else 1_500L
            }
        }

        fun isProviderHost(host: String?): Boolean {
            if (host.isNullOrBlank()) return false
            val h = host.lowercase(Locale.US)
            return listOf("spribe", "smartsoft", "pragmatic", "evolution", "bgaming", "endorphina", "launch.", "cdn.", "assets.", "static.").any { h.contains(it) }
        }

        private val KNOWN_BRANDS = listOf(
            "betpawa",
            "sportybet",
            "betway",
            "1xbet",
            "22bet",
            "melbet",
            "paripesa",
            "premierbet",
            "mozzartbet",
            "sokabet",
            "wasafibet",
            "pmbet",
            "meridianbet",
            "bangbet",
            "odibets",
            "betika",
            "gsb"
        )

        private val CONFLICTING_GAME_NAMES = listOf(
            "aviator",
            "jetx",
            "spaceman",
            "plinko",
            "mines",
            "penalty",
            "balloon",
            "rocket",
            "zeppelin"
        )

        private val EXTERNAL_PAGE_HINTS = listOf(
            "google search",
            "search or type web address",
            "new tab",
            "youtube",
            "wikipedia",
            "discover",
            "bookmarks"
        )

        private val LOADING_ONLY_HINTS = listOf(
            "loading",
            "please wait",
            "connecting",
            "reconnecting"
        )

        private val HARD_ERROR_HINTS = listOf(
            "no internet",
            "offline",
            "connection lost",
            "network error",
            "timed out",
            "maintenance",
            "unavailable",
            "something went wrong",
            "502",
            "503",
            "504",
            "err_internet",
            "err_name_not_resolved",
            "not found",
            "404"
        )
    }

    suspend fun evaluate(
        saved: GameSessionSnapshot?,
        map: ScreenMap,
        isRunning: Boolean,
        driver: AutoTouchDriver?,
        eventTimeMs: Long
    ): RecoveryEvaluation {
        if (saved == null || !saved.sessionActive || saved.intentionallyStopped || !isRunning) {
            return RecoveryEvaluation(
                updatedSnapshot = saved,
                recoveryState = GameRecoveryState.IDLE
            )
        }

        if (!saved.hasIdentifiedGameAndPlatform) {
            return RecoveryEvaluation(
                updatedSnapshot = saved,
                recoveryState = GameRecoveryState.IDLE
            )
        }

        if (map.packageName.isBlank()) {
            val cooldownElapsed = saved.lastRecoveryAttemptMs <= 0L ||
                (eventTimeMs - saved.lastRecoveryAttemptMs) >= cooldownMsForAttempt(saved.recoveryAttemptCount, false)
            val nextState = if ((saved.recoveryState == GameRecoveryState.REOPENING_GAME ||
                    saved.recoveryState == GameRecoveryState.VERIFYING_GAME) && cooldownElapsed
            ) {
                GameRecoveryState.GAME_MISSING
            } else {
                saved.recoveryState
            }
            val updated = if (nextState != saved.recoveryState) {
                saved.copy(
                    recoveryState = nextState,
                    recoveryStatusMessage = "Game surface unavailable — retrying ${saved.gameTitle}",
                    updatedAtMs = eventTimeMs
                )
            } else saved
            return RecoveryEvaluation(
                updatedSnapshot = updated,
                recoveryState = nextState,
                statusMessage = if (nextState != saved.recoveryState) updated.recoveryStatusMessage else null,
                blockAutoBet = true,
                pauseCrashTracking = true,
                suppressStaleBetClear = true
            )
        }

        val exitedToLauncher = AccessibilityController.isLauncherPackage(map.packageName)
        val samePlatform = !exitedToLauncher && isSameBettingPlatform(saved, map)
        if (!samePlatform) {
            val missingSince = if (saved.gameMissingSinceMs > 0L) saved.gameMissingSinceMs else eventTimeMs
            val scans = saved.missingScanCount + 1
            val missingElapsedMs = (eventTimeMs - missingSince).coerceAtLeast(0L)

            // Do not classify a single uncertain scan as a confirmed exit:
            if (saved.recoveryState == GameRecoveryState.SESSION_ACTIVE &&
                (scans < 2 || missingElapsedMs < MAX_CONFIRM_MISSING_MS)
            ) {
                val pendingConfirmSnap = saved.copy(
                    gameMissingSinceMs = missingSince,
                    missingScanCount = scans,
                    updatedAtMs = eventTimeMs
                )
                return RecoveryEvaluation(
                    updatedSnapshot = pendingConfirmSnap,
                    recoveryState = GameRecoveryState.SESSION_ACTIVE,
                    statusMessage = null,
                    blockAutoBet = true,
                    pauseCrashTracking = true,
                    suppressStaleBetClear = true,
                    logMessage = null
                )
            }

            val leftMsg = "Left game screen - ${saved.gameTitle}"
            val preserveAttemptState = saved.recoveryState.isInRecoveryFlow
            val urlLaunchDidNotRestore = saved.isBrowserPlatform &&
                saved.recoveryState == GameRecoveryState.VERIFYING_GAME &&
                saved.lastRecoveryAttemptMs > 0L &&
                (eventTimeMs - saved.lastRecoveryAttemptMs) >= cooldownMsForAttempt(saved.recoveryAttemptCount, false)
            val nextUrlFailures = when {
                !preserveAttemptState -> 0
                urlLaunchDidNotRestore -> saved.urlFailureCount + 1
                else -> saved.urlFailureCount
            }
            val updated = saved.copy(
                recoveryState = GameRecoveryState.GAME_MISSING,
                recoveryStatusMessage = leftMsg,
                recoveryAttemptCount = if (preserveAttemptState) saved.recoveryAttemptCount else 0,
                urlFailureCount = nextUrlFailures,
                lastRecoveryAttemptMs = if (preserveAttemptState) saved.lastRecoveryAttemptMs else 0L,
                gameMissingSinceMs = missingSince,
                missingScanCount = scans,
                updatedAtMs = eventTimeMs
            )
            return RecoveryEvaluation(
                updatedSnapshot = updated,
                recoveryState = GameRecoveryState.GAME_MISSING,
                statusMessage = leftMsg,
                blockAutoBet = true,
                pauseCrashTracking = true,
                suppressStaleBetClear = true,
                logMessage = if (saved.recoveryState != GameRecoveryState.GAME_MISSING || saved.recoveryStatusMessage != leftMsg) {
                    "Left game screen (${if (exitedToLauncher) "launcher" else map.packageName})"
                } else null
            )
        }

        val wrongGameActive = isWrongGameActive(saved, map)
        val gameActiveAndMatches = map.gameWindowFound && !wrongGameActive

        if (gameActiveAndMatches) {
            val wasAway = saved.recoveryState != GameRecoveryState.SESSION_ACTIVE &&
                saved.recoveryState != GameRecoveryState.IDLE
            val verifiedUrl = map.fullUrl?.takeIf { isValidGameUrlForSession(it, saved) } ?: saved.fullGameUrl
            val isProviderHost = map.platformHost != null && listOf("spribe", "smartsoft", "pragmatic", "evolution", "bgaming", "endorphina", "launch.", "cdn.", "assets.", "static.").any { map.platformHost.lowercase(Locale.US).contains(it) }
            val effectivePlatformHost = if (isProviderHost) saved.platformHost else (map.platformHost ?: saved.platformHost)
            val restored = saved.copy(
                platformHost = effectivePlatformHost,
                fullGameUrl = verifiedUrl,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                recoveryStatusMessage = if (wasAway) "Session resumed" else "",
                recoveryAttemptCount = 0,
                urlFailureCount = 0,
                lastRecoveryAttemptMs = 0L,
                gameMissingSinceMs = 0L,
                missingScanCount = 0,
                suspectedExitNormX = -1f,
                suspectedExitNormY = -1f,
                suspectedExitGameId = "",
                lastActiveGameSeenAtMs = eventTimeMs,
                updatedAtMs = eventTimeMs
            )
            return RecoveryEvaluation(
                updatedSnapshot = restored,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                statusMessage = if (wasAway) "Session resumed" else null,
                blockAutoBet = wasAway && map.phase != GamePhase.BETTING_OPEN,
                pauseCrashTracking = false,
                suppressStaleBetClear = false,
                justRecoveredGame = wasAway,
                logMessage = if (wasAway) "Returned to game: ${saved.gameTitle} on ${saved.siteName}" else null,
                logCategory = LogCategory.DETECTION
            )
        }

        // Same platform is in foreground, but selected game is missing -> confirm transient/ambiguous frames before declaring GAME_MISSING
        val screenType = classifyEffectiveScreen(map, wrongGameActive)
        val missingSince = if (saved.gameMissingSinceMs > 0L) {
            saved.gameMissingSinceMs
        } else {
            eventTimeMs
        }
        val scans = saved.missingScanCount + 1
        val missingElapsedMs = (eventTimeMs - missingSince).coerceAtLeast(0L)
        val explicitNonGameUrl = !map.fullUrl.isNullOrBlank() && !isValidGameUrlForSession(map.fullUrl, saved)
        val definitiveNonGame = wrongGameActive ||
            map.platformScreenType in setOf(
                PlatformScreenType.LOGIN_SCREEN,
                PlatformScreenType.GAME_LOBBY,
                PlatformScreenType.PLATFORM_HOME,
                PlatformScreenType.LOADING_OR_ERROR
            ) ||
            screenType in setOf(
                PlatformScreenType.LOGIN_SCREEN,
                PlatformScreenType.GAME_LOBBY,
                PlatformScreenType.PLATFORM_HOME,
                PlatformScreenType.LOADING_OR_ERROR
            ) ||
            explicitNonGameUrl

        if (!definitiveNonGame &&
            saved.recoveryState == GameRecoveryState.SESSION_ACTIVE &&
            (scans < 2 || missingElapsedMs < CONFIRM_MISSING_MS)
        ) {
            val pendingConfirmSnap = saved.copy(
                gameMissingSinceMs = missingSince,
                missingScanCount = scans,
                updatedAtMs = eventTimeMs
            )
            return RecoveryEvaluation(
                updatedSnapshot = pendingConfirmSnap,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                statusMessage = null,
                blockAutoBet = true,
                pauseCrashTracking = false,
                suppressStaleBetClear = true,
                logMessage = null
            )
        }

        val statusMsg = when {
            screenType == PlatformScreenType.LOGIN_SCREEN -> "Waiting for login"
            else -> "Left game screen - ${saved.gameTitle}"
        }
        val preserveAttemptState = saved.recoveryState.isInRecoveryFlow
        val effectiveAttemptCount = if (preserveAttemptState) saved.recoveryAttemptCount else 0
        val missingSnapshot = saved.copy(
            recoveryState = GameRecoveryState.GAME_MISSING,
            recoveryStatusMessage = statusMsg,
            recoveryAttemptCount = effectiveAttemptCount,
            urlFailureCount = if (preserveAttemptState) saved.urlFailureCount else 0,
            lastRecoveryAttemptMs = if (preserveAttemptState) saved.lastRecoveryAttemptMs else 0L,
            gameMissingSinceMs = missingSince,
            missingScanCount = scans,
            updatedAtMs = eventTimeMs
        )
        return RecoveryEvaluation(
            updatedSnapshot = missingSnapshot,
            recoveryState = GameRecoveryState.GAME_MISSING,
            statusMessage = statusMsg,
            blockAutoBet = true,
            pauseCrashTracking = true,
            suppressStaleBetClear = true,
            logMessage = if (saved.recoveryState != GameRecoveryState.GAME_MISSING) {
                "Left game screen (${screenType.name}) on ${saved.siteName}"
            } else {
                null
            }
        )
    }

    fun planReconnectionAction(
        saved: GameSessionSnapshot,
        map: ScreenMap,
        ownAppPackageName: String?,
        eventTimeMs: Long
    ): RecoveryActionPlan {
        if (!saved.sessionActive || saved.intentionallyStopped || !saved.hasIdentifiedGameAndPlatform) {
            return RecoveryActionPlan.None
        }

        val isOwnApp = !ownAppPackageName.isNullOrBlank() &&
            map.packageName.equals(ownAppPackageName, ignoreCase = true)
        if (isOwnApp) {
            // Do not hijack the user while they are inside BetManager UI
            return RecoveryActionPlan.None
        }

        val wrongGameActive = isWrongGameActive(saved, map)
        val exitedToLauncher = AccessibilityController.isLauncherPackage(map.packageName)
        val samePlatform = !exitedToLauncher && isSameBettingPlatform(saved, map)
        if (map.gameWindowFound && !wrongGameActive && samePlatform) {
            return RecoveryActionPlan.None
        }

        val screenType = classifyEffectiveScreen(map, wrongGameActive)
        if (samePlatform && screenType == PlatformScreenType.LOGIN_SCREEN) {
            return RecoveryActionPlan.None
        }
        if (samePlatform && map.hasImeWindow && screenType == PlatformScreenType.PLATFORM_HOME &&
            findMatchingGameTarget(saved, map.clickableTargets, map) == null &&
            saved.recoveryAttemptCount == 0
        ) {
            // Allow dismissing stray IME via Back on subsequent scans or relaunching
            return RecoveryActionPlan.NavigateBack(
                reason = "Dismissing keyboard to return to ${saved.gameTitle}"
            )
        }

        val isHardError = isHardErrorScreen(map)
        val missingElapsedMs = if (saved.gameMissingSinceMs > 0L) {
            (eventTimeMs - saved.gameMissingSinceMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val isLoadingOnly = samePlatform &&
            screenType == PlatformScreenType.LOADING_OR_ERROR &&
            !isHardError &&
            missingElapsedMs < LOADING_GRACE_MS
        if (isLoadingOnly) {
            return RecoveryActionPlan.None
        }

        val cooldownMs = cooldownMsForAttempt(saved.recoveryAttemptCount, isHardError)
        if (saved.lastRecoveryAttemptMs > 0L && (eventTimeMs - saved.lastRecoveryAttemptMs) < cooldownMs) {
            return RecoveryActionPlan.None
        }

        if (!samePlatform) {
            val useBrowserUrl = saved.isBrowserPlatform &&
                saved.urlFailureCount < MAX_URL_FAILURES &&
                saved.fullGameUrl?.let { isValidGameUrlForSession(it, saved) } == true
            val urlForLaunch = if (useBrowserUrl) saved.fullGameUrl else null
            return if (saved.platformPackage.isNotBlank()) {
                RecoveryActionPlan.LaunchAppOrUrl(
                    packageName = saved.platformPackage,
                    fullUrl = urlForLaunch,
                    reason = when {
                        saved.isBrowserPlatform && urlForLaunch == null && saved.urlFailureCount >= MAX_URL_FAILURES ->
                            "URL reload failed ${saved.urlFailureCount}x — reopening browser ${saved.gameTitle}"
                        exitedToLauncher -> "Returned to launcher — reopening ${saved.gameTitle}"
                        else -> "Left platform (${map.packageName}) — reopening ${saved.gameTitle}"
                    }
                )
            } else {
                RecoveryActionPlan.None
            }
        }

        // Same betting platform in foreground
        val allowLobbyNavTap = saved.recoveryAttemptCount < 4 || saved.recoveryAttemptCount % 2 == 1

        // Leave any wrong game first via Back/lobby before attempting to tap a game card
        if (wrongGameActive) {
            if (allowLobbyNavTap) {
                findLobbyNavigationTarget(map.clickableTargets, map)?.let { lobbyTarget ->
                    return RecoveryActionPlan.TapTarget(
                        target = lobbyTarget,
                        description = "Leaving wrong game (${map.gameName}) via lobby (${lobbyTarget.primaryText()})"
                    )
                }
            }
            return RecoveryActionPlan.NavigateBack(
                reason = "Wrong game (${map.gameName}) active — navigating back toward ${saved.gameTitle}"
            )
        }

        // Step 1: Exact matching game target
        findMatchingGameTarget(saved, map.clickableTargets, map)?.let { gameTarget ->
            return RecoveryActionPlan.TapTarget(
                target = gameTarget,
                description = "Selecting ${saved.gameTitle} (${gameTarget.primaryText().ifBlank { "game card" }})"
            )
        }

        if (screenType == PlatformScreenType.OTHER_PLATFORM_PAGE) {
            if (allowLobbyNavTap) {
                findLobbyNavigationTarget(map.clickableTargets, map)?.let { lobbyTarget ->
                    return RecoveryActionPlan.TapTarget(
                        target = lobbyTarget,
                        description = "Returning to lobby (${lobbyTarget.primaryText()})"
                    )
                }
            }
            if (saved.recoveryAttemptCount % 2 == 1 || saved.platformPackage.isBlank()) {
                return RecoveryActionPlan.NavigateBack(
                    reason = "Off game page — navigating back toward ${saved.gameTitle}"
                )
            }
        }

        val urlForLaunch = saved.fullGameUrl?.takeIf {
            saved.isBrowserPlatform &&
                saved.urlFailureCount < MAX_URL_FAILURES &&
                isValidGameUrlForSession(it, saved)
        }
        if (screenType == PlatformScreenType.GAME_LOBBY && urlForLaunch != null) {
            return RecoveryActionPlan.LaunchAppOrUrl(
                packageName = saved.platformPackage,
                fullUrl = urlForLaunch,
                reason = "Reloading ${saved.gameTitle} URL from lobby"
            )
        }

        // Step 2: Platform home or lobby category navigation (Casino / Crash Games / Games — never Home)
        if (screenType == PlatformScreenType.PLATFORM_HOME ||
            (screenType == PlatformScreenType.GAME_LOBBY && allowLobbyNavTap)
        ) {
            findLobbyNavigationTarget(map.clickableTargets, map)?.let { navTarget ->
                return RecoveryActionPlan.TapTarget(
                    target = navTarget,
                    description = "Navigating lobby (${navTarget.primaryText()})"
                )
            }
        }

        if (urlForLaunch != null) {
            return RecoveryActionPlan.LaunchAppOrUrl(
                packageName = saved.platformPackage,
                fullUrl = urlForLaunch,
                reason = "Reloading ${saved.gameTitle} URL"
            )
        }

        // Scene coordinate fallback only on the very first attempt if explicit targets/nav/URL are unavailable
        if (saved.recoveryAttemptCount <= 1 &&
            map.viewportBounds != null &&
            saved.suspectedExitNormX >= 0f &&
            saved.suspectedExitNormY >= 0f &&
            screenType != PlatformScreenType.LOADING_OR_ERROR
        ) {
            val vp = map.viewportBounds
            val cx = (vp.left + (saved.suspectedExitNormX * vp.width)).toInt()
            val cy = (vp.top + (saved.suspectedExitNormY * vp.height)).toInt()
            val fallbackCoordTarget = UiTarget(
                nodeId = "fallback_game_card_coordinate",
                bounds = RectBounds(cx - 160, cy - 70, cx + 160, cy + 70),
                text = saved.gameTitle,
                isClickable = true,
                isVisible = true
            )
            return RecoveryActionPlan.TapTarget(
                target = fallbackCoordTarget,
                description = "Selecting ${saved.gameTitle} via scene coordinate fallback"
            )
        }

        // Loop cleanly without attempt ceilings: Back precedes package relaunch when card/lobby/URL aren't available
        if (saved.recoveryAttemptCount == 0 || saved.recoveryAttemptCount % 2 == 1) {
            return RecoveryActionPlan.NavigateBack(
                reason = "Game card not visible — navigating back toward ${saved.gameTitle}"
            )
        }
        return if (saved.platformPackage.isNotBlank()) {
            val retryUrl = saved.fullGameUrl?.takeIf {
                saved.isBrowserPlatform &&
                    saved.urlFailureCount < MAX_URL_FAILURES &&
                    isValidGameUrlForSession(it, saved)
            }
            RecoveryActionPlan.LaunchAppOrUrl(
                packageName = saved.platformPackage,
                fullUrl = retryUrl,
                reason = "Looping reopen for ${saved.gameTitle}"
            )
        } else {
            RecoveryActionPlan.NavigateBack(
                reason = "Game card not visible — retrying back toward ${saved.gameTitle}"
            )
        }
    }

    fun isRecoveryExhausted(saved: GameSessionSnapshot, map: ScreenMap): Boolean = false

    fun recordAttemptOutcome(
        saved: GameSessionSnapshot,
        plan: RecoveryActionPlan,
        dispatched: Boolean,
        eventTimeMs: Long
    ): GameSessionSnapshot {
        val failedUrlLaunch = !dispatched && plan is RecoveryActionPlan.LaunchAppOrUrl && !plan.fullUrl.isNullOrBlank()
        val nextUrlFailures = if (failedUrlLaunch) saved.urlFailureCount + 1 else saved.urlFailureCount
        return if (dispatched) {
            saved.copy(
                recoveryState = GameRecoveryState.VERIFYING_GAME,
                recoveryStatusMessage = "Verifying returned game - ${saved.gameTitle}",
                urlFailureCount = nextUrlFailures,
                updatedAtMs = eventTimeMs
            )
        } else {
            val status = when {
                failedUrlLaunch && nextUrlFailures >= MAX_URL_FAILURES ->
                    "Game URL reopen failed — switching to fallback for ${saved.gameTitle}"
                else -> "Reopen attempt failed — retrying ${saved.gameTitle}"
            }
            saved.copy(
                recoveryState = GameRecoveryState.GAME_MISSING,
                recoveryStatusMessage = status,
                urlFailureCount = nextUrlFailures,
                updatedAtMs = eventTimeMs
            )
        }
    }

    fun isSameBettingPlatform(saved: GameSessionSnapshot, map: ScreenMap): Boolean {
        if (!saved.platformPackage.equals(map.packageName, ignoreCase = true)) {
            return false
        }
        if (!saved.isBrowserPlatform) {
            val currentHost = map.platformHost?.lowercase(Locale.US)
            val savedBrand = extractBrand(saved.platformHost, saved.siteName)
            if (currentHost != null && savedBrand != null) {
                val currentBrand = extractBrand(currentHost, map.siteUrl)
                if (currentBrand != null && currentBrand != savedBrand) return false
            }
            return true
        }

        val savedBrand = extractBrand(saved.platformHost, saved.siteName)
        val savedHost = saved.platformHost?.lowercase(Locale.US)?.removePrefix("www.")
        val currentHost = map.platformHost?.lowercase(Locale.US)?.removePrefix("www.")

        if (currentHost != null) {
            if (savedHost != null && hostsMatch(savedHost, currentHost)) return true
            if (isProviderHost(currentHost)) return true
            val currentBrand = extractBrand(currentHost, map.siteUrl)
            if (savedBrand != null && currentBrand != null) {
                return savedBrand == currentBrand
            }
            if (map.gameWindowFound && !isWrongGameActive(saved, map)) {
                return true
            }
            // Different explicit website host (e.g. google.com, youtube.com, sportybet.com) -> left platform
            val isExplicitExternalHost = EXTERNAL_PAGE_HINTS.any { currentHost.contains(it) } ||
                (KNOWN_BRANDS.any { currentHost.contains(it) } && savedBrand != null && !currentHost.contains(savedBrand))
            if (isExplicitExternalHost) {
                return false
            }
            if (savedBrand == null || currentHost.contains(savedBrand)) {
                return true
            }
            return false
        }

        // No explicit URL/host extracted from scan: verify against visible screen signals without blindly assuming
        val combinedTexts = map.visibleTexts.joinToString(" ").lowercase(Locale.US)
        if (combinedTexts.isNotBlank()) {
            if (EXTERNAL_PAGE_HINTS.any { combinedTexts.contains(it) } &&
                (savedBrand == null || !combinedTexts.contains(savedBrand))
            ) {
                return false
            }
            if (savedBrand != null && combinedTexts.contains(savedBrand)) {
                return true
            }
            val otherBrand = KNOWN_BRANDS.firstOrNull { it != savedBrand && combinedTexts.contains(it) }
            if (otherBrand != null && !map.gameWindowFound) {
                return false
            }
        }

        if (map.gameWindowFound && !isWrongGameActive(saved, map)) {
            return true
        }

        return true
    }

    fun isWrongGameActive(saved: GameSessionSnapshot, map: ScreenMap): Boolean {
        val savedId = saved.gameId.trim().lowercase(Locale.US)
        val savedTitle = saved.gameTitle.trim().lowercase(Locale.US)
        val detectedId = map.detectedGameId?.trim()?.lowercase(Locale.US)
        val detectedTitle = map.gameName.trim().lowercase(Locale.US)
        val urlLower = map.fullUrl?.lowercase(Locale.US).orEmpty()

        val explicitDifferentGameId = savedId.isNotBlank() &&
            savedId != "unknown" &&
            !detectedId.isNullOrBlank() &&
            detectedId != "unknown" &&
            detectedId != savedId
        if (!map.gameWindowFound) {
            return map.platformScreenType == PlatformScreenType.GAME_ACTIVE && explicitDifferentGameId
        }

        if (savedId.isNotBlank() && savedId != "unknown") {
            if (explicitDifferentGameId) {
                return true
            }
            for (known in CONFLICTING_GAME_NAMES) {
                if (known != savedId && !savedTitle.contains(known) && urlLower.contains(known)) {
                    return true
                }
            }
        }

        if (savedTitle.isNotBlank() &&
            savedTitle != "crash game" &&
            detectedTitle.isNotBlank() &&
            detectedTitle != "crash game" &&
            !detectedTitle.equals(savedTitle, ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    private fun isSafeRecoveryTarget(target: UiTarget, map: ScreenMap?, saved: GameSessionSnapshot? = null): Boolean {
        if (!target.isVisible || !target.isEnabled || target.bounds.isEmpty || target.isEditable) return false
        val viewLower = target.viewId.lowercase(Locale.US)
        if (viewLower.contains("url_bar") || viewLower.contains("omnibox") || viewLower.contains("address")) {
            return false
        }
        if (AccessibilityController.isExitControlCandidate(target, map?.viewportBounds)) {
            return false
        }
        if (map != null) {
            if (map.exitControlTargets.any { it.bounds.overlaps(target.bounds) }) {
                return false
            }
            val targetLabel = "${target.primaryText()} ${target.viewId}".trim().lowercase(Locale.US)
            val isTargetGameCard = saved != null && (
                (saved.gameTitle.isNotBlank() && targetLabel.contains(saved.gameTitle.lowercase(Locale.US))) ||
                    (saved.gameId.isNotBlank() && saved.gameId != "unknown" && targetLabel.contains(saved.gameId.lowercase(Locale.US)))
                )
            if (!isTargetGameCard && saved != null && saved.suspectedExitNormX >= 0f && saved.suspectedExitGameId.isNotBlank() &&
                saved.suspectedExitGameId.equals(saved.gameId, ignoreCase = true) && map.viewportBounds != null
            ) {
                val vp = map.viewportBounds
                val cx = target.bounds.centerX
                val cy = target.bounds.centerY
                val normX = (cx - vp.left).toFloat() / vp.width.coerceAtLeast(1)
                val normY = (cy - vp.top).toFloat() / vp.height.coerceAtLeast(1)
                if (kotlin.math.abs(normX - saved.suspectedExitNormX) < 0.08f &&
                    kotlin.math.abs(normY - saved.suspectedExitNormY) < 0.08f
                ) {
                    return false
                }
            }
        }
        return true
    }

    fun findMatchingGameTarget(
        saved: GameSessionSnapshot,
        targets: List<UiTarget>,
        map: ScreenMap? = null
    ): UiTarget? {
        val combinedPool = if (map != null && map.clickableTargets.isNotEmpty() && map.clickableTargets !== targets) {
            (targets + map.clickableTargets).distinctBy { "${it.nodeId}|${it.bounds.left},${it.bounds.top},${it.bounds.right},${it.bounds.bottom}" }
        } else {
            targets
        }
        if (combinedPool.isEmpty()) return null
        val targetTitle = saved.gameTitle.trim().lowercase(Locale.US).ifBlank {
            saved.gameId.trim().lowercase(Locale.US).takeIf { it != "unknown" }.orEmpty()
        }
        val targetId = saved.gameId.trim().lowercase(Locale.US).takeIf { it != "unknown" } ?: targetTitle
        if (targetTitle.isBlank()) return null

        val wordRegex = Regex("\\b${Regex.escape(targetTitle)}\\b", RegexOption.IGNORE_CASE)
        val disqualifiedSuffixRegex = Regex("\\b${Regex.escape(targetTitle)}\\s*(?:2|3|ii|iii|pro|vip|deluxe|plus)\\b", RegexOption.IGNORE_CASE)
        val excludedPeers = CONFLICTING_GAME_NAMES.filter { it != targetId && !targetTitle.contains(it) }

        val eligible = combinedPool.filter { t ->
            if (!isSafeRecoveryTarget(t, map, saved)) return@filter false
            val label = t.primaryText().trim()
            val lower = label.lowercase(Locale.US)
            if (lower.isBlank() && t.viewId.isBlank()) return@filter false
            if (excludedPeers.any { lower.contains(it) }) return@filter false
            if (disqualifiedSuffixRegex.containsMatchIn(lower)) return@filter false
            true
        }

        // Priority 1: Exact label or exact line match (e.g. "Aviator" or "Aviator\nSpribe")
        val exactMatch = eligible.firstOrNull { t ->
            val lines = t.primaryText().split('\n').map { it.trim().lowercase(Locale.US) }
            t.primaryText().trim().equals(targetTitle, ignoreCase = true) ||
                lines.any { it == targetTitle }
        }
        if (exactMatch != null) return exactMatch

        // Priority 2: Exact word-boundary match (e.g. "Play Aviator" / viewId "game_aviator")
        // Do not fall back to loose substring matching so similarly named games are never clicked.
        return eligible.firstOrNull { t ->
            val combined = "${t.text} ${t.contentDescription} ${t.viewId}"
            wordRegex.containsMatchIn(combined)
        }
    }

    private fun findLobbyNavigationTarget(targets: List<UiTarget>, map: ScreenMap? = null): UiTarget? {
        val navKeywords = listOf("casino", "crash games", "crash", "games", "lobby")
        val eligible = targets.filter { t -> isSafeRecoveryTarget(t, map) }
        for (keyword in navKeywords) {
            val exact = eligible.firstOrNull { it.primaryText().trim().equals(keyword, ignoreCase = true) }
            if (exact != null) return exact
        }
        return eligible.firstOrNull { t ->
            val txt = t.primaryText().trim().lowercase(Locale.US)
            txt.length <= 24 && navKeywords.any { kw -> txt.contains(kw) }
        }
    }

    private fun classifyEffectiveScreen(map: ScreenMap, wrongGameActive: Boolean): PlatformScreenType {
        if (wrongGameActive) return PlatformScreenType.OTHER_PLATFORM_PAGE
        if (map.platformScreenType != PlatformScreenType.UNKNOWN) return map.platformScreenType
        val joined = map.visibleTexts.joinToString(" ").lowercase(Locale.US)
        return when {
            joined.contains("login") || joined.contains("log in") || joined.contains("sign in") || joined.contains("password") ->
                PlatformScreenType.LOGIN_SCREEN
            isHardErrorScreen(map) || LOADING_ONLY_HINTS.any { joined.contains(it) } ->
                PlatformScreenType.LOADING_OR_ERROR
            joined.contains("casino") || joined.contains("crash") || joined.contains("games") ->
                PlatformScreenType.GAME_LOBBY
            joined.contains("home") || joined.contains("sports") || joined.contains("deposit") ->
                PlatformScreenType.PLATFORM_HOME
            else -> PlatformScreenType.OTHER_PLATFORM_PAGE
        }
    }

    private fun isHardErrorScreen(map: ScreenMap): Boolean {
        val joined = map.visibleTexts.joinToString(" ").lowercase(Locale.US)
        return HARD_ERROR_HINTS.any { joined.contains(it) }
    }

    private fun isValidGameUrlForSession(url: String, saved: GameSessionSnapshot): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val lower = trimmed.lowercase(Locale.US)
        if (lower.contains("/login") || lower.contains("/signin") || lower.contains("/auth")) return false
        val host = lower.substringAfter("://").substringBefore('/').removePrefix("www.")
        val savedHost = saved.platformHost?.lowercase(Locale.US)?.removePrefix("www.")
        if (savedHost != null && !hostsMatch(savedHost, host)) return false
        val gameToken = saved.gameId.takeIf { it.isNotBlank() && it != "unknown" }
            ?: saved.gameTitle.trim().lowercase(Locale.US)
        return gameToken.isBlank() || lower.contains(gameToken) || lower.contains("casino") || lower.contains("crash")
    }

    private fun hostsMatch(a: String, b: String): Boolean {
        val cleanA = a.lowercase(Locale.US).removePrefix("www.")
        val cleanB = b.lowercase(Locale.US).removePrefix("www.")
        if (cleanA == cleanB) return true
        val brandA = KNOWN_BRANDS.firstOrNull { cleanA.contains(it) }
        val brandB = KNOWN_BRANDS.firstOrNull { cleanB.contains(it) }
        return brandA != null && brandB != null && brandA == brandB
    }

    private fun extractBrand(host: String?, siteName: String?): String? {
        val h = host?.lowercase(Locale.US).orEmpty()
        val s = siteName?.lowercase(Locale.US).orEmpty()
        return KNOWN_BRANDS.firstOrNull { h.contains(it) || s.contains(it) }
    }
}
