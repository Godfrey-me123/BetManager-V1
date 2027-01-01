package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AcoChipState
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutoCashOutVerificationManager
import com.example.data.engine.AutomationEngine
import com.example.data.engine.EngineUiState
import com.example.data.engine.UiPresentationMapper
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.service.AutoTouchDriver
import com.example.service.ClickOutcome
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Locale

/**
 * Regression coverage for:
 *  - persistent Game Auto Cash Out (ACO) monitoring / automatic resume,
 *  - truthful ACO enabled / verified / READY status,
 *  - centralized keyboard dismissal (one Back per IME event, never without an IME),
 *  - keyboard dismissal after every successful stake edit (accessibility and touch paths),
 *  - single-shot recovery navigation that requires fresh screen evidence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AcoPersistenceAndKeyboardFreshTest {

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

    // ---------------------------------------------------------------------------------------------
    // Fake platform: game visibility, ACO controls, IME state and keypad are all controllable.
    // ---------------------------------------------------------------------------------------------
    private class AcoKeyboardPlatform(
        @Volatile var gameVisible: Boolean = true,
        @Volatile var imeVisible: Boolean = false,
        @Volatile var acoSwitchOn: Boolean = true,
        @Volatile var acoTarget: Double? = 2.0,
        @Volatile var stakeText: String = "10.00",
        @Volatile var setTextSupported: Boolean = true,
        var closeImeOnBack: Boolean = true
    ) : DriverPlatform {
        override val ownPackageName: String = "com.example"
        @Volatile var nowMs: Long = 30_000L
        @Volatile var backCalls: Int = 0
        @Volatile var acoSwitchClicks: Int = 0
        @Volatile var acoTargetEdits: Int = 0
        @Volatile var focusNodeId: String = ""
        @Volatile var imePollsUntilClosed: Int = 0

        private fun betTarget() = UiTarget(
            nodeId = "btn_bet",
            bounds = RectBounds(500, 1200, 900, 1360),
            text = "BET $stakeText",
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        private fun stakeTarget() = UiTarget(
            nodeId = "et_stake",
            bounds = RectBounds(100, 1200, 460, 1340),
            text = stakeText,
            isEditable = true,
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        private fun switchTarget() = UiTarget(
            nodeId = "aco_sw",
            bounds = RectBounds(700, 860, 820, 920),
            text = "Auto Cash Out",
            contentDescription = "Auto Cash Out",
            isCheckable = true,
            isChecked = acoSwitchOn,
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        private fun acoFieldTarget() = UiTarget(
            nodeId = "aco_target",
            bounds = RectBounds(540, 860, 680, 920),
            text = acoTarget?.let { String.format(Locale.US, "%.2f", it) }.orEmpty(),
            isEditable = true,
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        override fun scanScreen(): ScreenMap {
            if (!gameVisible) {
                return ScreenMap(
                    timestampMs = nowMs,
                    packageName = "com.other.launcher",
                    gameName = "",
                    phase = GamePhase.UNKNOWN,
                    hasImeWindow = imeVisible
                )
            }
            return ScreenMap(
                timestampMs = nowMs,
                packageName = "com.betpawa.app",
                gameName = "Aviator",
                balance = 1000.0,
                phase = GamePhase.BETTING_OPEN,
                betButton = betTarget(),
                stakeField = stakeTarget(),
                autoCashOutSwitchTarget = switchTarget(),
                autoCashOutTargetField = acoFieldTarget(),
                autoCashOutState = if (acoSwitchOn) SwitchState.ON else SwitchState.OFF,
                autoCashOutTarget = acoTarget,
                usingHandIndex = 1,
                panelCount = 1,
                hasImeWindow = imeVisible,
                viewportBounds = RectBounds(0, 0, 1080, 1920)
            )
        }

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = when {
            query == "aco_target" || query.contains("aco_value", ignoreCase = true) -> acoFieldTarget()
            editableOnly -> stakeTarget()
            else -> betTarget()
        }

        override fun findFocusedInput(): UiTarget? = when (focusNodeId) {
            "et_stake" -> stakeTarget()
            "aco_target" -> acoFieldTarget()
            else -> null
        }

        override fun refreshNode(
            nodeId: String,
            expectedBounds: RectBounds?,
            preferredViewId: String?
        ): UiTarget? = when (nodeId) {
            "et_stake" -> stakeTarget()
            "aco_target" -> acoFieldTarget()
            "aco_sw" -> switchTarget()
            else -> betTarget()
        }

        override fun hasImeWindow(): Boolean {
            if (imePollsUntilClosed > 0) {
                imePollsUntilClosed--
                if (imePollsUntilClosed == 0) {
                    imeVisible = false
                }
            }
            return imeVisible
        }

        override fun performFocus(nodeId: String): Boolean {
            focusNodeId = nodeId
            return true
        }

        override fun performNodeClick(nodeId: String): Boolean {
            when (nodeId) {
                "aco_sw" -> {
                    acoSwitchClicks++
                    acoSwitchOn = !acoSwitchOn
                }
                "et_stake" -> {
                    focusNodeId = "et_stake"
                    imeVisible = true
                }
                "aco_target" -> {
                    focusNodeId = "aco_target"
                    imeVisible = true
                }
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            if (!setTextSupported) return false
            return when (nodeId) {
                "et_stake" -> {
                    stakeText = text
                    if (imeVisible.not()) imeVisible = true
                    true
                }
                "aco_target" -> {
                    acoTarget = text.toDoubleOrNull()
                    acoTargetEdits++
                    imeVisible = true
                    true
                }
                else -> false
            }
        }

        override fun findImeKeyTargets(): List<UiTarget> {
            val keys = mutableListOf<UiTarget>()
            var x = 0
            ('0'..'9').forEach { ch ->
                keys += UiTarget(
                    nodeId = "ime_$ch",
                    bounds = RectBounds(x, 1500, x + 90, 1640),
                    text = ch.toString(),
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
                x += 100
            }
            keys += UiTarget(
                nodeId = "ime_dot",
                bounds = RectBounds(x, 1500, x + 90, 1640),
                text = ".",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
            x += 100
            keys += UiTarget(
                nodeId = "ime_done",
                bounds = RectBounds(x, 1500, x + 90, 1640),
                text = "done",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
            keys += UiTarget(
                nodeId = "ime_backspace",
                bounds = RectBounds(x, 1700, x + 90, 1840),
                text = "⌫",
                contentDescription = "backspace",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
            return keys
        }

        override suspend fun clickImeKey(keyTarget: UiTarget): Boolean {
            when (keyTarget.nodeId) {
                "ime_backspace" -> stakeText = ""
                "ime_done" -> Unit
                else -> stakeText = stakeText + keyTarget.text
            }
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            val stake = stakeTarget().bounds
            if (stake.containsPoint(x, y)) {
                focusNodeId = "et_stake"
                imeVisible = true
                return true
            }
            val aco = acoFieldTarget().bounds
            if (aco.containsPoint(x, y)) {
                focusNodeId = "aco_target"
                imeVisible = true
                return true
            }
            val sw = switchTarget().bounds
            if (sw.containsPoint(x, y)) {
                acoSwitchClicks++
                acoSwitchOn = !acoSwitchOn
                return true
            }
            return true
        }

        override fun performGlobalBack(): Boolean {
            backCalls++
            if (closeImeOnBack) {
                imeVisible = false
                imePollsUntilClosed = 0
            }
            return true
        }

        override fun currentTimeMs(): Long = nowMs
    }

    private suspend fun saveConfig(acoEnabled: Boolean, acoTarget: Double = 2.0) {
        repository.ensureInitialized()
        repository.saveConfig(
            StrategyConfig(
                baseStake = 20.0,
                afterLoss = AfterLossMode.DOUBLE,
                stopAfterLosses = 5,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                autoBalanceBaseStakeEnabled = false,
                minStake = 1.0,
                maxStake = 1000.0,
                gameAutoCashOutEnabled = acoEnabled,
                gameAutoCashOutTarget = acoTarget
            )
        )
    }

    private suspend fun attach(
        platform: AcoKeyboardPlatform,
        scanDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined
    ): Triple<AutomationEngine, AutoTouchDriver, ScanScheduler> {
        val driver = AutoTouchDriver(platform)
        val scheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = scanDispatcher,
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

    @Suppress("UNCHECKED_CAST")
    private fun forceRunning(engine: AutomationEngine) {
        val stateFlow = ReflectionHelpers.getField<kotlinx.coroutines.flow.MutableStateFlow<EngineUiState>>(engine, "_state")
        stateFlow.value = stateFlow.value.copy(isRunning = true)
    }

    private fun acoMap(platform: AcoKeyboardPlatform): ScreenMap = platform.scanScreen()

    // ---------------------------------------------------------------------------------------------
    // 1. ACO persistence
    // ---------------------------------------------------------------------------------------------

    @Test
    fun acoMonitor_survivesRepeatedAbsentScans_andResumesWhenGameReturns_withoutRestart() = runBlocking {
        saveConfig(acoEnabled = true, acoTarget = 2.0)
        val platform = AcoKeyboardPlatform(gameVisible = false, acoSwitchOn = true, acoTarget = 2.0)
        val (engine, _, _) = attach(platform)

        engine.onAccessibilityConnectedAcoCheck()
        withTimeout(4_000L) {
            while (!engine.isAcoMonitorSuspended()) delay(25L)
        }
        assertTrue("Monitor must stay alive while the game is absent", engine.isAcoMonitorActive())
        assertNotEquals(
            "ACO must never be reported READY while the game is not visible",
            AutoCashOutConfigStatus.READY,
            engine.state.value.gameAutoCashOutStatus
        )

        // Let several absent monitor iterations run (far past the old 2-scan stop threshold).
        delay(200L)
        assertTrue("Monitor must still be the sole owner after repeated absence", engine.isAcoMonitorActive())

        // Game returns -> monitor resumes setup automatically with no restart / manual start.
        platform.gameVisible = true
        withTimeout(10_000L) {
            while (engine.isAcoMonitorSuspended()) delay(25L)
        }
        assertTrue("Monitor must remain active after resume", engine.isAcoMonitorActive())
        withTimeout(6_000L) {
            while (!engine.state.value.gameAutoCashOutVerifiedReady) delay(25L)
        }
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
    }

    @Test
    fun acoSwitchOnWithCorrectTarget_reportsReady_withoutTappingOrEditing() = runBlocking {
        saveConfig(acoEnabled = true, acoTarget = 2.0)
        val platform = AcoKeyboardPlatform(gameVisible = true, acoSwitchOn = true, acoTarget = 2.0)
        val (engine, _, _) = attach(platform)

        val ready = engine.runAcoMonitorIterationForTest()

        assertTrue("Fresh ON + matching target scan must report READY", ready)
        assertEquals("Switch already ON must not be toggled", 0, platform.acoSwitchClicks)
        assertEquals("Verified target must not be rewritten", 0, platform.acoTargetEdits)
        assertTrue(engine.state.value.gameAutoCashOutVerifiedReady)
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(SwitchState.ON, engine.state.value.gameAutoCashOutState)
    }

    @Test
    fun acoSwitchOff_triggersSetupAndVerification_togglingSwitchOnce() = runBlocking {
        saveConfig(acoEnabled = true, acoTarget = 2.0)
        val platform = AcoKeyboardPlatform(gameVisible = true, acoSwitchOn = false, acoTarget = 2.0)
        val (engine, _, _) = attach(platform)

        val ready = engine.runAcoMonitorIterationForTest()

        assertTrue("Switch OFF must trigger configuration and end verified READY", ready)
        assertEquals("Switch must be toggled exactly once", 1, platform.acoSwitchClicks)
        assertTrue(platform.acoSwitchOn)
        assertTrue(engine.state.value.gameAutoCashOutVerifiedReady)
        assertEquals(SwitchState.ON, engine.state.value.gameAutoCashOutState)
    }

    @Test
    fun acoSwitchOnWithWrongTarget_updatesTargetAndVerifies_withoutTogglingSwitch() = runBlocking {
        saveConfig(acoEnabled = true, acoTarget = 2.0)
        val platform = AcoKeyboardPlatform(gameVisible = true, acoSwitchOn = true, acoTarget = 3.0)
        val (engine, _, _) = attach(platform)

        // Truthfulness before any setup: ON with a wrong target is never READY.
        val manager = AutoCashOutVerificationManager()
        val before = manager.evaluateLiveScan(
            config = repository.getConfig(),
            scan = acoMap(platform),
            sessionGeneration = 1L
        )
        assertNotEquals(AutoCashOutConfigStatus.READY, before.snapshot.status)
        assertFalse(before.isReadyToBet)
        assertNull(before.snapshot.verifiedTarget)

        val ready = engine.runAcoMonitorIterationForTest()

        assertTrue("Wrong target must be updated and verified", ready)
        assertEquals("Already-ON switch must not be toggled", 0, platform.acoSwitchClicks)
        assertEquals(2.0, platform.acoTarget ?: 0.0, 0.001)
        assertEquals(2.0, engine.state.value.gameAutoCashOutVerifiedTarget ?: 0.0, 0.001)
        assertTrue(engine.state.value.gameAutoCashOutVerifiedReady)
    }

    // ---------------------------------------------------------------------------------------------
    // 2. Truthful ACO chip/status mapping
    // ---------------------------------------------------------------------------------------------

    @Test
    fun acoChip_neverReadyWithoutVerifiedSwitchOnAndMatchingTarget() {
        val unreadableSwitch = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.READY,
            switchState = SwitchState.UNREADABLE,
            requestedTarget = 2.0,
            verifiedTarget = 2.0
        )
        assertNotEquals(AcoChipState.READY, unreadableSwitch.state)

        val unverifiedTarget = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.READY,
            switchState = SwitchState.ON,
            requestedTarget = 2.0,
            verifiedTarget = null
        )
        assertNotEquals(AcoChipState.READY, unverifiedTarget.state)

        val wrongTarget = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.READY,
            switchState = SwitchState.ON,
            requestedTarget = 2.0,
            verifiedTarget = 3.5
        )
        assertNotEquals(AcoChipState.READY, wrongTarget.state)

        val intermediate = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.TARGET_VERIFIED,
            switchState = SwitchState.ON,
            requestedTarget = 2.0,
            verifiedTarget = 2.0
        )
        assertNotEquals("TARGET_VERIFIED is intermediate, not Ready", AcoChipState.READY, intermediate.state)

        val verified = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.READY,
            switchState = SwitchState.ON,
            requestedTarget = 2.0,
            verifiedTarget = 2.0
        )
        assertEquals(AcoChipState.READY, verified.state)
        assertTrue(verified.chipText.contains("2.00"))
    }

    @Test
    fun acoEvaluation_switchOffOrUnreadable_isNeverReadyToBet() {
        val manager = AutoCashOutVerificationManager()
        val config = StrategyConfig(
            baseStake = 20.0,
            gameAutoCashOutEnabled = true,
            gameAutoCashOutTarget = 2.0
        )
        val platform = AcoKeyboardPlatform(gameVisible = true, acoSwitchOn = false, acoTarget = 2.0)
        val offResult = manager.evaluateLiveScan(config = config, scan = acoMap(platform), sessionGeneration = 3L)
        assertNotEquals(AutoCashOutConfigStatus.READY, offResult.snapshot.status)
        assertFalse(offResult.isReadyToBet)

        val unreadable = acoMap(platform).copy(autoCashOutState = SwitchState.UNREADABLE)
        val unreadableResult = manager.evaluateLiveScan(config = config, scan = unreadable, sessionGeneration = 3L)
        assertNotEquals(AutoCashOutConfigStatus.READY, unreadableResult.snapshot.status)
        assertFalse(unreadableResult.isReadyToBet)
    }

    // ---------------------------------------------------------------------------------------------
    // 3. Keyboard dismissal after stake editing (no pattern required)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun accessibilityStakeEdit_dismissesKeyboardImmediately_evenWithoutPatternQualification() = runBlocking {
        saveConfig(acoEnabled = false)
        val platform = AcoKeyboardPlatform(
            gameVisible = true,
            imeVisible = false,
            stakeText = "10.00",
            setTextSupported = true
        )
        val (engine, driver, _) = attach(platform)
        forceRunning(engine)
        assertEquals(com.example.data.engine.BetLifecycleState.WAITING_FOR_SIGNAL, engine.state.value.betLifecycleState)

        val closed = engine.runProactiveStakePreEditForTest(acoMap(platform))

        assertTrue("Keyboard must be dismissed after a successful accessibility stake edit", closed)
        assertFalse(platform.imeVisible)
        assertEquals("Exactly one Back for one keyboard-open event", 1, platform.backCalls)
        assertEquals("20.00", platform.stakeText)
        assertFalse(driver.hasImeWindow())
    }

    @Test
    fun touchStakeEdit_alsoDismissesKeyboardImmediately() = runBlocking {
        saveConfig(acoEnabled = false)
        val platform = AcoKeyboardPlatform(
            gameVisible = true,
            imeVisible = false,
            stakeText = "",
            setTextSupported = false // forces the touch + IME keypad editing path
        )
        val (engine, driver, _) = attach(platform)
        forceRunning(engine)

        val closed = engine.runProactiveStakePreEditForTest(acoMap(platform))

        assertTrue("Keyboard must be dismissed after a successful touch-based stake edit", closed)
        assertFalse(platform.imeVisible)
        assertEquals("Exactly one Back for one keyboard-open event", 1, platform.backCalls)
        assertEquals("20.00", platform.stakeText)
        assertFalse(driver.hasImeWindow())
    }

    // ---------------------------------------------------------------------------------------------
    // 4. Centralized, idempotent keyboard dismissal
    // ---------------------------------------------------------------------------------------------

    @Test
    fun simultaneousDismissRequests_dispatchOnlyOneBack_forTheSameImeEvent() = runBlocking {
        val platform = AcoKeyboardPlatform(gameVisible = true, imeVisible = true, closeImeOnBack = false)
        platform.imePollsUntilClosed = 10 // IME closes only after several live polls, like an animation
        val driver = AutoTouchDriver(platform)

        val results = kotlinx.coroutines.coroutineScope {
            listOf("caller.a", "caller.b", "caller.c").map { caller ->
                async { driver.dismissKeyboardOnce(sourceFunction = caller, timeoutMs = 800L) }
            }.awaitAll()
        }

        assertEquals("Concurrent requests must dispatch only ONE Back", 1, platform.backCalls)
        assertTrue("All callers must observe the IME closed", results.all { it.closed })
        assertTrue("Only one caller may own the Back dispatch", results.count { it.backDispatched } <= 1)
    }

    @Test
    fun noBackDispatched_whenKeyboardAlreadyClosed() = runBlocking {
        val platform = AcoKeyboardPlatform(gameVisible = true, imeVisible = false)
        val driver = AutoTouchDriver(platform)

        val result = driver.dismissKeyboardOnce("test.closed")

        assertTrue(result.closed)
        assertFalse(result.imeWasVisible)
        assertFalse(result.backDispatched)
        assertEquals(0, platform.backCalls)

        val guarded = driver.performGlobalBack("test.guarded")
        assertEquals(ClickOutcome.REFUSED_DISABLED, guarded.outcome)
        assertEquals(0, platform.backCalls)
    }

    @Test
    fun dismissal_neverDispatchesSecondBackAfterImeCloses() = runBlocking {
        val platform = AcoKeyboardPlatform(gameVisible = true, imeVisible = true, closeImeOnBack = true)
        val driver = AutoTouchDriver(platform)

        val first = driver.dismissKeyboardOnce("test.first", timeoutMs = 300L)
        val second = driver.dismissKeyboardOnce("test.second", timeoutMs = 300L)

        assertTrue(first.closed)
        assertTrue(first.backDispatched)
        assertTrue(second.closed)
        assertFalse("No Back may be sent once the keyboard is closed", second.backDispatched)
        assertEquals("Total Back count must stay at one", 1, platform.backCalls)
    }

    // ---------------------------------------------------------------------------------------------
    // 5. Recovery navigation: explicit, single-shot, evidence-gated
    // ---------------------------------------------------------------------------------------------

    @Test
    fun recoveryBack_isBlockedByOpenKeyboard_andRequiresFreshEvidenceToRepeat() = runBlocking {
        val platform = AcoKeyboardPlatform(gameVisible = true, imeVisible = true, closeImeOnBack = true)
        val driver = AutoTouchDriver(platform)

        // Keyboard open: recovery navigation must not run (and must not close the keyboard for us).
        val blocked = driver.performRecoveryBack(
            sourceFunction = "test.recovery",
            attemptId = "attempt-1",
            screenIdentity = "com.betpawa.app:Aviator",
            freshEvidenceAtMs = 1_000L
        )
        assertEquals(ClickOutcome.REFUSED_DISABLED, blocked.outcome)
        assertEquals("No Back may be dispatched while the IME is visible", 0, platform.backCalls)

        // Keyboard closed by the authoritative dismissal first (one Back).
        val dismissed = driver.dismissKeyboardOnce("test.dismiss", timeoutMs = 300L)
        assertTrue(dismissed.closed)
        assertEquals(1, platform.backCalls)

        val firstRecovery = driver.performRecoveryBack(
            sourceFunction = "test.recovery",
            attemptId = "attempt-1",
            screenIdentity = "com.betpawa.app:Aviator",
            freshEvidenceAtMs = 2_000L
        )
        assertTrue(firstRecovery.isProceedable)
        assertEquals(2, platform.backCalls)

        // Same attempt id must never repeat.
        val duplicate = driver.performRecoveryBack(
            sourceFunction = "test.recovery",
            attemptId = "attempt-1",
            screenIdentity = "com.betpawa.app:Aviator",
            freshEvidenceAtMs = 5_000L
        )
        assertEquals(ClickOutcome.REFUSED_DISABLED, duplicate.outcome)
        assertEquals(2, platform.backCalls)

        // New attempt id but evidence older than the previous Back must not repeat.
        val staleEvidence = driver.performRecoveryBack(
            sourceFunction = "test.recovery",
            attemptId = "attempt-2",
            screenIdentity = "com.betpawa.app:Aviator",
            freshEvidenceAtMs = 1_500L
        )
        assertEquals(ClickOutcome.REFUSED_DISABLED, staleEvidence.outcome)
        assertEquals(2, platform.backCalls)

        // Fresh evidence after the previous Back allows exactly one more action.
        val freshEvidence = driver.performRecoveryBack(
            sourceFunction = "test.recovery",
            attemptId = "attempt-3",
            screenIdentity = "com.betpawa.app:Aviator",
            freshEvidenceAtMs = 6_000L
        )
        assertTrue(freshEvidence.isProceedable)
        assertEquals(3, platform.backCalls)
    }
}
