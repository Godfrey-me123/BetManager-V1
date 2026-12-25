package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.FloatingHandsOverlayManager
import com.example.service.GamePhase
import com.example.service.GestureDispatchStatus
import com.example.service.OverlayInfo
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BetClickCrashProtectionTest {

    private class CrashPronePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "10.00"
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var throwOnBetOps: Boolean = false
        @Volatile var throwOnGesture: Boolean = false

        val betClickCount = AtomicInteger(0)

        private val stakeBounds = RectBounds(100, 100, 300, 150)
        private val betBounds = RectBounds(100, 160, 300, 220)

        fun buildMap(timestampMs: Long = System.currentTimeMillis()): ScreenMap {
            val stakeField = UiTarget(
                nodeId = "stake_field_1",
                viewId = "stake_input",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true
            )
            val betBtn = if (!betAcceptedByGame) {
                UiTarget(
                    nodeId = "bet_button_1",
                    viewId = "bet_btn",
                    bounds = betBounds,
                    text = "BET",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else {
                null
            }
            val cancelBtn = if (betAcceptedByGame) {
                UiTarget(
                    nodeId = "cancel_button_1",
                    viewId = "cancel_btn",
                    bounds = betBounds,
                    text = "CANCEL",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else {
                null
            }
            return ScreenMap(
                timestampMs = timestampMs,
                packageName = "com.android.chrome",
                gameName = "Aviator",
                detectedGameId = "aviator",
                siteUrl = "BetPawa",
                fullUrl = "https://www.betpawa.co.tz/aviator",
                platformHost = "betpawa.co.tz",
                platformScreenType = PlatformScreenType.GAME_ACTIVE,
                balance = balance,
                phase = phase,
                ribbonMultipliers = listOf(1.50, 2.10),
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                autoCashOutState = SwitchState.OFF,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = buildMap()

        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap()

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null

        override fun findFocusedInput(): UiTarget? {
            if (throwOnBetOps) throw IllegalStateException("Cannot perform this action on a sealed instance")
            return UiTarget(
                nodeId = "stake_field_1",
                viewId = "stake_input",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true,
                isFocused = true
            )
        }

        override fun refreshNode(
            nodeId: String,
            expectedBounds: RectBounds?,
            preferredViewId: String?
        ): UiTarget? {
            if (throwOnBetOps) throw IllegalStateException("Node recycled before refresh")
            return when (nodeId) {
                "stake_field_1" -> buildMap().stakeField
                "bet_button_1" -> buildMap().betButton
                else -> null
            }
        }

        override fun hasImeWindow(): Boolean = false

        override fun performFocus(nodeId: String): Boolean {
            if (throwOnBetOps) throw IllegalStateException("Sealed node on focus")
            return true
        }

        override fun performNodeClick(nodeId: String): Boolean {
            if (throwOnBetOps) throw IllegalStateException("Dead AccessibilityNodeInfo on click")
            if (nodeId == "bet_button_1") {
                betClickCount.incrementAndGet()
                betAcceptedByGame = true
                val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                balance = balance?.let { it - staked }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            if (throwOnBetOps) throw IllegalStateException("Dead AccessibilityNodeInfo on setText")
            if (nodeId == "stake_field_1") {
                currentFieldText = text
            }
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            if (throwOnGesture) throw IllegalArgumentException("Invalid gesture point")
            return true
        }

        override suspend fun dispatchTapGestureDetailed(
            x: Float,
            y: Float,
            durationMs: Long
        ): GestureDispatchStatus {
            if (throwOnGesture) throw IllegalArgumentException("Invalid gesture path")
            return GestureDispatchStatus.COMPLETED
        }

        override fun performGlobalBack(): Boolean = true

        override fun currentTimeMs(): Long = System.nanoTime() / 1_000_000L
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: CrashPronePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine
    private val uncaughtScopeErrors = CopyOnWriteArrayList<Throwable>()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        uncaughtScopeErrors.clear()

        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = CrashPronePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            uncaughtScopeErrors.add(throwable)
        }
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
        engine = AutomationEngine(
            repository = repository,
            scope = engineScope,
            elapsedRealtimeProvider = { System.nanoTime() / 1_000_000L }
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

    @Test
    fun manualBetTap_survivesThrowingAccessibilityPlatformAndClearsLocks() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                gameAutoCashOutEnabled = false
            )
        )
        engine.attachAccessibility(driver, scheduler)
        engine.handleScreenEvent(platform.buildMap(500L))
        scheduler.stopHeartbeat()

        platform.throwOnBetOps = true
        platform.throwOnGesture = true

        val firstLatch = CountDownLatch(1)
        val firstOk = AtomicBoolean(true)
        val firstMsg = AtomicReference("")
        engine.triggerManualHandBet { ok, msg ->
            firstOk.set(ok)
            firstMsg.set(msg)
            firstLatch.countDown()
        }
        assertTrue("Callback must fire even if accessibility IPC throws", firstLatch.await(3, TimeUnit.SECONDS))
        assertFalse(firstOk.get())
        assertTrue("No uncaught coroutine exceptions allowed", uncaughtScopeErrors.isEmpty())
        assertFalse("Bet action lock must be cleared", engine.isBetActionActive())
        assertFalse("Queued/pending bet flags must be cleared", engine.hasStaleBetActionLockFlag())
        assertFalse("Round lock must not stay wedged", engine.hasActiveBetLock())

        platform.throwOnBetOps = false
        platform.throwOnGesture = false

        val secondLatch = CountDownLatch(1)
        val secondOk = AtomicBoolean(false)
        engine.triggerManualHandBet { ok, _ ->
            secondOk.set(ok)
            secondLatch.countDown()
        }
        assertTrue("Subsequent manual bet after failure must complete", secondLatch.await(3, TimeUnit.SECONDS))
        assertTrue("Subsequent valid bet should succeed", secondOk.get())
        assertEquals(1, platform.betClickCount.get())
        assertTrue(uncaughtScopeErrors.isEmpty())
    }

    @Test
    fun autoBetAttempt_survivesThrowingPlatformWithoutCrashingProcess() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        scheduler.stopHeartbeat()

        platform.throwOnBetOps = true
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(1000L))

        val deadline = System.currentTimeMillis() + 2000L
        while (engine.hasStaleBetActionLockFlag() && System.currentTimeMillis() < deadline) {
            Thread.sleep(15L)
        }

        assertTrue("No uncaught coroutine exceptions allowed on auto bet", uncaughtScopeErrors.isEmpty())
        assertFalse(engine.isBetActionActive())
        assertFalse(engine.hasStaleBetActionLockFlag())
    }

    @Test
    fun overlayExcludedBounds_safeFromBackgroundThreads() = runBlocking {
        val overlayManager = FloatingHandsOverlayManager(
            context = context,
            repository = repository,
            onBetHandTapped = {},
            onBetHandDraggedTo = {},
            onToggleHandAutoBet = {},
            onToggleStartStop = {},
            onStakeStep = {},
            onOpenApp = {},
            onExitApp = {}
        )
        overlayManager.update(OverlayInfo(isRunning = true, stakeText = "10.00"))

        val errors = CopyOnWriteArrayList<Throwable>()
        val jobs = (1..12).map { idx ->
            async(Dispatchers.Default) {
                runCatching {
                    repeat(50) {
                        val bounds = overlayManager.excludedBounds()
                        overlayManager.isPointOverAnyOverlay(120f + idx, 240f)
                        assertTrue(bounds.size >= 0)
                    }
                }.onFailure { errors.add(it) }
            }
        }
        jobs.awaitAll()
        overlayManager.hide()

        assertTrue("Background excludedBounds calls must never throw: $errors", errors.isEmpty())
    }

    @Test
    fun concurrentBetLockReads_neverThrowConcurrentModificationException() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 10.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = false
            )
        )
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        scheduler.stopHeartbeat()

        val errors = CopyOnWriteArrayList<Throwable>()
        val reader = async(Dispatchers.Default) {
            runCatching {
                repeat(200) {
                    engine.hasActiveBetLock()
                    engine.isBetActionActive()
                }
            }.onFailure { errors.add(it) }
        }
        val writer = async(Dispatchers.Default) {
            runCatching {
                repeat(40) { step ->
                    platform.phase = if (step % 2 == 0) GamePhase.BETTING_OPEN else GamePhase.IN_FLIGHT
                    engine.handleScreenEvent(platform.buildMap(2000L + step * 500L))
                }
            }.onFailure { errors.add(it) }
        }

        reader.await()
        writer.await()
        assertTrue("Concurrent lock reads/writes must never throw: $errors", errors.isEmpty())
        assertTrue(uncaughtScopeErrors.isEmpty())
    }
}
