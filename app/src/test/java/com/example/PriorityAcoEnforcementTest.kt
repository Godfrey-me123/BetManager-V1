package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutomationEngine
import com.example.data.engine.CashOutHandStage
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.GameRecoveryState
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PriorityAcoEnforcementTest {

    private class AcoPriorityFakePlatform : DriverPlatform {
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
        @Volatile var autoCashOutState: SwitchState = SwitchState.OFF
        @Volatile var autoCashOutTarget: Double? = 1.50
        @Volatile var autoCashOutTargetText: String = "1.50"
        @Volatile var controlsVisible: Boolean = true
        @Volatile var lowConfidenceOcr: Boolean = false
        @Volatile var stateSource: String = "ACCESSIBILITY"
        @Volatile var targetSource: String = "ACCESSIBILITY"
        @Volatile var nowMs: Long = 10_000L
        @Volatile var viewportBounds: RectBounds = RectBounds(0, 0, 1080, 1920)
        @Volatile var switchBounds: RectBounds = RectBounds(320, 100, 420, 150)
        @Volatile var targetBounds: RectBounds = RectBounds(430, 100, 560, 150)

        val stakeBounds = RectBounds(100, 100, 300, 150)
        val betBounds = RectBounds(100, 160, 300, 220)
        val cashOutBounds = RectBounds(500, 160, 700, 220)

        val betClickCount = AtomicInteger(0)
        val stakeEditCount = AtomicInteger(0)
        val switchTapCount = AtomicInteger(0)
        val targetSetTextCount = AtomicInteger(0)
        val cashOutClickCount = AtomicInteger(0)
        val scanCount = AtomicInteger(0)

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
                    viewportBounds = viewportBounds
                )
            }
            val stakeField = UiTarget(
                nodeId = "stake_field_1",
                viewId = "stake_input",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true
            )
            val betBtn = if (!betAcceptedByGame && phase == GamePhase.BETTING_OPEN) {
                UiTarget(
                    nodeId = "bet_button_1",
                    viewId = "bet_btn",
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
                    viewId = "cancel_btn",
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
            val switchNode = if (controlsVisible) {
                UiTarget(
                    nodeId = "auto_switch_1",
                    viewId = "auto_cashout_switch",
                    bounds = switchBounds,
                    text = "Auto Cash Out",
                    isCheckable = true,
                    isChecked = when (autoCashOutState) {
                        SwitchState.ON -> true
                        SwitchState.OFF -> false
                        SwitchState.UNREADABLE -> null
                    },
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val targetNode = if (controlsVisible) {
                UiTarget(
                    nodeId = "auto_target_1",
                    viewId = "auto_cashout_target",
                    bounds = targetBounds,
                    text = autoCashOutTargetText,
                    isEditable = true,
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
                autoCashOutSwitchTarget = switchNode,
                autoCashOutTargetField = targetNode,
                autoCashOutState = if (controlsVisible) autoCashOutState else SwitchState.UNREADABLE,
                autoCashOutTarget = if (controlsVisible) autoCashOutTarget else null,
                autoCashOutStateSource = if (controlsVisible) stateSource else "NONE",
                autoCashOutTargetSource = if (controlsVisible) targetSource else "NONE",
                lowConfidenceAutoCashOut = lowConfidenceOcr,
                usingHandIndex = 1,
                viewportBounds = viewportBounds
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap {
            scanCount.incrementAndGet()
            nowMs += 20L
            return buildMap()
        }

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

        override fun performFocus(nodeId: String): Boolean = true

        override fun performNodeClick(nodeId: String): Boolean {
            return when (nodeId) {
                "bet_button_1" -> {
                    betClickCount.incrementAndGet()
                    val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                    betAcceptedByGame = true
                    balance = balance?.let { it - staked }
                    true
                }
                "auto_switch_1" -> {
                    switchTapCount.incrementAndGet()
                    autoCashOutState = if (autoCashOutState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                    true
                }
                "auto_target_1" -> true
                "cashout_button_1" -> {
                    cashOutClickCount.incrementAndGet()
                    true
                }
                else -> false
            }
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            return when (nodeId) {
                "stake_field_1" -> {
                    stakeEditCount.incrementAndGet()
                    currentFieldText = text
                    true
                }
                "auto_target_1" -> {
                    targetSetTextCount.incrementAndGet()
                    autoCashOutTargetText = text
                    autoCashOutTarget = text.replace("x", "", ignoreCase = true).replace(',', '.').trim().toDoubleOrNull()
                    true
                }
                else -> false
            }
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            if (controlsVisible && switchBounds.containsPoint(x, y)) {
                switchTapCount.incrementAndGet()
                autoCashOutState = if (autoCashOutState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                return true
            }
            if (cashOutBounds.containsPoint(x, y)) {
                cashOutClickCount.incrementAndGet()
                return true
            }
            return true
        }

        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = nowMs
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: AcoPriorityFakePlatform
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
        platform = AcoPriorityFakePlatform()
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

    @Volatile private var testOwnsCashOutMutex = false

    @After
    fun tearDown() {
        if (testOwnsCashOutMutex) {
            engine.unlockCashOutMutexForTest()
            testOwnsCashOutMutex = false
        }
        engine.setAcoConfigRunningForTest(false)
        engine.markBetActionLocksForTest(pending = false, queued = false, sinceMs = 0L)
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

    private suspend fun waitUntil(timeoutMs: Long = 3_500L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            delay(25L)
        }
        return predicate()
    }

    private suspend fun configureWithGameAco(
        target: Double = 2.00,
        startEngine: Boolean = true
    ) {
        repository.saveConfig(
            StrategyConfig(
                bettingMode = BettingMode.BET_EVERY_ROUND,
                baseStake = 10.0,
                cashOutTarget = target,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = target,
                timedAutoCashOutEnabled = false
            )
        )
        database.betManagerDao().getRules().forEach { database.betManagerDao().deleteRule(it) }
        engine.attachAccessibility(driver, scheduler)
        if (startEngine) {
            engine.start()
        }
        scheduler.stopHeartbeat()
    }

    private suspend fun configureWithTimedCashOut(seconds: Double) {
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
        platform.phase = GamePhase.UNKNOWN
        platform.currentFieldText = "10.00"
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap())
        scheduler.stopHeartbeat()
        delay(40L)
    }

    private suspend fun advanceClockAndFeed(stepMs: Long, phase: GamePhase, mult: Double? = null) {
        elapsedClock.addAndGet(stepMs)
        platform.nowMs += stepMs
        platform.phase = phase
        platform.liveMultiplier = mult
        engine.handleScreenEvent(platform.buildMap())
    }

    // 1. ACO setup when recovery is active
    @Test
    fun scenario01_acoSetupRunsWhenRecoveryIsActive() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        // Establish an active game session first so leaving triggers recovery flow
        platform.gameWindowFound = true
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"
        engine.handleScreenEvent(platform.buildMap())
        assertTrue(waitUntil { engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY })

        // Enter recovery via missing game window
        platform.gameWindowFound = false
        platform.platformScreenType = PlatformScreenType.GAME_LOBBY
        engine.handleScreenEvent(platform.buildMap())
        assertTrue(
            "Expected active recovery state, got ${engine.state.value.recoveryState}",
            engine.state.value.recoveryState.isInRecoveryFlow || engine.state.value.recoveryState != GameRecoveryState.IDLE
        )

        // Return to game UI with ACO OFF and wrong target -> ACO must still configure immediately!
        platform.gameWindowFound = true
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"
        engine.handleScreenEvent(platform.buildMap())

        assertTrue(
            "ACO must become READY even while recovery transitions",
            waitUntil {
                engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                    platform.autoCashOutState == SwitchState.ON &&
                    platform.autoCashOutTarget == 2.00
            }
        )
    }

    // 2. ACO setup while a bet action is pending -> blocks new bets/pre-edits while unverified, completes once released
    @Test
    fun scenario02_acoWaitsSafelyWhileBetPendingThenCompletes() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"
        platform.currentFieldText = "5.00"

        engine.markBetActionLocksForTest(pending = true, queued = false, sinceMs = System.currentTimeMillis())
        engine.handleScreenEvent(platform.buildMap())
        delay(200L)

        // While bet lock is held, ACO must NOT cancel or stomp the active bet, and new bets/edits remain paused
        assertEquals(0, platform.betClickCount.get())
        assertEquals(0, platform.stakeEditCount.get())
        assertTrue("ACO priority should stay requested while unverified", engine.isAcoPriorityRequested())

        // Release pending bet lock -> ACO should complete and verify READY
        engine.markBetActionLocksForTest(pending = false, queued = false, sinceMs = 0L)
        assertTrue(
            "ACO should finish setup once bet lock clears",
            waitUntil {
                engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                    platform.autoCashOutState == SwitchState.ON &&
                    platform.autoCashOutTarget == 2.00
            }
        )
    }

    // 3. ACO setup while a bet action is running -> does not cancel active bet, enforces once free
    @Test
    fun scenario03_acoDoesNotCancelRunningBetAndEnforcesOnceFree() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"

        engine.markBetActionLocksForTest(pending = false, queued = true, sinceMs = System.currentTimeMillis())
        engine.handleScreenEvent(platform.buildMap())
        delay(200L)
        assertEquals("Should not tap switch while queued/running bet owns screen", 0, platform.switchTapCount.get())

        engine.markBetActionLocksForTest(pending = false, queued = false, sinceMs = 0L)
        assertTrue(
            "ACO should enforce and reach READY once running bet completes",
            waitUntil {
                engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                    platform.autoCashOutState == SwitchState.ON &&
                    platform.autoCashOutTarget == 2.00
            }
        )
    }

    // 4. ACO setup after lobby return without accessibility disconnection (and without pressing Start again)
    @Test
    fun scenario04_acoSetupAfterLobbyReturnWithoutServiceDisconnectOrStart() = runBlocking {
        configureWithGameAco(target = 2.25, startEngine = false)
        // Return from lobby directly to game UI without calling start()
        platform.gameWindowFound = false
        platform.platformScreenType = PlatformScreenType.GAME_LOBBY
        engine.handleScreenEvent(platform.buildMap())

        platform.gameWindowFound = true
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"
        engine.handleScreenEvent(platform.buildMap())

        assertTrue(
            "ACO should auto-configure on lobby return without pressing Start",
            waitUntil {
                engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                    platform.autoCashOutState == SwitchState.ON &&
                    platform.autoCashOutTarget == 2.25
            }
        )
        assertFalse("Should not auto-start betting when Start was not pressed", engine.state.value.isRunning)
    }

    // 5. ACO setup after accessibility reconnection
    @Test
    fun scenario05_acoSetupAfterAccessibilityReconnection() = runBlocking {
        configureWithGameAco(target = 2.50, startEngine = false)
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"

        engine.onAccessibilityConnectedAcoCheck()
        assertTrue("Monitor should start after accessibility reconnect", waitUntil { engine.isAcoMonitorActive() })
        assertTrue(
            "ACO should configure and verify after accessibility reconnect",
            waitUntil {
                engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                    platform.autoCashOutState == SwitchState.ON &&
                    platform.autoCashOutTarget == 2.50
            }
        )
    }

    // 6. User manually switches ACO OFF -> detected on next monitor scan and re-enabled + verified
    @Test
    fun scenario06_manualSwitchOffCorrectedByMonitor() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"
        engine.handleScreenEvent(platform.buildMap())
        assertTrue(waitUntil { engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY })

        // User manually turns built-in ACO OFF
        platform.autoCashOutState = SwitchState.OFF
        val ready = engine.runAcoMonitorIterationForTest()
        assertTrue("Monitor must turn ACO back ON and verify READY", ready)
        assertEquals(SwitchState.ON, platform.autoCashOutState)
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertTrue(platform.switchTapCount.get() >= 1)
    }

    // 7. User manually changes ACO target -> detected and restored to configured target
    @Test
    fun scenario07_manualTargetChangeRestoredByMonitor() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"
        engine.handleScreenEvent(platform.buildMap())
        assertTrue(waitUntil { engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY })

        // User manually edits game ACO target to 3.50x
        platform.autoCashOutTarget = 3.50
        platform.autoCashOutTargetText = "3.50"
        val ready = engine.runAcoMonitorIterationForTest()
        assertTrue("Monitor must restore saved 2.00x target and verify READY", ready)
        assertEquals(2.00, platform.autoCashOutTarget ?: 0.0, 0.001)
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
    }

    // 8. ACO controls temporarily missing from accessibility tree -> retries instead of permanent failure
    @Test
    fun scenario08_controlsTemporarilyMissingRetriesAndSucceeds() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.controlsVisible = false
        engine.handleScreenEvent(platform.buildMap())
        val firstAttempt = engine.runAcoMonitorIterationForTest()
        assertFalse(firstAttempt)
        assertTrue("Monitor must stay alive while controls are temporarily missing", engine.isAcoMonitorActive())
        assertTrue(engine.isAcoPriorityRequested())

        // Controls reappear in accessibility tree -> next monitor tick succeeds!
        platform.controlsVisible = true
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"
        val ready = waitUntil {
            engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                platform.autoCashOutState == SwitchState.ON &&
                platform.autoCashOutTarget == 2.00
        } || engine.runAcoMonitorIterationForTest()
        assertTrue(
            "Next monitor retry must succeed when controls reappear (status=${engine.state.value.gameAutoCashOutStatus}, msg=${engine.state.value.gameAutoCashOutMessage})",
            ready
        )
        assertEquals(SwitchState.ON, platform.autoCashOutState)
        assertEquals(2.00, platform.autoCashOutTarget ?: 0.0, 0.001)
    }

    // 9. OCR temporarily failing -> monitor keeps retrying & succeeds once OCR recovers
    @Test
    fun scenario09_ocrTemporarilyFailingRetriesAndSucceeds() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.stateSource = "OCR"
        platform.targetSource = "OCR"
        platform.lowConfidenceOcr = true
        engine.handleScreenEvent(platform.buildMap())

        val first = engine.runAcoMonitorIterationForTest()
        assertFalse(first)
        assertEquals(AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE, engine.state.value.gameAutoCashOutStatus)
        assertEquals(0, platform.switchTapCount.get())

        // OCR recovers with clean evidence
        platform.lowConfidenceOcr = false
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"
        val second = waitUntil {
            engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY &&
                platform.autoCashOutState == SwitchState.ON &&
                platform.autoCashOutTarget == 2.00
        } || engine.runAcoMonitorIterationForTest()
        assertTrue(
            "Should succeed after OCR recovers (status=${engine.state.value.gameAutoCashOutStatus}, msg=${engine.state.value.gameAutoCashOutMessage})",
            second
        )
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
    }

    // 10. Calibration becoming stale after screen-layout change -> invalidates READY & re-verifies
    @Test
    fun scenario10_layoutChangeInvalidatesReadyAndReverifies() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"
        engine.handleScreenEvent(platform.buildMap())
        assertTrue(waitUntil { engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY })

        // Simulate orientation / screen layout change with shifted control bounds
        engine.onScreenLayoutChanged()
        assertEquals(AutoCashOutConfigStatus.SCAN_REQUIRED, engine.state.value.gameAutoCashOutStatus)
        assertTrue(engine.isAcoPriorityRequested())

        platform.viewportBounds = RectBounds(0, 0, 1920, 1080)
        platform.switchBounds = RectBounds(620, 80, 740, 140)
        platform.targetBounds = RectBounds(760, 80, 900, 140)
        platform.autoCashOutState = SwitchState.OFF
        val reVerified = engine.runAcoMonitorIterationForTest()
        assertTrue("Should re-detect shifted bounds and verify READY", reVerified)
        assertEquals(SwitchState.ON, platform.autoCashOutState)
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
    }

    // 11. Single 2-second ACO monitor retrying without overlapping jobs
    @Test
    fun scenario11_singleMonitorActiveWithoutOverlappingConfigJobs() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.autoCashOutState = SwitchState.ON
        platform.autoCashOutTarget = 2.00
        platform.autoCashOutTargetText = "2.00"

        // Trigger multiple scans rapidly
        repeat(5) {
            engine.handleScreenEvent(platform.buildMap())
            delay(20L)
        }
        assertTrue("Monitor should be active", engine.isAcoMonitorActive())
        assertTrue(waitUntil { engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY })
        assertEquals("Should not tap switch when already READY", 0, platform.switchTapCount.get())
        assertEquals("Should not rewrite target when already matching", 0, platform.targetSetTextCount.get())
    }

    // 12. Timed Cash Out retrying after temporary mutex contention
    @Test
    fun scenario12_timedCashOutRetriesAfterMutexContention() = runBlocking {
        configureWithTimedCashOut(seconds = 0.6)
        platform.lastCrashMultiplier = 1.50
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue("Bet should be placed", waitUntil { platform.betClickCount.get() == 1 })

        // Hold cashOutMutex right before countdown deadline fires
        testOwnsCashOutMutex = engine.tryLockCashOutMutexForTest()
        assertTrue(testOwnsCashOutMutex)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.15)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.35)

        // Advance past deadline while cashOutMutex is held -> must NOT drop round or click
        for (step in 1..10) {
            delay(80)
            elapsedClock.addAndGet(80)
            platform.nowMs += 80
        }
        assertEquals("Should not execute cashout while mutex held", 0, platform.cashOutClickCount.get())

        // Release mutex -> retry should fire cashout cleanly
        if (testOwnsCashOutMutex) {
            engine.unlockCashOutMutexForTest()
            testOwnsCashOutMutex = false
        }
        advanceClockAndFeed(100, GamePhase.IN_FLIGHT, 1.70)
        assertTrue(
            "Timed Cash Out must retry and execute once mutex is released",
            waitUntil(timeoutMs = 2_000L) { platform.cashOutClickCount.get() == 1 }
        )
    }

    // 13. Timed Cash Out surviving temporary recovery and ACO configuration conflict
    @Test
    fun scenario13_timedCashOutSurvivesRecoveryAndAcoConfigConflict() = runBlocking {
        configureWithTimedCashOut(seconds = 1.0)
        platform.lastCrashMultiplier = 1.50
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue("Bet should be placed", waitUntil { platform.betClickCount.get() == 1 })

        // Arm countdown
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.15)
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.30)
        assertEquals(CashOutHandStage.COUNTDOWN_RUNNING, engine.state.value.cashOutHandStage)

        // Simulate concurrent ACO setup conflict + brief game absence
        engine.setAcoConfigRunningForTest(true)
        platform.gameWindowFound = false
        platform.platformScreenType = PlatformScreenType.LOADING_OR_ERROR
        advanceClockAndFeed(300, GamePhase.UNKNOWN, null)
        assertEquals(CashOutHandStage.RETRY_PENDING, engine.state.value.cashOutHandStage)

        // Return past original 1.0s deadline with ACO conflict cleared -> fires promptly
        platform.gameWindowFound = true
        platform.platformScreenType = PlatformScreenType.GAME_ACTIVE
        engine.setAcoConfigRunningForTest(false)
        val returnedAt = System.currentTimeMillis()
        advanceClockAndFeed(900, GamePhase.IN_FLIGHT, 1.90)
        assertTrue(
            "Timed Cash Out should execute immediately after recovery + ACO conflict clear",
            waitUntil(timeoutMs = 800L) { platform.cashOutClickCount.get() == 1 }
        )
        assertTrue("Should preserve original deadline", System.currentTimeMillis() - returnedAt < 800L)
    }

    // 14. No duplicate ACO clicks once READY & no duplicate Timed Cash Out execution after success
    @Test
    fun scenario14_noDuplicateAcoClicksAndNoDuplicateCashOut() = runBlocking {
        // Part A: ACO
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"
        engine.handleScreenEvent(platform.buildMap())
        assertTrue(waitUntil { engine.state.value.gameAutoCashOutStatus == AutoCashOutConfigStatus.READY })
        val tapsAfterReady = platform.switchTapCount.get()
        val editsAfterReady = platform.targetSetTextCount.get()
        assertTrue(engine.runAcoMonitorIterationForTest())
        assertTrue(engine.runAcoMonitorIterationForTest())
        assertEquals("No extra switch taps once READY", tapsAfterReady, platform.switchTapCount.get())
        assertEquals("No extra target edits once READY", editsAfterReady, platform.targetSetTextCount.get())

        // Part B: Timed Cash Out exactly-once (with built-in game ACO disabled on the game panel)
        // Settle Part A's round cleanly before switching to Part B Timed Cash Out test
        platform.betAcceptedByGame = false
        advanceClockAndFeed(100, GamePhase.CRASHED, 1.50)
        platform.lastCrashMultiplier = 1.50
        engine.stop("switch to timed test")
        delay(50L)
        platform.betClickCount.set(0)
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = null
        platform.autoCashOutTargetText = ""
        configureWithTimedCashOut(seconds = 0.5)
        platform.lastCrashMultiplier = 1.50
        advanceClockAndFeed(200, GamePhase.BETTING_OPEN, null)
        assertTrue(
            "Timed test bet must be confirmed before advancing to IN_FLIGHT (clicks=${platform.betClickCount.get()} lifecycle=${engine.state.value.betLifecycleState} activeLock=${engine.hasActiveBetLock()} status=${engine.state.value.statusLine})",
            waitUntil { platform.betClickCount.get() == 1 && engine.hasActiveBetLock() }
        )
        advanceClockAndFeed(200, GamePhase.IN_FLIGHT, 1.15)
        for (step in 1..15) {
            delay(60)
            elapsedClock.addAndGet(60)
            platform.nowMs += 60
            platform.phase = GamePhase.IN_FLIGHT
            platform.liveMultiplier = 1.15 + step * 0.05
            engine.handleScreenEvent(platform.buildMap())
        }
        assertTrue(
            "Timed cashout must execute once after configured delay (clicks=${platform.cashOutClickCount.get()} stage=${engine.state.value.cashOutHandStage} lifecycle=${engine.state.value.betLifecycleState} activeLock=${engine.hasActiveBetLock()})",
            waitUntil(timeoutMs = 1_000L) { platform.cashOutClickCount.get() >= 1 }
        )
        delay(120L)
        assertEquals("Timed cashout must execute at most once", 1, platform.cashOutClickCount.get())
    }

    // 15. Intentional Stop remains respected (no auto-restart of betting or monitor)
    @Test
    fun scenario15_intentionalStopRemainsRespected() = runBlocking {
        configureWithGameAco(target = 2.00, startEngine = true)
        platform.autoCashOutState = SwitchState.OFF
        platform.autoCashOutTarget = 1.50
        platform.autoCashOutTargetText = "1.50"
        engine.handleScreenEvent(platform.buildMap())
        assertTrue(waitUntil { engine.isAcoMonitorActive() })

        engine.stop("User pressed Stop")
        assertFalse("Engine must remain stopped", engine.state.value.isRunning)
        assertFalse("Monitor must stop after intentional Stop", engine.isAcoMonitorActive())

        val tapsAfterStop = platform.switchTapCount.get()
        platform.autoCashOutState = SwitchState.OFF
        engine.handleScreenEvent(platform.buildMap())
        engine.onAccessibilityConnectedAcoCheck()
        delay(200L)

        assertFalse("Engine must NOT auto-restart betting after Stop", engine.state.value.isRunning)
        assertFalse("Monitor must NOT auto-restart after intentional Stop", engine.isAcoMonitorActive())
        assertEquals("Must not tap ACO after intentional Stop", tapsAfterStop, platform.switchTapCount.get())
    }
}
