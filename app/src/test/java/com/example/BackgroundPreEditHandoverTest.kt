package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetSequence
import com.example.data.engine.StrategyDecision
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackgroundPreEditHandoverTest {

    private class HandoverFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "5.00"
        @Volatile var phase: GamePhase = GamePhase.IN_FLIGHT
        @Volatile var balance: Double? = 1000.0
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var betButtonClickedCount: Int = 0
        @Volatile var imeWindowOpen: Boolean = false
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.50, 1.80, 2.30)

        val activeStakeWriters = AtomicInteger(0)
        val maxConcurrentStakeWriters = AtomicInteger(0)
        val recordedOperations = mutableListOf<String>()

        var onBeforeSetText: ((String) -> Unit)? = null
        var onAfterSetText: ((String) -> Unit)? = null

        private val stakeBounds = RectBounds(100, 100, 300, 150)
        private val betBounds = RectBounds(100, 160, 300, 220)

        fun buildMap(timestampMs: Long = System.currentTimeMillis()): ScreenMap {
            val stakeField = UiTarget(
                nodeId = "stake_field_1",
                bounds = stakeBounds,
                text = currentFieldText,
                isEditable = true,
                isEnabled = true,
                isVisible = true
            )
            val betBtn = if (!betAcceptedByGame) {
                UiTarget(
                    nodeId = "bet_button_1",
                    bounds = betBounds,
                    text = "BET",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val cancelBtn = if (betAcceptedByGame) {
                UiTarget(
                    nodeId = "cancel_button_1",
                    bounds = betBounds,
                    text = "CANCEL",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null

            return ScreenMap(
                timestampMs = timestampMs,
                packageName = "com.android.chrome",
                gameName = "Aviator",
                siteUrl = "BetPawa",
                fullUrl = "https://www.betpawa.co.tz/aviator",
                platformHost = "betpawa.co.tz",
                balance = balance,
                phase = phase,
                liveMultiplier = if (phase == GamePhase.IN_FLIGHT) 1.40 else null,
                ribbonMultipliers = ribbonMultipliers,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)

        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildMap()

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

        override fun hasImeWindow(): Boolean = imeWindowOpen

        override fun performNodeClick(nodeId: String): Boolean {
            if (nodeId == "bet_button_1") {
                betButtonClickedCount++
                synchronized(recordedOperations) {
                    recordedOperations.add("CLICK_BET_BUTTON:$currentFieldText")
                }
                betAcceptedByGame = true
                val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                balance = balance?.let { it - staked }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            val active = activeStakeWriters.incrementAndGet()
            maxConcurrentStakeWriters.updateAndGet { prev -> maxOf(prev, active) }
            try {
                onBeforeSetText?.invoke(text)
                synchronized(recordedOperations) {
                    recordedOperations.add("SET_TEXT:$text")
                }
                currentFieldText = text
                onAfterSetText?.invoke(text)
                return true
            } finally {
                activeStakeWriters.decrementAndGet()
            }
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            betButtonClickedCount++
            synchronized(recordedOperations) {
                recordedOperations.add("TAP_GESTURE:$currentFieldText@($x,$y)")
            }
            betAcceptedByGame = true
            return true
        }

        override fun performGlobalBack(): Boolean {
            imeWindowOpen = false
            return true
        }
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: HandoverFakePlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = HandoverFakePlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = AutomationEngine(repository, scope = engineScope)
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

    private suspend fun startEngineWithConfig(config: StrategyConfig) {
        repository.saveConfig(config)
        val savedPhase = platform.phase
        val savedField = platform.currentFieldText
        platform.phase = GamePhase.UNKNOWN
        platform.currentFieldText = com.example.data.engine.StakeCalculator.formatStake(
            repository.getAuthoritativeProgression(config.baseStake).currentStake
        )
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        engine.handleScreenEvent(platform.buildMap(500L))
        scheduler.stopHeartbeat()
        platform.phase = savedPhase
        platform.currentFieldText = savedField
    }

    // 1. Pre-edit completes before a new bet begins.
    @Test
    fun preEditCompletesBeforeNewBetBegins() = runBlocking {
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "5.00"
        val preEditCompleted = CountDownLatch(1)
        platform.onAfterSetText = { written ->
            if (written == "20.00") preEditCompleted.countDown()
        }

        // Idle IN_FLIGHT triggers background pre-edit.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue("Pre-edit should finish cleanly", preEditCompleted.await(2, TimeUnit.SECONDS))
        assertEquals("20.00", platform.currentFieldText)
        assertEquals(0, platform.betButtonClickedCount)

        // Now BETTING_OPEN arrives and places bet.
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))
        assertEquals(1, platform.betButtonClickedCount)
        assertEquals("20.00", platform.currentFieldText)
        assertTrue(platform.recordedOperations.contains("CLICK_BET_BUTTON:20.00"))
    }

    // 2. A new bet waits for an active pre-edit when necessary.
    @Test
    fun newBetWaitsForActivePreEditWhenNecessary() = runBlocking {
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "5.00"
        val preEditEntered = CountDownLatch(1)
        val allowPreEditExit = CountDownLatch(1)
        platform.onBeforeSetText = { written ->
            if (written == "20.00") {
                preEditEntered.countDown()
                allowPreEditExit.await(1500, TimeUnit.MILLISECONDS)
            }
        }

        // Start background pre-edit during IN_FLIGHT.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue("Active pre-edit must enter performSetText", preEditEntered.await(2, TimeUnit.SECONDS))

        // While pre-edit still holds sequenceMutex/fieldSyncMutex, BETTING_OPEN triggers executeBetForMap.
        platform.phase = GamePhase.BETTING_OPEN
        val betDeferred = async(Dispatchers.Default) {
            engine.handleScreenEvent(platform.buildMap(2000L))
        }

        // Release pre-edit after brief pause; engine must complete handover cleanly then place 1 Bet.
        delay(60L)
        allowPreEditExit.countDown()
        betDeferred.await()

        assertEquals(1, platform.betButtonClickedCount)
        assertEquals(1, platform.maxConcurrentStakeWriters.get())
        assertTrue(platform.recordedOperations.contains("CLICK_BET_BUTTON:20.00"))
    }

    // 3. Outdated pre-edit cannot overwrite a newer stake.
    @Test
    fun outdatedPreEditCannotOverwriteNewerStake() = runBlocking {
        repository.saveAuthoritativeProgression(20.0, 0, 0.0)
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "5.00"
        val preEditEntered = CountDownLatch(1)
        val allowPreEditResume = CountDownLatch(1)
        platform.onBeforeSetText = { written ->
            if (written == "20.00") {
                preEditEntered.countDown()
                allowPreEditResume.await(1500, TimeUnit.MILLISECONDS)
            }
        }

        // Launch pre-edit when stake is 20.00.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditEntered.await(2, TimeUnit.SECONDS))

        // Authoritative progression moves to 40.00 while pre-edit is active.
        repository.saveAuthoritativeProgression(40.0, 1, 20.0)
        allowPreEditResume.countDown()

        // New round opens and places the authoritative 40.00 stake — never overwritten by 20.00.
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))

        assertEquals("40.00", platform.currentFieldText)
        assertEquals(1, platform.betButtonClickedCount)
        assertTrue(platform.recordedOperations.contains("CLICK_BET_BUTTON:40.00"))
        assertFalse(platform.recordedOperations.contains("CLICK_BET_BUTTON:20.00"))
    }

    // 4. Cancellation does not leave a stale stake considered verified.
    @Test
    fun cancellationDoesNotLeaveStaleStakeVerified() = runBlocking {
        val target = platform.scanScreen().stakeField!!
        // First verify 20.00 into AutoTouchDriver's cache.
        platform.currentFieldText = "20.00"
        val initialSync = driver.synchronizeStakeField(
            sourceFunction = "Test.seedCache",
            fieldTarget = target,
            expectedValue = 20.0,
            formattedStake = "20.00"
        )
        assertTrue(initialSync.success)

        // Start a yielded / cancelled pre-edit sync at 20.00; cache must be invalidated immediately.
        val yieldedSync = driver.synchronizeStakeField(
            sourceFunction = "AutomationEngine.maybePreEditStake",
            fieldTarget = target,
            expectedValue = 20.0,
            formattedStake = "20.00",
            shouldYield = { true }
        )
        assertTrue(yieldedSync.yieldedToPriority)
        assertFalse(yieldedSync.success)

        // Mutate live screen text to "5.00" and require live pre-tap verification against 20.00 -> must FAIL.
        platform.currentFieldText = "5.00"
        val liveCheck = driver.verifyStakeImmediatelyBeforeTap(
            fieldTarget = target,
            expectedValue = 20.0,
            tolerance = 0.05,
            syncResult = yieldedSync,
            requireLiveReadBack = true
        )
        assertFalse("Cancelled pre-edit must never leave stale stake considered verified", liveCheck.verified)
    }

    // 5. Recovery progression changes invalidate an outdated pre-edit.
    @Test
    fun recoveryProgressionChangesInvalidateOutdatedPreEdit() = runBlocking {
        repository.saveAuthoritativeProgression(20.0, 0, 0.0)
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "5.00"
        val preEditWriting20 = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        platform.onBeforeSetText = { written ->
            if (written == "20.00") {
                preEditWriting20.countDown()
                allowWriteFinish.await(1500, TimeUnit.MILLISECONDS)
            }
        }

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditWriting20.await(2, TimeUnit.SECONDS))

        // While pre-edit is running for v1 (20.00), recovery progression updates to v2 (80.00).
        repository.saveAuthoritativeProgression(80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)
        allowWriteFinish.countDown()
        delay(80L)

        // Next bet must re-synchronize and bet 80.00, proving outdated 20.00 pre-edit was invalidated.
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))

        assertEquals(1, platform.betButtonClickedCount)
        assertEquals("80.00", platform.currentFieldText)
        assertTrue(platform.recordedOperations.contains("CLICK_BET_BUTTON:80.00"))
    }

    // 6. Only one operation controls the stake field at a time.
    @Test
    fun onlyOneOperationControlsStakeFieldAtATime() = runBlocking {
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 40.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "10.00"
        val preEditInSetText = CountDownLatch(1)
        val releasePreEdit = CountDownLatch(1)
        platform.onBeforeSetText = { written ->
            if (written == "40.00" && preEditInSetText.count > 0) {
                preEditInSetText.countDown()
                releasePreEdit.await(1500, TimeUnit.MILLISECONDS)
            }
        }

        // Launch pre-edit + BetSequence concurrently; fieldSyncMutex & sequenceMutex must prevent overlap.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditInSetText.await(2, TimeUnit.SECONDS))

        val sequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(40.0) }
        )
        platform.phase = GamePhase.BETTING_OPEN
        val betJob = async(Dispatchers.Default) {
            sequence.execute(
                config = StrategyConfig(baseStake = 40.0),
                stake = 40.0,
                isRunning = true,
                hasActiveBet = false,
                handLockedForRound = false,
                todayProfit = 0.0,
                decision = StrategyDecision(true, "MutexTest", "Matched")
            )
        }
        delay(50L)
        releasePreEdit.countDown()
        val result = betJob.await()

        assertTrue(result.placed)
        assertEquals(
            "Only one operation may write to the stake field at any instant",
            1,
            platform.maxConcurrentStakeWriters.get()
        )
    }

    // 7. Completed handover allows the next bet to use the current verified stake.
    @Test
    fun completedHandoverAllowsNextBetToUseCurrentVerifiedStake() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "10.00"

        val preEditDone = CountDownLatch(1)
        platform.onAfterSetText = { written ->
            if (written == "40.00") preEditDone.countDown()
        }

        // Idle IN_FLIGHT completes pre-edit to 40.00.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditDone.await(2, TimeUnit.SECONDS))

        // Next round opens -> handover succeeds, BetSequence writes & verifies live 40.00, clicks Bet once.
        platform.phase = GamePhase.BETTING_OPEN
        engine.handleScreenEvent(platform.buildMap(2000L))

        val st = engine.state.value
        val recentLogs = database.betManagerDao().observeLogs().first().take(8)
            .joinToString(" | ") { "${it.category}:${it.message}(${it.details})" }
        assertEquals(
            "Expected 1 bet click; isRunning=${st.isRunning}, status='${st.statusLine}', " +
                "lifecycle=${st.betLifecycleState}, recovery=${st.recoveryState}, stage=${st.recoveryStageState}, " +
                "stake=${st.currentStake}, opOrder=${driver.lastOperationOrder}, ops=${platform.recordedOperations}, logs=[$recentLogs]",
            1,
            platform.betButtonClickedCount
        )
        assertEquals("40.00", platform.currentFieldText)
        assertTrue(platform.recordedOperations.contains("CLICK_BET_BUTTON:40.00"))
    }

    // 8. Identical active pre-edit is retained across rapid scans rather than cancelled and restarted.
    @Test
    fun identicalInFlightPreEdit_isRetainedAcrossRapidScans() = runBlocking {
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 30.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "10.00"
        val setTextStarted = CountDownLatch(1)
        val releaseSetText = CountDownLatch(1)
        val setTextCount = AtomicInteger(0)
        platform.onBeforeSetText = { written ->
            if (written == "30.00") {
                setTextCount.incrementAndGet()
                setTextStarted.countDown()
                releaseSetText.await(1500, TimeUnit.MILLISECONDS)
            }
        }

        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(setTextStarted.await(2, TimeUnit.SECONDS))

        // Rapid identical scans while pre-edit is in progress must NOT cancel and restart it.
        engine.handleScreenEvent(platform.buildMap(1100L))
        engine.handleScreenEvent(platform.buildMap(1200L))
        engine.handleScreenEvent(platform.buildMap(1300L))
        delay(50L)

        releaseSetText.countDown()
        delay(150L)

        assertEquals(
            "Idempotent active pre-edit must execute setText once across identical scans",
            1,
            setTextCount.get()
        )
        assertEquals("30.00", platform.currentFieldText)
    }

    // 9. A cancelled/yielded pre-edit is not blocked for 700ms on the next eligible scan.
    @Test
    fun cancelledPreEdit_retriesImmediatelyWithoutSuppression() = runBlocking {
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 25.0,
                bettingMode = BettingMode.USE_STRATEGY_RULES,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "10.00"
        val firstAttemptBlocked = CountDownLatch(1)
        val allowFirstToFinish = CountDownLatch(1)
        val secondAttemptDone = CountDownLatch(1)
        val setTextAttempts = AtomicInteger(0)

        platform.onBeforeSetText = { written ->
            if (written == "25.00" && setTextAttempts.incrementAndGet() == 1) {
                firstAttemptBlocked.countDown()
                allowFirstToFinish.await(1500, TimeUnit.MILLISECONDS)
            }
        }
        platform.onAfterSetText = { written ->
            if (written == "25.00" && setTextAttempts.get() >= 2) {
                secondAttemptDone.countDown()
            }
        }

        // Start first pre-edit in CRASHED phase, wait until inside setText, then abort via background exit
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(firstAttemptBlocked.await(2, TimeUnit.SECONDS))

        // Simulate leaving game window briefly (triggers cancelActivePreEdit in PostScanAction.None / Reconnect)
        val exitMap = ScreenMap(
            timestampMs = 1100L,
            packageName = "com.sec.android.app.launcher",
            gameName = "Home",
            phase = GamePhase.UNKNOWN,
            viewportBounds = RectBounds(0, 0, 1080, 1920)
        )
        engine.handleScreenEvent(exitMap)
        allowFirstToFinish.countDown()
        delay(40L)

        // Reset field text (first attempt was interrupted before valid commit) and return within 150ms (< 700ms)
        platform.currentFieldText = "10.00"
        platform.phase = GamePhase.CRASHED
        engine.handleScreenEvent(platform.buildMap(1200L))

        assertTrue(
            "Cancelled pre-edit should retry immediately without 700ms suppression",
            secondAttemptDone.await(2, TimeUnit.SECONDS)
        )
        assertEquals("25.00", platform.currentFieldText)
    }

    // 10. Matching active recovery pre-edit is awaited (never cancelled/restarted) and reused for the bet.
    @Test
    fun matchingActiveRecoveryPreEdit_finishesAndIsReusedWithoutDuplicateWrite() = runBlocking {
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        startEngineWithConfig(
            StrategyConfig(
                baseStake = 20.0,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE
            )
        )
        platform.currentFieldText = "10.00"
        val preEditStarted = CountDownLatch(1)
        val allowPreEditComplete = CountDownLatch(1)
        val setTextCount = AtomicInteger(0)
        platform.onBeforeSetText = { written ->
            if (written == "40.00") {
                setTextCount.incrementAndGet()
                preEditStarted.countDown()
                allowPreEditComplete.await(1500, TimeUnit.MILLISECONDS)
            }
        }

        // Start recovery pre-edit during IN_FLIGHT for 40.00.
        platform.phase = GamePhase.IN_FLIGHT
        engine.handleScreenEvent(platform.buildMap(1000L))
        assertTrue(preEditStarted.await(2, TimeUnit.SECONDS))

        // BETTING_OPEN arrives while recovery pre-edit is still running (takes 120ms > old 100ms timeout).
        platform.phase = GamePhase.BETTING_OPEN
        val betDeferred = async(Dispatchers.Default) {
            engine.handleScreenEvent(platform.buildMap(2000L))
        }
        delay(120L)
        allowPreEditComplete.countDown()
        betDeferred.await()

        assertEquals(
            "Matching recovery pre-edit must finish once and be reused without duplicate write",
            1,
            setTextCount.get()
        )
        assertEquals(1, platform.betButtonClickedCount)
        assertEquals("40.00", platform.currentFieldText)
        val setIdx = platform.recordedOperations.indexOf("SET_TEXT:40.00")
        val clickIdx = platform.recordedOperations.indexOf("CLICK_BET_BUTTON:40.00")
        assertTrue("SET_TEXT:40.00 must complete before CLICK_BET_BUTTON:40.00", setIdx in 0 until clickIdx)
        assertTrue(
            "Bet should reuse the finished matching recovery pre-edit fast path",
            engine.lastBetExecutionTimings?.usedPreparedStakeFastPath == true
        )
    }

    // 11. Open betting window past old 7s budget still executes safely when game stays BETTING_OPEN.
    @Test
    fun betSequence_neverAbortsOpenWindowAtOld7sBudget() = runBlocking {
        assertTrue("BetSequence.BUDGET_MS should be >= 12000ms", BetSequence.BUDGET_MS >= 12_000L)
        assertTrue("Default bettingWindowExpiryMs should be >= 10000ms", StrategyConfig().bettingWindowExpiryMs >= 10_000L)

        var clockMs = 10_000L
        val sequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            timeProvider = { clockMs },
            authoritativeProgressionProvider = {
                com.example.data.local.AuthoritativeProgression(currentStake = 20.0, consecutiveLosses = 0, recoveryDeficit = 0.0, version = 1L)
            }
        )
        platform.currentFieldText = "20.00"
        platform.phase = GamePhase.BETTING_OPEN
        // Simulate 8s delay between ownership acquisition and pre-bet execution while window remains open
        val acquiredAt = clockMs
        clockMs += 8_000L
        val result = sequence.execute(
            config = StrategyConfig(baseStake = 20.0),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(true, "BudgetTest", "Matched"),
            ownershipAcquiredAtMs = acquiredAt
        )
        assertTrue("Open betting window at 8s elapsed should not falsely abort on old 7s budget", result.placed)
        assertEquals(1, platform.betButtonClickedCount)
    }
}
