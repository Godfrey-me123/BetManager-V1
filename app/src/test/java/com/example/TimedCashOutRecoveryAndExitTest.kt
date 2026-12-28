package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.CashOutHandStage
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.CustomPatternStrategy
import com.example.data.model.StrategyConfig
import com.example.data.model.StrategyGroup
import com.example.data.model.StrategyMode
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DetectedCashOutTarget
import com.example.service.DetectedHandTarget
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenEarnerAccessibilityService
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TimedCashOutRecoveryAndExitTest {

    private class RecoveryFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "10.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var liveMultiplier: Double? = null
        @Volatile var lastCrashMultiplier: Double? = null
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.50, 1.40, 1.35)
        @Volatile var gameWindowFound: Boolean = true
        @Volatile var packageName: String = "com.android.chrome"
        @Volatile var platformScreenType: PlatformScreenType = PlatformScreenType.GAME_ACTIVE
        @Volatile var rejectCashOutClicks: Boolean = false
        @Volatile var nowMs: Long = 10_000L

        val betBounds = RectBounds(100, 160, 300, 220)
        val cashOutBounds = RectBounds(500, 160, 700, 220)
        val stakeBounds = RectBounds(100, 100, 300, 150)

        var betClickCount = 0
        var cashOutClickAttempts = 0
        var cashOutClickSuccesses = 0
        var cashOutGestureAttempts = 0

        fun buildMap(timestampMs: Long = currentTimeMs()): ScreenMap {
            if (!gameWindowFound) {
                return ScreenMap(
                    timestampMs = timestampMs,
                    packageName = packageName,
                    gameName = "Other",
                    siteUrl = "",
                    fullUrl = "",
                    platformHost = "",
                    detectedGameId = null,
                    platformScreenType = platformScreenType,
                    phase = GamePhase.UNKNOWN,
                    viewportBounds = RectBounds(0, 0, 1080, 1920)
                )
            }
            val stakeField = UiTarget(
                nodeId = "stake_field_1",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true
            )
            val betBtn = if (!betAcceptedByGame && phase == GamePhase.BETTING_OPEN) {
                UiTarget(
                    nodeId = "bet_button_1",
                    bounds = betBounds,
                    text = "BET",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val cancelBtn = if (betAcceptedByGame && phase == GamePhase.BETTING_OPEN) {
                UiTarget(
                    nodeId = "cancel_button_1",
                    bounds = betBounds,
                    text = "CANCEL",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val cashOutBtn = if (betAcceptedByGame && phase == GamePhase.IN_FLIGHT) {
                UiTarget(
                    nodeId = "cashout_button_1",
                    bounds = cashOutBounds,
                    text = "CASH OUT",
                    className = "android.widget.Button",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null

            return ScreenMap(
                timestampMs = timestampMs,
                packageName = packageName,
                gameName = "Aviator",
                siteUrl = "BetPawa",
                fullUrl = "https://www.betpawa.co.tz/aviator",
                platformHost = "betpawa.co.tz",
                detectedGameId = "aviator",
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                balance = balance,
                phase = phase,
                liveMultiplier = liveMultiplier,
                lastCrashMultiplier = lastCrashMultiplier,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                cashOutButton = cashOutBtn,
                autoCashOutState = SwitchState.OFF,
                autoCashOutTarget = null,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap()
        override fun detectBetTargetAt(handBounds: RectBounds): DetectedHandTarget? = null
        override fun detectCashOutTargetAt(handBounds: RectBounds): DetectedCashOutTarget? = null
        override fun hasExternalWindowAt(bounds: RectBounds): Boolean = gameWindowFound
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget = UiTarget(
            nodeId = "stake_field_1",
            bounds = stakeBounds,
            text = currentFieldText,
            isEditable = true,
            isEnabled = true,
            isVisible = true,
            isFocused = true
        )
        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            return when (nodeId) {
                "bet_button_1" -> {
                    betClickCount++
                    val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                    betAcceptedByGame = true
                    balance = balance?.let { it - staked }
                    true
                }
                "cashout_button_1" -> {
                    cashOutClickAttempts++
                    if (rejectCashOutClicks) {
                        false
                    } else {
                        cashOutClickSuccesses++
                        true
                    }
                }
                else -> false
            }
        }

        override fun performFocus(nodeId: String): Boolean = nodeId == "stake_field_1"
        override fun performSetText(nodeId: String, text: String): Boolean {
            if (nodeId != "stake_field_1") return false
            currentFieldText = text
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            if (cashOutBounds.containsPoint(x, y)) {
                cashOutGestureAttempts++
                return !rejectCashOutClicks
            }
            return true
        }

        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = nowMs
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: RecoveryFakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine
    private val elapsedClock = AtomicLong(1_000L)

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        ScreenEarnerAccessibilityService.onAppLaunched(context)
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = RecoveryFakePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        elapsedClock.set(1_000L)
        engine = AutomationEngine(
            repository = repository,
            scope = engineScope,
            elapsedRealtimeProvider = { elapsedClock.get() }
        )
        engine.attachExitAlarmContext(context)
    }

    @After
    fun tearDown() {
        scheduler.stopHeartbeat()
        engine.stop("test cleanup")
        runBlocking {
            engineScope.coroutineContext[Job]?.cancelAndJoin()
        }
        ScreenEarnerAccessibilityService.onAppLaunched(context)
        AlarmAudioController.stopAlarm(context)
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        database.close()
    }

    private suspend fun configureTimedCashOut(seconds: Double) {
        repository.saveConfig(
            StrategyConfig(
                bettingMode = BettingMode.BET_EVERY_ROUND,
                baseStake = 10.0,
                cashOutTarget = 2.0,
                gameAutoCashOutEnabled = false,
                timedAutoCashOutEnabled = true,
                timedAutoCashOutSeconds = seconds
            )
        )
        repository.setGameExitAlarmEnabled(true)
        database.betManagerDao().getRules().forEach { database.betManagerDao().deleteRule(it) }
        database.betManagerDao().getCustomStrategies().forEach {
            database.betManagerDao().deleteCustomStrategyById(it.id)
        }
        platform.phase = GamePhase.UNKNOWN
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = null
        platform.currentFieldText = "10.00"
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap())
        scheduler.stopHeartbeat()
        delay(40)
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            delay(25)
        }
        return predicate()
    }

    private suspend fun advanceClockAndFeed(stepMs: Long, phase: GamePhase, mult: Double? = null) {
        elapsedClock.addAndGet(stepMs)
        platform.nowMs += stepMs
        platform.phase = phase
        platform.liveMultiplier = mult
        engine.handleScreenEvent(platform.buildMap())
    }

    @Test
    fun `mid-countdown recovery enters retry pending and fires immediately when returning past deadline`() = runBlocking {
        configureTimedCashOut(1.0)

        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 1.40, 1.35)
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue("Bet should be placed", waitUntil { platform.betClickCount == 1 })

        // Arm 1.0s countdown during IN_FLIGHT
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.12)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.35)
        assertEquals(CashOutHandStage.COUNTDOWN_RUNNING, engine.state.value.cashOutHandStage)

        // Lose game window mid-countdown (simulates transient game switch/recovery)
        platform.gameWindowFound = false
        platform.packageName = "com.android.chrome"
        platform.platformScreenType = PlatformScreenType.LOADING_OR_ERROR
        advanceClockAndFeed(300, GamePhase.UNKNOWN, null)
        assertEquals(CashOutHandStage.RETRY_PENDING, engine.state.value.cashOutHandStage)

        // Advance past original 1.0s deadline while still missing -> must NOT click while missing
        advanceClockAndFeed(900, GamePhase.UNKNOWN, null)
        delay(100)
        assertEquals(0, platform.cashOutClickAttempts)

        // Game returns IN_FLIGHT past original deadline -> should fire immediately without waiting another 1.0s
        platform.gameWindowFound = true
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        val returnedAt = System.currentTimeMillis()
        advanceClockAndFeed(100, GamePhase.IN_FLIGHT, 1.85)
        assertTrue(
            "Timed cashout should fire immediately after recovery past deadline",
            waitUntil(timeoutMs = 500L) { platform.cashOutClickSuccesses == 1 }
        )
        val elapsedAfterReturn = System.currentTimeMillis() - returnedAt
        assertTrue("Should not restart full 1.0s delay (took ${elapsedAfterReturn}ms)", elapsedAfterReturn < 600L)
    }

    @Test
    fun `mid-countdown recovery returning before deadline resumes only remaining time`() = runBlocking {
        configureTimedCashOut(1.5)

        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 1.40, 1.35)
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue("Bet should be placed", waitUntil { platform.betClickCount == 1 })

        // Arm 1.5s countdown during IN_FLIGHT
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.12)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.30)
        assertEquals(CashOutHandStage.COUNTDOWN_RUNNING, engine.state.value.cashOutHandStage)

        // Briefly lose game window for 500ms, then return with ~500ms already consumed out of 1.5s
        platform.gameWindowFound = false
        platform.platformScreenType = PlatformScreenType.LOADING_OR_ERROR
        advanceClockAndFeed(500, GamePhase.UNKNOWN, null)
        assertEquals(CashOutHandStage.RETRY_PENDING, engine.state.value.cashOutHandStage)

        platform.gameWindowFound = true
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        advanceClockAndFeed(500, GamePhase.IN_FLIGHT, 1.55)
        assertEquals(CashOutHandStage.COUNTDOWN_RUNNING, engine.state.value.cashOutHandStage)

        // Advance the fake elapsedRealtime clock gradually to mirror SystemClock.elapsedRealtime()
        val returnAt = System.currentTimeMillis()
        var fired = false
        for (step in 1..20) {
            delay(50)
            elapsedClock.addAndGet(50)
            platform.nowMs += 50
            if (platform.cashOutClickSuccesses == 1) {
                fired = true
                break
            }
        }
        val waitedMs = System.currentTimeMillis() - returnAt
        assertTrue(
            "Timed cashout should fire around remaining time (~300-500ms), not restart full 1.5s delay (waited=${waitedMs}ms, attempts=${platform.cashOutClickAttempts}, stage=${engine.state.value.cashOutHandStage}, status=${engine.state.value.statusLine})",
            fired
        )
        assertTrue("Should complete faster than restarting full 1.5s delay (waited ${waitedMs}ms)", waitedMs < 1_200L)
    }

    @Test
    fun `rejected cashout clicks retry and stop cleanly after max bounded failures`() = runBlocking {
        configureTimedCashOut(0.5)
        platform.rejectCashOutClicks = true

        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 1.40, 1.35)
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue("Bet should be placed", waitUntil { platform.betClickCount == 1 })

        // Arm countdown and pass expiry
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.12)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.35)
        advanceClockAndFeed(600, GamePhase.IN_FLIGHT, 1.80)

        // First 5 attempts fire via initial + 4 quick retries (120ms apart)
        val gotFive = waitUntil(timeoutMs = 2_000L) { platform.cashOutClickAttempts >= 5 }
        val logDump = if (!gotFive) {
            val logs = database.betManagerDao().observeLogs().firstOrNull() ?: emptyList()
            logs.take(15).joinToString(" | ") { "${it.category}:${it.message}:${it.details}" }
        } else ""
        assertTrue(
            "Should retry rejected clicks (attempts=${platform.cashOutClickAttempts}, gestures=${platform.cashOutGestureAttempts}, stage=${engine.state.value.cashOutHandStage}, status=${engine.state.value.statusLine}, hand=${engine.state.value.cashOutHandStatusText}, logs=[$logDump])",
            gotFive
        )

        // Feed fresh IN_FLIGHT scans so RETRY_PENDING drives the remaining bounded attempts up to 8
        for (i in 1..6) {
            advanceClockAndFeed(150, GamePhase.IN_FLIGHT, 1.85 + i * 0.05)
            delay(80)
        }

        val cappedAttempts = platform.cashOutClickAttempts
        assertEquals(
            "Should stop retrying exactly at MAX_TIMED_CASHOUT_TOTAL_CLICK_FAILURES (8) (stage=${engine.state.value.cashOutHandStage}, hand=${engine.state.value.cashOutHandStatusText})",
            8,
            cappedAttempts
        )
        assertEquals(CashOutHandStage.ROUND_ENDED_OR_CANCELLED, engine.state.value.cashOutHandStage)

        // Additional scans must NOT trigger any further clicks
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 2.50)
        delay(120)
        assertEquals(8, platform.cashOutClickAttempts)
    }

    @Test
    fun `stopForExit persists exited state blocks schedules and alarms and ignores non-launch resume`() = runBlocking {
        configureTimedCashOut(1.0)
        val cal = java.util.Calendar.getInstance()
        val nowTimeStr = String.format("%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
        repository.saveCustomStrategy(
            CustomPatternStrategy(
                name = "Time Alert",
                isEnabled = true,
                strategyGroup = StrategyGroup.TIME_INTERVAL,
                strategyMode = StrategyMode.STRATEGY_B_BIG_INTERVALS,
                specificAlertTimesCsv = nowTimeStr,
                notificationEnabled = true,
                useAlarmStyle = true
            )
        )

        // Establish active game session first
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        delay(40)

        // Intentionally exit app
        engine.stopForExit()
        assertTrue("repository.isAppExited() must persist true", repository.isAppExited())
        assertFalse("engine must not be running after exit", engine.state.value.isRunning)

        // Non-explicit resume (e.g. AccessibilityService reconnect) must NOT clear exited state
        engine.resumeAfterLaunch(clearExitedFlag = false)
        assertTrue("Exited flag must remain true on non-launch resume", repository.isAppExited())

        // Background schedule tick must be blocked while exited
        engine.tickTimeSchedules(System.currentTimeMillis())
        assertFalse("Alarm must not activate from schedule tick after exit", engine.state.value.isAlarmActive)

        // Leaving game window / seeing home launcher after exit must NOT ring game-exit alarm
        platform.gameWindowFound = false
        platform.packageName = "com.android.launcher3"
        platform.platformScreenType = PlatformScreenType.UNKNOWN
        for (i in 1..4) {
            advanceClockAndFeed(1_000, GamePhase.UNKNOWN, null)
            delay(30)
        }
        assertFalse("Game-exit alarm must stay silent after intentional exit", engine.state.value.isAlarmActive)

        // Explicit app launch clears the exited flag
        engine.resumeAfterLaunch(clearExitedFlag = true)
        assertFalse("Explicit launch must clear exited flag", repository.isAppExited())
    }
}
