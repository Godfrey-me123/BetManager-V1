package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.CashOutHandStage
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DetectedCashOutTarget
import com.example.service.DetectedHandTarget
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TimedCashOutMultiRoundTest {

    private class TimedFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "10.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var liveMultiplier: Double? = null
        @Volatile var cashedOutMultiplier: Double? = null
        @Volatile var winBannerAmount: Double? = null
        @Volatile var lastCrashMultiplier: Double? = null
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.50, 1.40, 1.35)
        @Volatile var exposeCashOutButton: Boolean = true
        @Volatile var useOcrNonClickableCashOut: Boolean = false
        @Volatile var dropCashOutScansRemaining: Int = 0
        @Volatile var nowMs: Long = 10_000L

        val betBounds = RectBounds(100, 160, 300, 220)
        val cashOutBounds = RectBounds(500, 160, 700, 220)
        val stakeBounds = RectBounds(100, 100, 300, 150)

        var betClickCount = 0
        var cashOutClickCount = 0
        var cashOutGestureCount = 0

        fun buildMap(timestampMs: Long = currentTimeMs()): ScreenMap {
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
            val hideTemporarily = if (dropCashOutScansRemaining > 0) {
                dropCashOutScansRemaining--
                true
            } else false
            val cashOutBtn = if (betAcceptedByGame && phase == GamePhase.IN_FLIGHT && exposeCashOutButton && !hideTemporarily) {
                if (useOcrNonClickableCashOut) {
                    UiTarget(
                        nodeId = "ocr_cashout_1",
                        bounds = cashOutBounds,
                        text = "CASH OUT",
                        className = "android.view.View",
                        isClickable = false,
                        isEnabled = true,
                        isVisible = true
                    )
                } else {
                    UiTarget(
                        nodeId = "cashout_button_1",
                        bounds = cashOutBounds,
                        text = "CASH OUT",
                        className = "android.widget.Button",
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                }
            } else null

            return ScreenMap(
                timestampMs = timestampMs,
                packageName = "com.android.chrome",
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
                cashedOutMultiplier = cashedOutMultiplier,
                winBannerAmount = winBannerAmount,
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
        override fun hasExternalWindowAt(bounds: RectBounds): Boolean = true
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
                    cashOutClickCount++
                    true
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
                cashOutGestureCount++
            }
            return true
        }

        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = nowMs
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: TimedFakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine
    private val elapsedClock = AtomicLong(1_000L)

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = TimedFakePlatform()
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
        AlarmAudioController.stopAlarm(context)
        database.close()
    }

    private suspend fun configureTimedCashOut(seconds: Double = 0.5) {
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
        database.betManagerDao().getRules().forEach { database.betManagerDao().deleteRule(it) }
        database.betManagerDao().getCustomStrategies().forEach {
            database.betManagerDao().deleteCustomStrategyById(it.id)
        }
        platform.phase = GamePhase.UNKNOWN
        platform.liveMultiplier = null
        platform.lastCrashMultiplier = null
        platform.cashedOutMultiplier = null
        platform.winBannerAmount = null
        platform.currentFieldText = "10.00"
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap())
        scheduler.stopHeartbeat()
        delay(40)
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_500L, predicate: () -> Boolean): Boolean {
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
    fun `timed cashout fires on two consecutive rounds even with stale banner and late crash chip`() = runBlocking {
        configureTimedCashOut(0.5)

        // Round 1 opens -> BET_EVERY_ROUND places Bet 1 immediately
        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 1.40, 1.35)
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue("Bet 1 should be placed", waitUntil { platform.betClickCount == 1 })

        // Round 1 flight: arm timer and expire
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.12)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.35)
        assertEquals(CashOutHandStage.COUNTDOWN_RUNNING, engine.state.value.cashOutHandStage)
        advanceClockAndFeed(600, GamePhase.IN_FLIGHT, 1.95)
        assertTrue("Timed cashout 1 should execute", waitUntil { platform.cashOutClickCount == 1 })

        // Round 1 settles with win banner and crashes, then Round 2 opens with lingering win banner from Round 1
        platform.cashedOutMultiplier = 1.95
        platform.winBannerAmount = 19.50
        platform.betAcceptedByGame = false
        platform.balance = 1009.50
        advanceClockAndFeed(200, GamePhase.CRASHED, 2.40)
        platform.lastCrashMultiplier = 2.40
        platform.ribbonMultipliers = listOf(2.40, 1.50, 1.40)
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)

        // Round 2 opens & triggers Bet 2 while stale win banner is still visible
        assertTrue("Bet 2 should be placed", waitUntil { platform.betClickCount == 2 })

        // Late crash chip arrives right as Bet 2 takes off with live Cash Out button visible
        platform.ribbonMultipliers = listOf(1.80, 2.40, 1.50)
        platform.lastCrashMultiplier = 1.80
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.15)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.42)
        // Transient UNKNOWN scan mid-flight should NOT kill Bet 2's timer
        advanceClockAndFeed(150, GamePhase.UNKNOWN, null)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.78)
        advanceClockAndFeed(450, GamePhase.IN_FLIGHT, 2.05)

        assertTrue(
            "Timed cashout 2 should execute even after stale banner, late crash chip, and UNKNOWN flicker (got ${platform.cashOutClickCount})",
            waitUntil { platform.cashOutClickCount == 2 }
        )
    }

    @Test
    fun `timed cashout retries transient missing button and taps ocr non-clickable cashout`() = runBlocking {
        configureTimedCashOut(0.5)
        platform.useOcrNonClickableCashOut = true

        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 1.40, 1.35)
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue("Bet should be placed", waitUntil { platform.betClickCount == 1 })

        // Arm countdown
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.20)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.45)
        assertEquals(CashOutHandStage.COUNTDOWN_RUNNING, engine.state.value.cashOutHandStage)

        // Hide the Cash Out button for 1 scan so the first expiry check hits retry instead of giving up
        platform.dropCashOutScansRemaining = 1
        advanceClockAndFeed(600, GamePhase.IN_FLIGHT, 1.88)

        assertTrue(
            "OCR non-clickable Cash Out should be tapped via retry (gestures=${platform.cashOutGestureCount})",
            waitUntil { platform.cashOutGestureCount == 1 }
        )
    }

    @Test
    fun `timed cashout cancels without tapping when round genuinely crashes`() = runBlocking {
        configureTimedCashOut(0.5)

        platform.lastCrashMultiplier = 1.50
        platform.ribbonMultipliers = listOf(1.50, 1.40, 1.35)
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue("Bet should be placed", waitUntil { platform.betClickCount == 1 })

        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.15)
        advanceClockAndFeed(200, GamePhase.CRASHED, 1.22)
        platform.betAcceptedByGame = false
        advanceClockAndFeed(700, GamePhase.BETTING_OPEN, null)

        delay(200)
        assertEquals(0, platform.cashOutClickCount)
        assertEquals(0, platform.cashOutGestureCount)
    }
}
