package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutomationEngine
import com.example.data.engine.BetSequence
import com.example.data.engine.StrategyDecision
import com.example.data.local.AuthoritativeProgression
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StakeEditingAndBetClickOrderTest {

    private class FakeDriverPlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        override val preferRealTouchGesture: Boolean = false

        @Volatile var currentFieldText: String = "10.00"
        @Volatile var fieldEditable: Boolean = true
        @Volatile var fieldVisible: Boolean = true
        @Volatile var fieldEnabled: Boolean = true
        @Volatile var fieldBlankOrUnreadable: Boolean = false
        @Volatile var dropStakeField: Boolean = false
        @Volatile var setTextSucceeds: Boolean = true
        @Volatile var clickSucceeds: Boolean = true
        @Volatile var acceptBetOnClick: Boolean = true
        @Volatile var betAcceptedByGame: Boolean = false
        @Volatile var phase: GamePhase = GamePhase.BETTING_OPEN
        @Volatile var balance: Double? = 1000.0
        @Volatile var simulateReadBackMismatch: Boolean = false
        @Volatile var driftFieldBeforeLiveTapCheckTo: String? = null
        @Volatile var ribbonMultipliers: List<Double> = listOf(1.40, 1.80, 2.30)
        @Volatile var lastCrashMultiplier: Double? = null
        @Volatile var betButtonClickedCount: Int = 0

        var onBeforeSetText: ((String) -> Unit)? = null
        var onScanInvocation: ((Int) -> Unit)? = null
        private var scanCount = 0

        val recordedOperations = mutableListOf<String>()

        private val stakeBounds = RectBounds(100, 100, 300, 150)
        private val betBounds = RectBounds(100, 160, 300, 220)

        override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)

        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap {
            scanCount++
            onScanInvocation?.invoke(scanCount)

            val drifted = driftFieldBeforeLiveTapCheckTo
            val displayedText = when {
                fieldBlankOrUnreadable -> "   "
                simulateReadBackMismatch -> "999.00"
                drifted != null && recordedOperations.any { it.startsWith("SET_TEXT:") } -> drifted
                else -> currentFieldText
            }
            val stakeField = if (dropStakeField) {
                null
            } else {
                UiTarget(
                    nodeId = "stake_field_1",
                    bounds = stakeBounds,
                    text = displayedText,
                    isEditable = fieldEditable,
                    isEnabled = fieldEnabled,
                    isVisible = fieldVisible
                )
            }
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
                timestampMs = System.currentTimeMillis(),
                packageName = "com.android.chrome",
                gameName = "Aviator",
                siteUrl = "BetPawa",
                fullUrl = "https://www.betpawa.co.tz/aviator",
                platformHost = "betpawa.co.tz",
                balance = balance,
                phase = phase,
                ribbonMultipliers = ribbonMultipliers,
                lastCrashMultiplier = lastCrashMultiplier,
                stakeField = stakeField,
                betButton = betBtn,
                cancelButton = cancelBtn,
                usingHandIndex = 1,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null

        override fun findFocusedInput(): UiTarget? {
            if (dropStakeField || !fieldEditable || !fieldVisible) return null
            val drifted = driftFieldBeforeLiveTapCheckTo
            val textShown = when {
                fieldBlankOrUnreadable -> "   "
                simulateReadBackMismatch -> "999.00"
                drifted != null && recordedOperations.any { it.startsWith("SET_TEXT:") } -> drifted
                else -> currentFieldText
            }
            return UiTarget(
                nodeId = "stake_field_1",
                bounds = stakeBounds,
                text = textShown,
                isEditable = fieldEditable,
                isEnabled = fieldEnabled,
                isVisible = fieldVisible,
                isFocused = true
            )
        }

        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            if (nodeId == "bet_button_1") {
                betButtonClickedCount++
                recordedOperations.add("CLICK_BET_BUTTON:$currentFieldText")
                if (clickSucceeds && acceptBetOnClick) {
                    betAcceptedByGame = true
                    val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                    balance = balance?.let { it - staked }
                }
            }
            return clickSucceeds
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            onBeforeSetText?.invoke(text)
            recordedOperations.add("SET_TEXT:$text")
            if (setTextSucceeds) {
                currentFieldText = text
                return true
            }
            return false
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            betButtonClickedCount++
            recordedOperations.add("TAP_GESTURE:$currentFieldText@($x,$y)")
            if (clickSucceeds && acceptBetOnClick) {
                betAcceptedByGame = true
                val staked = currentFieldText.toDoubleOrNull() ?: 0.0
                balance = balance?.let { it - staked }
            }
            return clickSucceeds
        }

        override fun performGlobalBack(): Boolean = true
    }

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var platform: FakeDriverPlatform
    private lateinit var driver: AutoTouchDriver
    private lateinit var scheduler: ScanScheduler
    private lateinit var betSequence: BetSequence
    private var engineScope: CoroutineScope? = null
    private var engine: AutomationEngine? = null

    private val expected5Steps = listOf(
        "AUTHORITATIVE STAKE READ",
        "STAKE FIELD SYNCHRONIZATION",
        "STAKE READ-BACK VERIFICATION",
        "PROGRESSION VERSION VALIDATION",
        "BET BUTTON CLICK"
    )

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        platform = FakeDriverPlatform()
        driver = AutoTouchDriver(platform)
        scheduler = ScanScheduler(platform)
        betSequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            timeProvider = { System.currentTimeMillis() },
            onLog = { _, _, _ -> }
        )
    }

    @After
    fun tearDown() {
        scheduler.stopHeartbeat()
        engine?.stop("test cleanup")
        runBlocking {
            engineScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        }
        AlarmAudioController.stopAlarm(context)
        database.close()
    }

    // 1. Current base stake is synchronized before Bet.
    @Test
    fun currentBaseStakeIsSynchronizedBeforeBet() = runBlocking {
        platform.currentFieldText = "5.00"
        val baseStake = 20.0
        val saved = repository.saveAuthoritativeProgression(baseStake, 0, 0.0)

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake),
            stake = baseStake,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "BaseTest", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertTrue(result.placed)
        assertTrue(result.confirmed)
        assertEquals(baseStake, result.stakeWanted, 0.001)
        assertEquals("20.00", result.stakeReadBack)
        assertEquals("20.00", platform.currentFieldText)
        assertEquals(1, platform.betButtonClickedCount)
        assertTrue(platform.recordedOperations.contains("SET_TEXT:20.00"))
        assertEquals(expected5Steps, result.operationOrder)
        assertTrue(saved.version >= 1L)
    }

    // 2. Current recovery stake is synchronized before Bet.
    @Test
    fun currentRecoveryStakeIsSynchronizedBeforeBet() = runBlocking {
        platform.currentFieldText = "20.00"
        val baseStake = 20.0
        val recoveryStake = 80.0
        repository.saveAuthoritativeProgression(recoveryStake, consecutiveLosses = 2, recoveryDeficit = 60.0)

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake, afterLoss = AfterLossMode.DOUBLE),
            stake = recoveryStake,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "RecoveryTest", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertTrue(result.placed)
        assertEquals(80.0, result.stakeWanted, 0.001)
        assertEquals("80.00", platform.currentFieldText)
        assertEquals("80.00", result.stakeReadBack)
        assertEquals(1, platform.betButtonClickedCount)
        assertTrue(platform.recordedOperations.contains("SET_TEXT:80.00"))
        assertEquals(expected5Steps, result.operationOrder)
    }

    // 3. Old pre-edited stake cannot be used after recovery progression changes.
    @Test
    fun oldPreEditedStakeCannotBeUsedAfterRecoveryProgressionChanges() = runBlocking {
        val baseStake = 20.0
        platform.currentFieldText = "20.00"
        val initialTarget = platform.scanScreen().stakeField!!

        // Pre-edit populates verified stake cache with 20.00.
        val preEditSync = driver.synchronizeStakeField(
            sourceFunction = "AutomationEngine.maybePreEditStake",
            fieldTarget = initialTarget,
            expectedValue = 20.0,
            formattedStake = "20.00"
        )
        assertTrue(preEditSync.success)
        assertTrue(preEditSync.alreadySynced)

        // Meanwhile authoritative recovery progression advances to 40.00.
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        platform.recordedOperations.clear()

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake, afterLoss = AfterLossMode.DOUBLE),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "RecoveryOverride", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertTrue(result.placed)
        assertEquals("40.00", platform.currentFieldText)
        assertEquals(40.0, result.stakeWanted, 0.001)
        assertTrue(platform.recordedOperations.any { it == "SET_TEXT:40.00" })
        assertTrue(platform.recordedOperations.contains("CLICK_BET_BUTTON:40.00"))
        assertEquals(1, platform.betButtonClickedCount)
    }

    // 4. Stale captured stake is rejected.
    @Test
    fun staleCapturedStakeIsRejected() = runBlocking {
        val baseStake = 20.0
        // Stale field value AND stale captured parameter (20.0) when authoritative progression is 80.0.
        platform.currentFieldText = "150.00"
        repository.saveAuthoritativeProgression(80.0, consecutiveLosses = 2, recoveryDeficit = 60.0)

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake, afterLoss = AfterLossMode.DOUBLE),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "StaleReject", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertTrue(result.placed)
        assertEquals(80.0, result.stakeWanted, 0.001)
        assertEquals("80.00", platform.currentFieldText)
        assertFalse(platform.recordedOperations.contains("CLICK_BET_BUTTON:20.00"))
        assertFalse(platform.recordedOperations.contains("CLICK_BET_BUTTON:150.00"))
        assertTrue(platform.recordedOperations.contains("CLICK_BET_BUTTON:80.00"))
    }

    // 5. Progression version change during synchronization causes fresh synchronization.
    @Test
    fun progressionVersionChangeDuringSyncCausesFreshSynchronization() = runBlocking {
        val baseStake = 20.0
        repository.saveAuthoritativeProgression(20.0, consecutiveLosses = 0, recoveryDeficit = 0.0)
        var updatedMidSync = false
        platform.onBeforeSetText = { written ->
            if (written == "20.00" && !updatedMidSync) {
                updatedMidSync = true
                // Loss settles right while 20.00 is being written.
                repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
            }
        }

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake, afterLoss = AfterLossMode.DOUBLE),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "VersionBump", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertTrue(result.placed)
        assertEquals(40.0, result.stakeWanted, 0.001)
        assertEquals("40.00", platform.currentFieldText)
        assertEquals(1, platform.betButtonClickedCount)
        assertEquals(
            listOf(
                "AUTHORITATIVE STAKE READ",
                "STAKE FIELD SYNCHRONIZATION",
                "STAKE READ-BACK VERIFICATION",
                "PROGRESSION VERSION VALIDATION",
                "STAKE FIELD SYNCHRONIZATION",
                "STAKE READ-BACK VERIFICATION",
                "PROGRESSION VERSION VALIDATION",
                "BET BUTTON CLICK"
            ),
            result.operationOrder
        )
    }

    // 6. Progression version change on the final permitted attempt prevents the click.
    @Test
    fun progressionVersionChangeOnFinalAttemptPreventsBetClick() = runBlocking {
        val baseStake = 20.0
        repository.saveAuthoritativeProgression(20.0, consecutiveLosses = 0, recoveryDeficit = 0.0)
        var bumpStep = 0
        // Every time a new stake is written, progression advances to a newer version & stake —
        // including during attempt #3 (the final permitted attempt).
        platform.onBeforeSetText = { _ ->
            bumpStep++
            val nextStake = when (bumpStep) {
                1 -> 40.0
                2 -> 80.0
                else -> 160.0
            }
            repository.saveAuthoritativeProgression(nextStake, bumpStep, nextStake - baseStake)
        }

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake, afterLoss = AfterLossMode.DOUBLE),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "FinalAttemptChange", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertFalse("Bet click must be prevented when progression changes on final attempt", result.placed)
        assertEquals(0, platform.betButtonClickedCount)
        assertFalse(result.operationOrder.contains("BET BUTTON CLICK"))
        assertEquals(3, result.operationOrder.count { it == "PROGRESSION VERSION VALIDATION" })
        assertTrue(result.reason.contains("final", ignoreCase = true) || result.reason.contains("abort", ignoreCase = true))
    }

    // 7. Incorrect displayed amount prevents click.
    @Test
    fun incorrectDisplayedAmountPreventsClick() = runBlocking {
        val baseStake = 20.0
        repository.saveAuthoritativeProgression(40.0, 1, 20.0)
        platform.driftFieldBeforeLiveTapCheckTo = "999.00"

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake, afterLoss = AfterLossMode.DOUBLE),
            stake = 40.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "MismatchTest", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertFalse(result.placed)
        assertEquals(0, platform.betButtonClickedCount)
        assertFalse(result.operationOrder.contains("BET BUTTON CLICK"))
    }

    // 8. Unreadable stake field prevents click.
    @Test
    fun unreadableStakeFieldPreventsClick() = runBlocking {
        val baseStake = 20.0
        repository.saveAuthoritativeProgression(20.0, 0, 0.0)
        platform.fieldBlankOrUnreadable = true
        platform.fieldEditable = false

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "UnreadableTest", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertFalse(result.placed)
        assertEquals(0, platform.betButtonClickedCount)
        assertFalse(result.operationOrder.contains("BET BUTTON CLICK"))
    }

    // 9. Background pre-edit cannot overwrite a newer recovery stake.
    @Test
    fun backgroundPreEditCannotOverwriteNewerRecoveryStake() = runBlocking {
        val baseStake = 20.0
        repository.saveConfig(
            StrategyConfig(
                baseStake = baseStake,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5
            )
        )
        repository.saveAuthoritativeProgression(baseStake, 0, 0.0)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engineScope = scope
        val localEngine = AutomationEngine(repository, scope = scope)
        engine = localEngine
        platform.phase = GamePhase.UNKNOWN
        platform.currentFieldText = "20.00"
        localEngine.attachAccessibility(driver, scheduler)
        localEngine.start()
        // Wait for startJob completion before setting up the pre-edit hook
        localEngine.handleScreenEvent(platform.scanScreen().copy(timestampMs = 500L))
        scheduler.stopHeartbeat()

        val preEditEnteredLatch = CountDownLatch(1)
        val allowPreEditFinishLatch = CountDownLatch(1)
        platform.currentFieldText = "5.00"
        platform.onBeforeSetText = { written ->
            if (written == "20.00") {
                preEditEnteredLatch.countDown()
                allowPreEditFinishLatch.await(1500, TimeUnit.MILLISECONDS)
            }
        }

        // Idle IN_FLIGHT scan triggers background pre-edit for 20.00.
        platform.phase = GamePhase.IN_FLIGHT
        localEngine.handleScreenEvent(
            platform.scanScreen().copy(
                timestampMs = 1000L,
                phase = GamePhase.IN_FLIGHT,
                liveMultiplier = 1.40,
                betButton = UiTarget(
                    nodeId = "bet_button_1",
                    bounds = RectBounds(100, 160, 300, 220),
                    text = "BET",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            )
        )
        assertTrue("Background pre-edit must start", preEditEnteredLatch.await(2, TimeUnit.SECONDS))

        // Recovery progression updates to 40.00 while pre-edit is executing.
        repository.saveAuthoritativeProgression(40.0, consecutiveLosses = 1, recoveryDeficit = 20.0)
        allowPreEditFinishLatch.countDown()

        // New BETTING_OPEN signal triggers real engine bet path.
        platform.phase = GamePhase.BETTING_OPEN
        localEngine.handleScreenEvent(platform.scanScreen().copy(timestampMs = 2000L))

        assertEquals(1, platform.betButtonClickedCount)
        assertEquals("40.00", platform.currentFieldText)
        assertTrue(platform.recordedOperations.contains("CLICK_BET_BUTTON:40.00"))
        assertFalse(platform.recordedOperations.contains("CLICK_BET_BUTTON:20.00"))
    }

    // 10. Every Bet click is preceded by successful stake verification.
    @Test
    fun everyBetClickIsPrecededBySuccessfulStakeVerification() = runBlocking {
        val baseStake = 20.0
        repository.saveAuthoritativeProgression(40.0, 1, 20.0)
        platform.currentFieldText = "10.00"

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake, afterLoss = AfterLossMode.DOUBLE),
            stake = 40.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "OrderCheck", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertTrue(result.placed)
        val syncIdx = result.operationOrder.indexOf("STAKE FIELD SYNCHRONIZATION")
        val verifyIdx = result.operationOrder.indexOf("STAKE READ-BACK VERIFICATION")
        val versionIdx = result.operationOrder.indexOf("PROGRESSION VERSION VALIDATION")
        val clickIdx = result.operationOrder.indexOf("BET BUTTON CLICK")
        assertTrue(syncIdx in 0 until verifyIdx)
        assertTrue(verifyIdx in 0 until versionIdx)
        assertTrue(versionIdx in 0 until clickIdx)
    }

    // 11. Repeated synchronization failure safely aborts the bet.
    @Test
    fun repeatedSynchronizationFailureSafelyAbortsBet() = runBlocking {
        val baseStake = 20.0
        repository.saveAuthoritativeProgression(20.0, 0, 0.0)
        platform.setTextSucceeds = false
        platform.fieldEditable = false

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "AbortTest", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertFalse(result.placed)
        assertEquals(0, platform.betButtonClickedCount)
        assertFalse(result.operationOrder.contains("BET BUTTON CLICK"))
    }

    // 12. Successful synchronization allows exactly one intended Bet click.
    @Test
    fun successfulSynchronizationAllowsExactlyOneIntendedBetClick() = runBlocking {
        val baseStake = 20.0
        repository.saveAuthoritativeProgression(20.0, 0, 0.0)

        val result = betSequence.execute(
            config = StrategyConfig(baseStake = baseStake),
            stake = 20.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "SingleClickTest", reason = "Matched"),
            authoritativeProgressionProvider = { repository.getAuthoritativeProgression(baseStake) }
        )

        assertTrue(result.placed)
        assertEquals(1, platform.betButtonClickedCount)
        assertEquals(1, result.operationOrder.count { it == "BET BUTTON CLICK" })
    }
}
