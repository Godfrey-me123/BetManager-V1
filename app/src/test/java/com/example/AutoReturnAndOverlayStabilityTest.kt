package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutomationEngine
import com.example.data.engine.GameSessionRecoveryManager
import com.example.data.engine.RecoveryActionPlan
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.GameRecoveryState
import com.example.data.model.GameSessionSnapshot
import com.example.data.model.StrategyConfig
import com.example.service.ActiveTabState
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.FloatingHandsOverlayManager
import com.example.service.GamePhase
import com.example.service.OverlayInfo
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenEarnerAccessibilityService
import com.example.service.ScreenEarnerAccessibilityService.Companion.LaunchTargetKind
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoReturnAndOverlayStabilityTest {

    private class FakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        var packageName: String = "com.betpawa.app"
        var gameName: String = "Aviator"
        var detectedGameId: String? = "aviator"
        var siteUrl: String = "betPawa"
        var fullUrl: String? = null
        var platformHost: String? = "betpawa.co.tz"
        var platformScreenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE
        var gameWindowVisible: Boolean = true
        var phase: GamePhase = GamePhase.BETTING_OPEN
        var balance: Double? = 5000.0
        var activeTab: ActiveTabState = ActiveTabState.AUTO
        var acoState: SwitchState = SwitchState.ON
        var acoTarget: Double? = 2.00

        fun buildMap(timestampMs: Long): ScreenMap {
            if (!gameWindowVisible) {
                return ScreenMap(
                    timestampMs = timestampMs,
                    packageName = packageName,
                    gameName = "OtherScreen",
                    detectedGameId = null,
                    siteUrl = siteUrl,
                    fullUrl = fullUrl,
                    platformHost = platformHost,
                    platformScreenType = platformScreenType,
                    phase = GamePhase.UNKNOWN,
                    viewportBounds = RectBounds(0, 0, 1080, 1920)
                )
            }
            return ScreenMap(
                timestampMs = timestampMs,
                packageName = packageName,
                gameName = gameName,
                detectedGameId = detectedGameId,
                siteUrl = siteUrl,
                fullUrl = fullUrl,
                platformHost = platformHost,
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                balance = balance,
                phase = phase,
                stakeField = UiTarget("stake_1", RectBounds(100, 1400, 300, 1470), text = "100.00", isEditable = true),
                betButton = UiTarget("bet_1", RectBounds(600, 1400, 950, 1500), text = "BET", isClickable = true),
                autoTabButton = UiTarget("auto_1", RectBounds(360, 1300, 560, 1360), text = "Auto", isClickable = true),
                activeTab = activeTab,
                autoCashOutState = acoState,
                autoCashOutTarget = acoTarget,
                autoCashOutSwitchTarget = if (activeTab == ActiveTabState.AUTO) {
                    UiTarget(
                        nodeId = "aco_switch_1",
                        bounds = RectBounds(100, 1520, 220, 1580),
                        text = "Auto Cash Out",
                        isCheckable = true,
                        isChecked = acoState == SwitchState.ON,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutTargetField = if (activeTab == ActiveTabState.AUTO) {
                    UiTarget(
                        nodeId = "aco_target_1",
                        bounds = RectBounds(250, 1520, 420, 1580),
                        text = acoTarget?.let { String.format(java.util.Locale.US, "%.2f", it) }.orEmpty(),
                        isEditable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutStateSource = "A11Y",
                autoCashOutTargetSource = "A11Y",
                autoCashOutConfidence = 0.95f,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = buildMap(1_000L)
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap(1_000L)
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget? = null
        override fun performFocus(nodeId: String): Boolean = true
        override fun hasImeWindow(): Boolean = false
        override fun performNodeClick(nodeId: String): Boolean = true
        override fun performSetText(nodeId: String, text: String): Boolean = true
        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
        override fun performGlobalBack(): Boolean = true
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: FakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = FakePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        engineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        engine = AutomationEngine(repository, scope = engineScope)
        engine.attachAccessibility(driver, scheduler)
    }

    @After
    fun tearDown() {
        scheduler.stopHeartbeat()
        engine.stop("test cleanup")
        runBlocking {
            engineScope.coroutineContext[Job]?.cancelAndJoin()
        }
        AlarmAudioController.stopAlarm(context)
        database.close()
    }

    // 1. Two-color BM circle flicker suppression + immediate real state changes
    @Test
    fun bubbleColorStabilizer_suppressesBriefTransientAcoMisses_butShowsRealStatesImmediately() {
        val stabilizer = FloatingHandsOverlayManager.Companion.BubbleColorStabilizer(
            transientDropHoldMs = 1_200L,
            transientDropConsecutiveFrames = 2
        )
        val ready = OverlayInfo(
            serviceConnected = true,
            isRunning = true,
            recoveryState = GameRecoveryState.SESSION_ACTIVE,
            gameAutoCashOutEnabled = true,
            gameAutoCashOutState = SwitchState.ON,
            gameAutoCashOutStatus = AutoCashOutConfigStatus.READY
        )
        val transientMiss = ready.copy(
            gameAutoCashOutState = SwitchState.UNREADABLE,
            gameAutoCashOutStatus = AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE
        )

        // Initial READY -> green immediately
        assertEquals(FloatingHandsOverlayManager.BUBBLE_COLOR_READY, stabilizer.resolve(ready, 1_000L))
        // Single transient OCR miss -> holds green (no flicker!)
        assertEquals(FloatingHandsOverlayManager.BUBBLE_COLOR_READY, stabilizer.resolve(transientMiss, 1_400L))
        // Back to READY -> stays green and clears pending timer
        assertEquals(FloatingHandsOverlayManager.BUBBLE_COLOR_READY, stabilizer.resolve(ready, 1_800L))
        // Two misses within <1200ms -> still holds green
        assertEquals(FloatingHandsOverlayManager.BUBBLE_COLOR_READY, stabilizer.resolve(transientMiss, 2_000L))
        assertEquals(FloatingHandsOverlayManager.BUBBLE_COLOR_READY, stabilizer.resolve(transientMiss, 2_500L))
        // Sustained miss >= 1200ms -> drops to amber
        assertEquals(FloatingHandsOverlayManager.BUBBLE_COLOR_WAITING, stabilizer.resolve(transientMiss, 3_300L))
        // Recovers to READY -> green immediately
        assertEquals(FloatingHandsOverlayManager.BUBBLE_COLOR_READY, stabilizer.resolve(ready, 3_600L))

        // Real alarm, stopped, recovery, and hard ACO OFF/mismatch must transition immediately (0ms delay)
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_ALERT,
            stabilizer.resolve(ready.copy(isAlarmActive = true), 3_700L)
        )
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_READY,
            stabilizer.resolve(ready, 3_800L)
        )
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_WAITING,
            stabilizer.resolve(ready.copy(isRunning = false), 3_900L)
        )
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_READY,
            stabilizer.resolve(ready, 4_000L)
        )
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_WAITING,
            stabilizer.resolve(ready.copy(recoveryState = GameRecoveryState.GAME_MISSING), 4_100L)
        )
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_READY,
            stabilizer.resolve(ready, 4_200L)
        )
        assertEquals(
            FloatingHandsOverlayManager.BUBBLE_COLOR_WAITING,
            stabilizer.resolve(
                ready.copy(
                    gameAutoCashOutState = SwitchState.OFF,
                    gameAutoCashOutStatus = AutoCashOutConfigStatus.VERIFY_MISMATCH
                ),
                4_300L
            )
        )
    }

    // 2. Native app auto-return + retry after failed attempt (no wedge in REOPENING_GAME)
    @Test
    fun nativeAppAutoReturn_revertsToRetryableAfterFailedAttempt_andSucceedsOnRetry() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 100.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        var attempt = 0
        val launched = mutableListOf<Pair<String, String?>>()
        engine.appLauncher = { pkg, url ->
            attempt++
            launched += pkg to url
            attempt >= 2 // First launch fails, second succeeds
        }

        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))

        // Exit native app to launcher
        platform.gameWindowVisible = false
        platform.packageName = "com.sec.android.app.launcher"
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        engine.handleScreenEvent(platform.buildMap(2_500L))
        val exitMap = platform.buildMap(4_000L)
        engine.handleScreenEvent(exitMap)
        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)

        // Attempt 1 fails -> MUST revert cleanly back to GAME_MISSING (retryable), never wedge in REOPENING_GAME
        assertFalse(engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 4_100L))
        assertEquals(GameRecoveryState.GAME_MISSING, engine.state.value.recoveryState)
        assertEquals(1, launched.size)
        assertEquals("com.betpawa.app", launched[0].first)
        assertNull(launched[0].second)

        // Attempt 2 inside backoff (<1000ms) is throttled
        assertFalse(engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 4_500L))
        assertEquals(1, launched.size)

        // Attempt 2 after backoff succeeds -> transitions to VERIFYING_GAME
        assertTrue(engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 5_200L))
        assertEquals(GameRecoveryState.VERIFYING_GAME, engine.state.value.recoveryState)
        assertEquals(2, launched.size)
    }

    // 3. Browser auto-return fallback order + urlFailureCount escalation to package-only launch
    @Test
    fun browserAutoReturn_usesExplicitUrlFallback_andEscalatesAfterRepeatedFailures() {
        val browserCandidates = ScreenEarnerAccessibilityService.buildLaunchCandidates(
            targetPkg = "com.android.chrome",
            url = "https://www.sportybet.com/ke/games/aviator"
        )
        assertEquals(
            listOf(
                LaunchTargetKind.BROWSER_TARGETED_URL,
                LaunchTargetKind.BROWSER_DEFAULT_URL,
                LaunchTargetKind.APP_PACKAGE
            ),
            browserCandidates.map { it.kind }
        )

        val nativeCandidates = ScreenEarnerAccessibilityService.buildLaunchCandidates(
            targetPkg = "com.betpawa.app",
            url = "https://www.betpawa.co.tz/casino/aviator"
        )
        assertEquals(
            listOf(
                LaunchTargetKind.APP_PACKAGE,
                LaunchTargetKind.BROWSER_TARGETED_URL,
                LaunchTargetKind.BROWSER_DEFAULT_URL
            ),
            nativeCandidates.map { it.kind }
        )

        val manager = GameSessionRecoveryManager()
        val browserSnap = GameSessionSnapshot(
            sessionActive = true,
            platformPackage = "com.android.chrome",
            platformHost = "sportybet.com",
            siteName = "SportyBet",
            isBrowserPlatform = true,
            gameId = "aviator",
            gameTitle = "Aviator",
            fullGameUrl = "https://www.sportybet.com/ke/games/aviator",
            recoveryState = GameRecoveryState.GAME_MISSING,
            gameMissingSinceMs = 1_000L
        )
        val launcherMap = ScreenMap(
            timestampMs = 4_000L,
            packageName = "com.sec.android.app.launcher",
            platformScreenType = PlatformScreenType.UNKNOWN
        )

        // Initially launches browser with game URL
        val plan1 = manager.planReconnectionAction(browserSnap, launcherMap, "com.example.betmanager", 4_000L)
        assertTrue(plan1 is RecoveryActionPlan.LaunchAppOrUrl)
        assertEquals("https://www.sportybet.com/ke/games/aviator", (plan1 as RecoveryActionPlan.LaunchAppOrUrl).fullUrl)

        // After MAX_URL_FAILURES failed URL launches, falls back to package-only launch (no dead URL loop)
        val afterFail1 = manager.recordAttemptOutcome(browserSnap, plan1, dispatched = false, eventTimeMs = 4_000L)
        val afterFail2 = manager.recordAttemptOutcome(afterFail1, plan1, dispatched = false, eventTimeMs = 5_500L)
        assertEquals(GameRecoveryState.GAME_MISSING, afterFail2.recoveryState)
        assertEquals(2, afterFail2.urlFailureCount)

        val planFallback = manager.planReconnectionAction(
            afterFail2.copy(lastRecoveryAttemptMs = 5_500L),
            launcherMap,
            "com.example.betmanager",
            8_000L
        )
        assertTrue(planFallback is RecoveryActionPlan.LaunchAppOrUrl)
        assertNull((planFallback as RecoveryActionPlan.LaunchAppOrUrl).fullUrl)
    }

    // 4. Stale bet-action lock timeout/watchdog release unblocks recovery
    @Test
    fun staleBetActionLock_timesOutAndUnblocksRecovery() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 100.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES
            )
        )
        var launchCount = 0
        engine.appLauncher = { _, _ ->
            launchCount++
            true
        }
        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))

        platform.gameWindowVisible = false
        platform.packageName = "com.sec.android.app.launcher"
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        engine.handleScreenEvent(platform.buildMap(2_500L))
        val exitMap = platform.buildMap(4_000L)
        engine.handleScreenEvent(exitMap)

        // Simulate a wedged bet-action lock from 1_000ms ago (not timed out yet at 5_000ms)
        engine.markBetActionLocksForTest(pending = true, queued = true, sinceMs = 1_000L)
        assertFalse(engine.clearStaleBetActionLocksIfTimedOut(5_000L))
        assertTrue(engine.hasStaleBetActionLockFlag())

        // At 12_000ms (>= 10_000ms watchdog), lock releases and recovery executes cleanly
        assertTrue(engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 12_000L))
        assertFalse(engine.hasStaleBetActionLockFlag())
        assertEquals(1, launchCount)
        assertEquals(GameRecoveryState.VERIFYING_GAME, engine.state.value.recoveryState)
    }

    // 5. Post-return state restore: ACO re-verification triggered without deadlocking, Session resumed emitted
    @Test
    fun postReturnRestore_resetsAcoForReverification_andEmitsSessionResumed() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 100.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        engine.appLauncher = { _, _ -> true }
        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)

        // Depart game
        platform.gameWindowVisible = false
        platform.packageName = "com.sec.android.app.launcher"
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        engine.handleScreenEvent(platform.buildMap(2_500L))
        val exitMap = platform.buildMap(4_000L)
        engine.handleScreenEvent(exitMap)
        assertTrue(engine.attemptGameReconnectionStep(mapOverride = exitMap, nowMs = 4_100L))

        // Return to game -> state restored to SESSION_ACTIVE, status "Session resumed", ACO reset to SCAN_REQUIRED
        platform.gameWindowVisible = true
        platform.packageName = "com.betpawa.app"
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        engine.handleScreenEvent(platform.buildMap(6_000L))

        assertEquals(GameRecoveryState.SESSION_ACTIVE, engine.state.value.recoveryState)
        assertEquals("Session resumed", engine.state.value.recoveryStatusMessage)
        assertEquals(AutoCashOutConfigStatus.SCAN_REQUIRED, engine.state.value.gameAutoCashOutStatus)
        assertEquals(100.0, engine.state.value.currentStake, 0.001)

        // Lobby dead-end falls back to bounded NavigateBack instead of returning None immediately
        val manager = GameSessionRecoveryManager()
        val lobbyMap = ScreenMap(
            timestampMs = 7_000L,
            packageName = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteUrl = "betPawa",
            platformScreenType = PlatformScreenType.GAME_LOBBY
        )
        val missingSnap = GameSessionSnapshot(
            sessionActive = true,
            platformPackage = "com.betpawa.app",
            platformHost = "betpawa.co.tz",
            siteName = "betPawa",
            isBrowserPlatform = false,
            gameId = "aviator",
            gameTitle = "Aviator",
            recoveryState = GameRecoveryState.GAME_MISSING,
            recoveryAttemptCount = 1,
            gameMissingSinceMs = 6_000L
        )
        val lobbyPlan = manager.planReconnectionAction(missingSnap, lobbyMap, "com.example.betmanager", 9_000L)
        assertTrue(lobbyPlan is RecoveryActionPlan.NavigateBack)
    }

    // 6. Changing requested ACO target while READY invalidates stale READY state immediately without game exit/return
    @Test
    fun acoTargetChange_whileReady_invalidatesStaleReadyWithoutGameExit() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 100.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00
            )
        )
        engine.start()
        engine.handleScreenEvent(platform.buildMap(1_000L))
        assertTrue(engine.verifyAndConfigureAutoCashOutNow())
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(2.00, engine.state.value.gameAutoCashOutVerifiedTarget ?: 0.0, 0.001)

        // Update requested target in config without leaving the game (live screen still shows old 2.00x)
        repository.saveConfig(
            StrategyConfig(
                baseStake = 100.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 3.50
            )
        )
        engine.handleScreenEvent(platform.buildMap(2_000L))

        assertTrue(
            "Changing ACO target from 2.00 to 3.50 must invalidate stale READY immediately",
            engine.state.value.gameAutoCashOutStatus != AutoCashOutConfigStatus.READY
        )
        assertNull(engine.state.value.gameAutoCashOutVerifiedTarget)
    }
}
