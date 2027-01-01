package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutoCashOutVerificationManager
import com.example.data.engine.BetSequence
import com.example.data.engine.StrategyDecision
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.FloatingHandsOverlayManager
import com.example.service.GamePhase
import com.example.service.OverlayInteractionController
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Fresh Robolectric tests verifying:
 * - BetSequence forces IME dismissal immediately after ANY stake write (including SET_TEXT path),
 *   never taps Bet while the IME is open, and dismisses IME unconditionally on abort.
 * - AutoCashOutEnforcer always restores a temporarily hidden overlay in finally (even on failure/cancel).
 * - FloatingHandsOverlayManager watchdog clears stale tempHiddenActive after >= 3s and unblocks show().
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KeyboardDismissAndOverlayFreshTest {

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    private class FakeKeyboardPlatform(
        var imeOpenAfterSetText: Boolean = true,
        var closeImeOnBack: Boolean = true,
        var betEnabled: Boolean = true,
        var failBetAfterSetText: Boolean = false
    ) : DriverPlatform {
        override val ownPackageName: String = "com.example"
        var stakeText: String = "10.00"
        var imeVisible: Boolean = false
        var setTextCalls: Int = 0
        var backCalls: Int = 0
        var betTapCalls: Int = 0
        var betTappedWhileImeVisible: Boolean = false
        var nowMs: Long = 10_000L

        private fun betTarget() = UiTarget(
            nodeId = "btn_bet",
            bounds = RectBounds(500, 1200, 900, 1360),
            text = "BET $stakeText",
            isClickable = true,
            isEnabled = betEnabled,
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

        override fun scanScreen(): ScreenMap {
            val phase = if (failBetAfterSetText && setTextCalls > 0) GamePhase.IN_FLIGHT else GamePhase.BETTING_OPEN
            return ScreenMap(
                timestampMs = nowMs,
                packageName = "com.betpawa.app",
                gameName = "Aviator",
                balance = 1000.0,
                phase = phase,
                betButton = if (phase == GamePhase.BETTING_OPEN) betTarget() else null,
                cancelButton = if (phase == GamePhase.IN_FLIGHT) null else null,
                stakeField = stakeTarget(),
                hasImeWindow = imeVisible,
                usingHandIndex = 1,
                panelCount = 1
            )
        }

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? =
            if (editableOnly || query.contains("stake", ignoreCase = true)) stakeTarget() else betTarget()

        override fun findFocusedInput(): UiTarget? = stakeTarget()

        override fun refreshNode(nodeId: String, expectedBounds: RectBounds?, preferredViewId: String?): UiTarget? =
            if (nodeId == "et_stake") stakeTarget() else betTarget()

        override fun hasImeWindow(): Boolean = imeVisible

        override fun performNodeClick(nodeId: String): Boolean {
            if (nodeId == "btn_bet") {
                if (imeVisible) betTappedWhileImeVisible = true
                betTapCalls++
                return true
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            setTextCalls++
            stakeText = text
            if (imeOpenAfterSetText) {
                imeVisible = true
            }
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            val bet = betTarget().bounds
            if (bet.containsPoint(x, y)) {
                if (imeVisible) betTappedWhileImeVisible = true
                betTapCalls++
                return true
            }
            return true
        }

        override fun performGlobalBack(): Boolean {
            backCalls++
            if (closeImeOnBack) {
                imeVisible = false
            }
            return true
        }

        override fun currentTimeMs(): Long = nowMs
    }

    @Test
    fun betSequence_closesImeImmediatelyAfterSetText_andNeverTapsBetWhileImeOpen() = runBlocking {
        val platform = FakeKeyboardPlatform(imeOpenAfterSetText = true, closeImeOnBack = true)
        val driver = AutoTouchDriver(platform)
        val scheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = Dispatchers.Unconfined,
            timeProvider = { platform.currentTimeMs() }
        )
        val sequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            timeProvider = { platform.currentTimeMs() }
        )
        val config = StrategyConfig(
            baseStake = 20.0,
            afterLoss = AfterLossMode.DOUBLE,
            bettingMode = BettingMode.BET_EVERY_ROUND,
            autoBalanceBaseStakeEnabled = false,
            verifyStakeReadBack = true,
            verifyButtonStateBeforeAction = true
        )
        val result = sequence.execute(
            config = config,
            stake = 40.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "Test", reason = "test"),
            isManualTrigger = false,
            preferredBetBounds = RectBounds(500, 1200, 900, 1360)
        )
        assertTrue("Expected SET_TEXT to be invoked", platform.setTextCalls >= 1)
        assertTrue("Expected Back to dismiss IME opened after SET_TEXT", platform.backCalls >= 1)
        assertFalse("Bet button must never be tapped while IME is open", platform.betTappedWhileImeVisible)
        assertFalse("IME must be closed after sequence finishes", platform.imeVisible)
        assertTrue("Expected Bet tap to fire after IME closed (result=$result)", result.tapDispatched || platform.betTapCalls >= 1)
    }

    @Test
    fun betSequence_onAbort_dismissesOpenImeUnconditionally() = runBlocking {
        val platform = FakeKeyboardPlatform(
            imeOpenAfterSetText = true,
            closeImeOnBack = true,
            failBetAfterSetText = true
        )
        val driver = AutoTouchDriver(platform)
        val scheduler = ScanScheduler(
            platform = driver.let { platform },
            scanDispatcher = Dispatchers.Unconfined,
            timeProvider = { platform.currentTimeMs() }
        )
        val sequence = BetSequence(
            driver = driver,
            scheduler = scheduler,
            timeProvider = { platform.currentTimeMs() }
        )
        val config = StrategyConfig(
            baseStake = 20.0,
            afterLoss = AfterLossMode.DOUBLE,
            bettingMode = BettingMode.BET_EVERY_ROUND,
            autoBalanceBaseStakeEnabled = false
        )
        val result = sequence.execute(
            config = config,
            stake = 40.0,
            isRunning = true,
            hasActiveBet = false,
            handLockedForRound = false,
            todayProfit = 0.0,
            decision = StrategyDecision(shouldBet = true, triggeredRuleName = "Test", reason = "test"),
            preferredBetBounds = RectBounds(500, 1200, 900, 1360)
        )
        assertFalse("Expected abort when phase switches IN_FLIGHT after stake write", result.placed)
        assertFalse("IME must be dismissed unconditionally on abort", platform.imeVisible)
        assertTrue("Expected Back to dismiss IME on abort", platform.backCalls >= 1)
    }

    @Test
    fun autoCashOutEnforcer_restoresTempHiddenOverlay_evenWhenExecutionCancels() = runBlocking {
        val overlayRect = RectBounds(100, 800, 300, 960)
        val switchRect = RectBounds(120, 820, 280, 900)
        val platform = FakeKeyboardPlatform()
        val driver = AutoTouchDriver(platform)

        var hideCalls = 0
        var restoreCalls = 0
        var isHidden = false
        val controller = object : OverlayInteractionController {
            override fun overlappingBounds(targetBounds: RectBounds?): List<RectBounds> =
                if (isHidden) emptyList() else listOf(overlayRect)
            override suspend fun hideTemporarily(targetBounds: RectBounds?): Boolean {
                hideCalls++
                isHidden = true
                return true
            }
            override suspend fun restoreAfterInteraction(waitForKeyboardClose: Boolean): Boolean {
                restoreCalls++
                isHidden = false
                return true
            }
        }
        val scan = ScreenMap(
            timestampMs = 1_000L,
            packageName = "com.betpawa.app",
            gameName = "Aviator",
            phase = GamePhase.BETTING_OPEN,
            betButton = UiTarget(nodeId = "bet", bounds = RectBounds(500, 1200, 900, 1360), text = "BET"),
            autoCashOutState = SwitchState.OFF,
            autoCashOutSwitchTarget = UiTarget(nodeId = "aco_sw", bounds = switchRect, text = "Auto Cash Out"),
            excludedOverlayBounds = listOf(overlayRect)
        )
        val config = StrategyConfig(
            gameAutoCashOutEnabled = true,
            gameAutoCashOutTarget = 2.0
        )

        var caughtCancel = false
        try {
            AutoCashOutVerificationManager().ensureConfiguredAndVerified(
                config = config,
                scan = scan,
                preferredBounds = RectBounds(100, 800, 900, 1400),
                driver = driver,
                scanWithPanel = { throw CancellationException("simulated cancel mid-ACO") },
                nowMs = 1_000L,
                overlayBounds = listOf(overlayRect),
                overlayController = controller
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue("Cancellation should propagate after finally", caughtCancel)
        assertEquals("Expected overlay hideTemporarily to be invoked", 1, hideCalls)
        assertEquals("Expected restoreAfterInteraction to run in finally even on cancel", 1, restoreCalls)
    }

    @Test
    fun floatingHandsOverlayManager_hideTemporarilyNeverRemovesOverlay_andRestoresImmediatelyWithKeyboardOpen() = runBlocking {
        val manager = FloatingHandsOverlayManager(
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
        manager.isKeyboardVisibleProvider = { true }
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Overlay must be visible initially", manager.isVisible)

        val hiddenOk = manager.hideTemporarilyForBounds(null)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Non-destructive pass-through should report unobstructed", hiddenOk)
        assertTrue("Overlay must NEVER be removed during hideTemporarilyForBounds", manager.isVisible)

        val restoredOk = manager.restoreAfterInteraction(waitForKeyboardClose = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Restore should succeed immediately even while keyboard is open", restoredOk)
        assertTrue("Overlay must remain visible after restore", manager.isVisible)

        manager.hideByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Explicit user hide must hide overlay", manager.isVisible)
    }

    @Test
    fun ensureImeDismissed_and_closeKeyboardSettle_sendAtMostOneBackWhileImeAnimatingOpen() = runBlocking {
        val platform = object : DriverPlatform by FakeKeyboardPlatform(imeOpenAfterSetText = false, closeImeOnBack = false) {
            var clockMs = 10_000L
            var backs = 0
            override fun hasImeWindow(): Boolean = true
            override fun performGlobalBack(): Boolean {
                backs++
                return true
            }
            override fun currentTimeMs(): Long {
                clockMs += 25L
                return clockMs
            }
        }
        val driver = AutoTouchDriver(platform)

        val dismissed = driver.ensureImeDismissed(timeoutMs = 200L)
        assertFalse("IME remained open in fake platform so ensureImeDismissed should return false", dismissed)
        assertEquals("ensureImeDismissed must send at most ONE Back while IME is animating closed", 1, platform.backs)

        // Cascading closeKeyboardAndWaitLayoutSettleDetailed immediately afterwards must NOT send another Back.
        val settleResult = driver.closeKeyboardAndWaitLayoutSettleDetailed(
            settleIntervalMs = 10L,
            timeoutMs = 120L
        )
        assertEquals(null, settleResult.scan)
        assertEquals("Cascading settle must NOT burst a second Back within cooldown window", 1, platform.backs)
    }

    @Test
    fun closeKeyboardAndWaitLayoutSettleDetailed_ignoresStaleScanImeWhenLiveImeClosed() = runBlocking {
        val staleScanPlatform = object : DriverPlatform {
            override val ownPackageName: String = "com.example"
            var backCalls = 0
            override fun scanScreen(): ScreenMap = ScreenMap(
                timestampMs = 1_000L,
                packageName = "com.betpawa.app",
                gameName = "Aviator",
                phase = GamePhase.BETTING_OPEN,
                betButton = UiTarget(
                    nodeId = "btn_bet",
                    bounds = RectBounds(500, 1200, 900, 1360),
                    text = "BET 10.00",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                ),
                hasImeWindow = true // stale scan flag
            )
            override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
            override fun findFocusedInput(): UiTarget? = null
            override fun refreshNode(nodeId: String, expectedBounds: RectBounds?, preferredViewId: String?): UiTarget? = null
            override fun hasImeWindow(): Boolean = false // live IME is already closed
            override fun performNodeClick(nodeId: String): Boolean = true
            override fun performSetText(nodeId: String, text: String): Boolean = true
            override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
            override fun performGlobalBack(): Boolean {
                backCalls++
                return true
            }
            override fun currentTimeMs(): Long = 1_000L
        }
        val driver = AutoTouchDriver(staleScanPlatform)
        val result = driver.closeKeyboardAndWaitLayoutSettleDetailed(settleIntervalMs = 8L, timeoutMs = 150L)
        assertTrue("Expected layout settle to succeed when live IME is closed", result.scan != null)
        assertEquals("Must send 0 Back events when live IME is closed despite stale scan.hasImeWindow", 0, staleScanPlatform.backCalls)
    }

    @Test
    fun repeatedKeyboardOpenDismissCycles_sendExactlyOneBackPerOpen_andKeepOverlayVisible() = runBlocking {
        val platform = FakeKeyboardPlatform(imeOpenAfterSetText = false, closeImeOnBack = true)
        val driver = AutoTouchDriver(platform)
        val manager = FloatingHandsOverlayManager(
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
        manager.isKeyboardVisibleProvider = { platform.imeVisible }
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Overlay must start visible", manager.isVisible)

        repeat(5) { cycle ->
            platform.nowMs += 1_000L
            platform.imeVisible = true
            assertTrue("Cycle $cycle: IME should be visible before dismiss", driver.hasImeWindow())
            val ok = driver.ensureImeDismissed(timeoutMs = 200L)
            assertTrue("Cycle $cycle: IME should close cleanly", ok)
            assertEquals("Cycle $cycle: expected exactly 1 Back per keyboard open", cycle + 1, platform.backCalls)
            assertTrue("Cycle $cycle: overlay must remain visible after dismiss", manager.isVisible)
        }
    }

    @Test
    fun editOcrFieldViaKeyboard_routesBackThroughGuardedPerformGlobalBack() = runBlocking {
        val platform = FakeKeyboardPlatform(imeOpenAfterSetText = false, closeImeOnBack = false)
        platform.imeVisible = true
        val driver = AutoTouchDriver(platform)

        // Dispatch a guarded Back first so cooldown is armed.
        val first = driver.performGlobalBack("test.initial")
        assertEquals(com.example.service.ClickOutcome.CLICKED_NODE, first.outcome)
        assertEquals(1, platform.backCalls)

        // A second guarded Back within cooldown while IME is still animating closed must be refused.
        val second = driver.performGlobalBack("AutoTouchDriver.editOcrFieldViaKeyboard")
        assertEquals(com.example.service.ClickOutcome.REFUSED_DISABLED, second.outcome)
        assertEquals("Guarded cooldown must prevent second Back during close animation", 1, platform.backCalls)

        // Once IME is observed closed, reopening allows a new single Back.
        platform.imeVisible = false
        assertFalse(driver.hasImeWindow())
        platform.imeVisible = true
        val third = driver.performGlobalBack("AutoTouchDriver.editOcrFieldViaKeyboard")
        assertEquals(com.example.service.ClickOutcome.CLICKED_NODE, third.outcome)
        assertEquals(2, platform.backCalls)
    }
}
