package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AcoChipState
import com.example.data.engine.AutomationEngine
import com.example.data.engine.UiPresentationMapper
import com.example.data.engine.UiSystemState
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.CashOutMode
import com.example.data.model.GameRecoveryState
import com.example.data.model.StrategyConfig
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.FloatingHandsOverlayManager
import com.example.service.GamePhase
import com.example.service.OverlayInfo
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EngineLifecycleSyncFreshTest {

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var engineScope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        engineScope.cancel()
        database.close()
    }

    private class MinimalPlatform(
        var balance: Double = 1000.0
    ) : DriverPlatform {
        override val ownPackageName: String = "com.example"
        var nowMs: Long = 20_000L

        private fun betBtn() = UiTarget(
            nodeId = "btn_bet",
            bounds = RectBounds(500, 1200, 900, 1360),
            text = "BET 20.00",
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        private fun stakeField() = UiTarget(
            nodeId = "et_stake",
            bounds = RectBounds(100, 1200, 460, 1340),
            text = "20.00",
            isEditable = true,
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        override fun scanScreen(): ScreenMap = ScreenMap(
            timestampMs = nowMs,
            packageName = "com.betpawa.app",
            gameName = "Aviator",
            balance = balance,
            phase = GamePhase.BETTING_OPEN,
            lastCrashMultiplier = 1.45,
            ribbonMultipliers = listOf(1.45, 2.10),
            betButton = betBtn(),
            stakeField = stakeField(),
            usingHandIndex = 1,
            panelCount = 1
        )

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? =
            if (editableOnly) stakeField() else betBtn()

        override fun findFocusedInput(): UiTarget? = stakeField()
        override fun refreshNode(nodeId: String, expectedBounds: RectBounds?, preferredViewId: String?): UiTarget? =
            if (nodeId == "et_stake") stakeField() else betBtn()

        override fun hasImeWindow(): Boolean = false
        override fun performNodeClick(nodeId: String): Boolean = true
        override fun performSetText(nodeId: String, text: String): Boolean = true
        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
        override fun performGlobalBack(): Boolean = true
        override fun currentTimeMs(): Long = nowMs
    }

    private suspend fun createAttachedEngine(platform: MinimalPlatform): Triple<AutomationEngine, AutoTouchDriver, ScanScheduler> {
        repository.ensureInitialized()
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                autoBalanceBaseStakeEnabled = false,
                minStake = 1.0,
                maxStake = 1000.0
            )
        )
        val driver = AutoTouchDriver(platform)
        val scheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = Dispatchers.Unconfined,
            heartbeatIntervalMs = 60_000L,
            timeProvider = { platform.currentTimeMs() }
        )
        val engine = AutomationEngine(
            repository = repository,
            scope = engineScope,
            elapsedRealtimeProvider = { platform.currentTimeMs() }
        )
        engine.attachAccessibility(driver, scheduler)
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "initJob")?.join()
        return Triple(engine, driver, scheduler)
    }

    @Test
    fun detachAccessibility_stopsRunningAndHeartbeat_andShowsReconnectingWhilePreservingAutoIntent() = runBlocking {
        val platform = MinimalPlatform()
        val (engine, driver, scheduler) = createAttachedEngine(platform)

        assertTrue(engine.setHandAutoBetEnabled(true))
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        assertTrue(engine.state.value.isRunning)
        assertTrue(engine.state.value.isHeartbeatActive)
        assertTrue(engine.state.value.isOperationallyActive)
        assertTrue(scheduler.isHeartbeatActive)

        // Detach (unbind) while active: engine pauses, stops heartbeat, and UI resolves RECONNECTING.
        engine.detachAccessibility()
        val detachedState = engine.state.value
        assertFalse(detachedState.isRunning)
        assertFalse(detachedState.isHeartbeatActive)
        assertTrue(detachedState.isPausedReconnecting)
        assertFalse(detachedState.serviceConnected)
        assertFalse(detachedState.isOperationallyActive)
        assertFalse(scheduler.isHeartbeatActive)
        assertEquals(UiSystemState.RECONNECTING, UiPresentationMapper.resolveSystemState(detachedState))

        // Reconnect: resumes automatically with active heartbeat.
        val newScheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = Dispatchers.Unconfined,
            heartbeatIntervalMs = 60_000L,
            timeProvider = { platform.currentTimeMs() }
        )
        engine.attachAccessibility(driver, newScheduler)
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "reconnectResumeJob")?.join()
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        assertTrue(engine.state.value.isRunning)
        assertTrue(engine.state.value.isHeartbeatActive)
        assertTrue(engine.state.value.isOperationallyActive)
        assertTrue(newScheduler.isHeartbeatActive)
        engine.stopForExit()
    }

    @Test
    fun explicitStopAndExit_clearAutoBetAndMarkOperationallyInactive() = runBlocking {
        val platform = MinimalPlatform()
        val (engine, _, scheduler) = createAttachedEngine(platform)

        assertTrue(engine.setHandAutoBetEnabled(true))
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        assertTrue(engine.state.value.isRunning)
        assertTrue(engine.state.value.handAutoBetEnabled)

        engine.stop("user pressed stop")
        assertFalse(engine.state.value.isRunning)
        assertFalse(engine.state.value.isHeartbeatActive)
        assertFalse(engine.state.value.handAutoBetEnabled)
        assertFalse(repository.isHandAutoBetEnabled())
        assertFalse(engine.state.value.isOperationallyActive)
        assertFalse(scheduler.isHeartbeatActive)
        assertEquals(UiSystemState.STOPPED, UiPresentationMapper.resolveSystemState(engine.state.value))

        engine.start()
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        assertTrue(engine.state.value.isRunning)
        engine.stopForExit()
        assertFalse(engine.state.value.isRunning)
        assertFalse(engine.state.value.isHeartbeatActive)
        assertFalse(engine.state.value.handAutoBetEnabled)
    }

    @Test
    fun safetyStop_clearsAutoBet_blocksToggleAndReconnectResume_andSurfacesSafetyBlocked() = runBlocking {
        val platform = MinimalPlatform()
        val (engine, driver, scheduler) = createAttachedEngine(platform)

        // Enable Auto Bet while config is valid so engine starts cleanly.
        assertTrue(engine.setHandAutoBetEnabled(true))
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        assertTrue(engine.state.value.isRunning)

        // Drop live balance below stake (20.00) and evaluate open round -> triggers fail-closed safety stop.
        platform.balance = 5.0
        platform.nowMs += 1_000L
        engine.processScreenMap(platform.scanScreen(), allowAutoBet = true)

        val safetyState = engine.state.value
        assertFalse(safetyState.isRunning)
        assertFalse(safetyState.isHeartbeatActive)
        assertTrue(safetyState.isSafetyStopped)
        assertFalse(safetyState.handAutoBetEnabled)
        assertFalse(repository.isHandAutoBetEnabled())
        assertTrue(repository.isStoppedInvalidBalanceOrStake())
        assertFalse(scheduler.isHeartbeatActive)
        assertEquals(UiSystemState.BLOCKED_SAFETY, UiPresentationMapper.resolveSystemState(safetyState))

        // Enabling Auto Bet while safety-stopped must be rejected.
        assertFalse(engine.setHandAutoBetEnabled(true))
        assertFalse(engine.state.value.handAutoBetEnabled)

        // Reconnect auto-resume must stay blocked while safety flag is active.
        engine.start(fromReconnect = true)
        assertFalse(engine.state.value.isRunning)
        engine.attachAccessibility(driver, scheduler)
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "reconnectResumeJob")?.join()
        assertFalse(engine.state.value.isRunning)

        val safetyOverlay = OverlayInfo(
            isRunning = safetyState.isRunning,
            serviceConnected = safetyState.serviceConnected,
            monitorStatusLabel = safetyState.monitorStatusLabel,
            statusLine = safetyState.statusLine,
            isHeartbeatActive = safetyState.isHeartbeatActive,
            isSafetyStopped = safetyState.isSafetyStopped
        )
        assertEquals(FloatingHandsOverlayManager.BUBBLE_COLOR_ALERT, FloatingHandsOverlayManager.resolveBubbleStrokeColor(safetyOverlay))
    }

    @Test
    fun setHandAutoBetEnabled_whileDisconnected_doesNotStayEnabled() = runBlocking {
        val platform = MinimalPlatform()
        val (engine, _, _) = createAttachedEngine(platform)
        engine.detachAccessibility()

        assertFalse(engine.setHandAutoBetEnabled(true))
        assertFalse(engine.state.value.handAutoBetEnabled)
        assertFalse(repository.isHandAutoBetEnabled())
        assertEquals(UiSystemState.DISCONNECTED, UiPresentationMapper.resolveSystemState(engine.state.value))
    }

    @Test
    fun heartbeatWatchdog_restartsDeadHeartbeat_andPreventsWatchingWhenHeartbeatInactive() = runBlocking {
        val platform = MinimalPlatform()
        val (engine, _, scheduler) = createAttachedEngine(platform)

        engine.start()
        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(engine, "startJob")?.join()
        assertTrue(engine.state.value.isRunning)
        assertTrue(scheduler.isHeartbeatActive)

        // Simulate silent heartbeat job termination without calling stop().
        scheduler.stopHeartbeat()
        assertFalse(scheduler.isHeartbeatActive)

        // Even before watchdog fires, if state reflects !isHeartbeatActive it must NOT report WATCHING.
        assertEquals(
            UiSystemState.RECONNECTING,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = false,
                isHeartbeatActive = false
            )
        )

        // Periodic watchdog restarts the dead heartbeat.
        engine.tickTimeSchedules(platform.currentTimeMs() + 5_000L)
        delay(50L)
        assertTrue(engine.state.value.isRunning)
        assertTrue(scheduler.isHeartbeatActive)
        assertTrue(engine.state.value.isHeartbeatActive)
        engine.stopForExit()
    }
}
