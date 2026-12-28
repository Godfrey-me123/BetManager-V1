package com.example

import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutoCashOutEnforcer
import com.example.data.engine.AutoCashOutVerificationManager
import com.example.data.engine.AutoCashOutVerificationSnapshot
import com.example.data.model.StrategyConfig
import com.example.service.AccessibilityController
import com.example.service.ActiveTabState
import com.example.service.AutoTouchDriver
import com.example.service.ControlId
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ResolutionLevel
import com.example.service.ScanReason
import com.example.service.ScanScheduler
import com.example.service.ScannedNode
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.TargetSpecResolver
import com.example.service.UiTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCashOutContinuousUpdateAndLatencyTest {

    private class MockDriverPlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"
        var imeOpen: Boolean = false
        var focusedNode: UiTarget? = null
        var lastSetText: Pair<String, String>? = null
        var setTextSuccess: Boolean = true

        override fun scanScreen(): ScreenMap = ScreenMap(
            timestampMs = System.currentTimeMillis(),
            packageName = "com.android.chrome",
            gameName = "Aviator",
            phase = GamePhase.BETTING_OPEN,
            betButton = UiTarget(
                nodeId = "bet_btn",
                bounds = RectBounds(680, 1750, 1000, 1950),
                text = "BET",
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
        )

        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = scanScreen()

        override fun hasImeWindow(): Boolean = imeOpen

        override fun findFocusedInput(): UiTarget? = focusedNode

        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null

        override fun performNodeClick(nodeId: String): Boolean = true

        override fun performSetText(nodeId: String, text: String): Boolean {
            lastSetText = nodeId to text
            return setTextSuccess
        }

        override fun performImeEnter(nodeId: String): Boolean = true

        override fun performClearFocus(nodeId: String): Boolean = true

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true

        override fun performGlobalBack(): Boolean {
            imeOpen = false
            return true
        }
    }

    @Test
    fun testAutoCashOutInvalidateClearsSessionFallback() {
        val manager = AutoCashOutVerificationManager()
        val config = StrategyConfig(
            gameAutoCashOutEnabled = true,
            gameAutoCashOutTarget = 2.00
        )
        // Evaluate scan to set lastSessionVerifiedAco
        val outcome = manager.evaluateLiveScan(
            config = config,
            scan = ScreenMap(
                timestampMs = 1000L,
                packageName = "com.android.chrome",
                gameName = "Aviator",
                phase = GamePhase.BETTING_OPEN,
                betButton = UiTarget("b", RectBounds(10, 10, 50, 50), text = "BET", isClickable = true, isEnabled = true, isVisible = true),
                autoCashOutSwitchTarget = UiTarget("sw", RectBounds(10, 120, 80, 160), isCheckable = true, isChecked = true, isEnabled = true, isVisible = true),
                autoCashOutTargetField = UiTarget("fld", RectBounds(100, 120, 220, 160), text = "2.00", isEditable = true, isEnabled = true, isVisible = true),
                autoCashOutState = SwitchState.ON,
                autoCashOutTarget = 2.00
            )
        )
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertTrue(manager.hasMatchingSessionVerifiedTarget(config, "aviator", "com.android.chrome"))

        // Without an identified ACO target input control, matching numbers must NEVER produce READY
        val weakManager = AutoCashOutVerificationManager()
        val weakOutcome = weakManager.evaluateLiveScan(
            config = config,
            scan = ScreenMap(
                timestampMs = 1000L,
                packageName = "com.android.chrome",
                gameName = "Aviator",
                phase = GamePhase.BETTING_OPEN,
                betButton = UiTarget("b", RectBounds(10, 10, 50, 50), text = "BET", isClickable = true, isEnabled = true, isVisible = true),
                autoCashOutSwitchTarget = UiTarget("sw", RectBounds(10, 120, 80, 160), isCheckable = true, isChecked = true, isEnabled = true, isVisible = true),
                autoCashOutTargetField = null,
                autoCashOutState = SwitchState.ON,
                autoCashOutTarget = 2.00
            )
        )
        assertFalse(weakOutcome.isReadyToBet)
        assertTrue(weakOutcome.snapshot.status != AutoCashOutConfigStatus.READY)

        // When target changes, invalidate with clearSessionFallback = true
        manager.invalidate("Game Auto Cash Out target updated", clearSessionFallback = true)

        assertEquals(AutoCashOutConfigStatus.SCAN_REQUIRED, manager.currentSnapshot()?.status)
        assertNull(manager.lastVerifiedSessionSnapshot())
        assertFalse(manager.hasMatchingSessionVerifiedTarget(config, "aviator", "com.android.chrome"))
    }

    @Test
    fun testSetVerifiedNumericFieldFastExitWhenAlreadyMatches() = runTest {
        val platform = MockDriverPlatform()
        val driver = AutoTouchDriver(platform)
        val target = UiTarget(
            nodeId = "stake_1",
            bounds = RectBounds(100, 100, 200, 150),
            text = "10.00",
            isEditable = true,
            isEnabled = true,
            isVisible = true
        )

        // When field text matches expectedValue (10.0) and IME is closed
        val result = driver.setVerifiedNumericField(
            fieldBounds = target.bounds,
            initialTarget = target,
            expectedValue = 10.0,
            formattedText = "10.00",
            tolerance = 0.05
        )

        assertTrue("Should return success immediately", result.success)
        assertFalse("Should NOT use touch tap", result.usedTouchTap)
        assertEquals("10.00", result.readBackText)
        assertEquals(10.0, result.readBackValue!!, 0.001)
        assertNull("Should not perform set text when already matching", platform.lastSetText)
    }

    @Test
    fun testSynchronizeStakeFieldReusesMatchingFieldWithoutRewrite() = runTest {
        val platform = MockDriverPlatform()
        val driver = AutoTouchDriver(platform)
        val target = UiTarget(
            nodeId = "stake_box",
            bounds = RectBounds(100, 100, 200, 150),
            text = "25.00",
            isEditable = true,
            isEnabled = true,
            isVisible = true
        )

        val result = driver.synchronizeStakeField(
            sourceFunction = "test",
            fieldTarget = target,
            expectedValue = 25.0,
            formattedStake = "25.00",
            forceWriteAndVerify = true // Even if forceWriteAndVerify is passed, matching field is recognized
        )

        assertTrue(result.success)
        assertTrue(result.alreadySynced)
        assertFalse(result.usedTouchTap)
        assertEquals(25.0, result.readBackValue!!, 0.001)
        assertNotNull(driver.lastVerifiedStake)
        assertEquals(25.0, driver.lastVerifiedStake?.value!!, 0.001)
        assertNull("Should not execute set text on matching field", platform.lastSetText)
    }

    @Test
    fun testAccessibilityControllerRejectsPlainNumericTextNearAutoCashLabel() {
        val commonNodes = listOf(
            ScannedNode(
                id = "n_title",
                parentId = "root",
                treeOrder = 0,
                target = UiTarget(
                    nodeId = "n_title",
                    bounds = RectBounds(20, 40, 240, 90),
                    text = "Aviator",
                    isVisible = true
                )
            ),
            ScannedNode(
                id = "n_bet",
                parentId = "panel",
                treeOrder = 1,
                target = UiTarget(
                    nodeId = "n_bet",
                    bounds = RectBounds(620, 1400, 960, 1500),
                    text = "BET 20.00",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            ),
            ScannedNode(
                id = "n_stake",
                parentId = "panel",
                treeOrder = 2,
                target = UiTarget(
                    nodeId = "n_stake",
                    bounds = RectBounds(120, 1400, 320, 1480),
                    text = "20.00",
                    className = "android.widget.EditText",
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true
                )
            ),
            ScannedNode(
                id = "n_aco_label",
                parentId = "aco_row",
                treeOrder = 3,
                target = UiTarget(
                    nodeId = "n_aco_label",
                    bounds = RectBounds(80, 1540, 280, 1600),
                    text = "Auto Cash Out",
                    isVisible = true
                )
            ),
            ScannedNode(
                id = "n_aco_switch",
                parentId = "aco_row",
                treeOrder = 4,
                target = UiTarget(
                    nodeId = "n_aco_switch",
                    bounds = RectBounds(300, 1540, 380, 1600),
                    text = "",
                    isCheckable = true,
                    isChecked = true,
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            )
        )

        val plainTextOnlyNodes = commonNodes + ScannedNode(
            id = "n_unrelated_num",
            parentId = "aco_row",
            treeOrder = 5,
            target = UiTarget(
                nodeId = "n_unrelated_num",
                bounds = RectBounds(440, 1540, 580, 1600),
                text = "2.00x",
                className = "android.widget.TextView",
                isEditable = false,
                isClickable = false,
                isEnabled = true,
                isVisible = true
            )
        )
        val plainScan = AccessibilityController.scanNodes("com.android.chrome", plainTextOnlyNodes)
        assertEquals(SwitchState.ON, plainScan.autoCashOutState)
        assertNull("Plain non-input number near ACO label must NOT be promoted as target field", plainScan.autoCashOutTargetField)
        assertNull("Plain non-input number near ACO label must NOT populate autoCashOutTarget", plainScan.autoCashOutTarget)

        val realInputNodes = commonNodes + ScannedNode(
            id = "n_aco_input",
            parentId = "aco_row",
            treeOrder = 5,
            target = UiTarget(
                nodeId = "n_aco_input",
                bounds = RectBounds(440, 1540, 620, 1600),
                text = "2.50",
                className = "android.widget.EditText",
                isEditable = true,
                isEnabled = true,
                isVisible = true
            )
        )
        val validScan = AccessibilityController.scanNodes("com.android.chrome", realInputNodes)
        assertNotNull(validScan.autoCashOutTargetField)
        assertEquals("n_aco_input", validScan.autoCashOutTargetField?.nodeId)
        assertEquals(2.50, validScan.autoCashOutTarget!!, 0.001)
    }

    @Test
    fun testTargetSpecResolverRespectsRequiresAutoTabOnBetTab() {
        val betTabScan = ScreenMap(
            timestampMs = 1000L,
            packageName = "com.android.chrome",
            gameName = "Aviator",
            phase = GamePhase.BETTING_OPEN,
            activeTab = ActiveTabState.BET,
            autoTabButton = UiTarget("tab_auto", RectBounds(340, 1300, 560, 1360), text = "Auto", isClickable = true),
            autoCashOutSwitchTarget = UiTarget("sw", RectBounds(100, 1520, 200, 1580), text = "Auto Cash Out", isCheckable = true, isChecked = true),
            autoCashOutTargetField = UiTarget("fld", RectBounds(250, 1520, 420, 1580), text = "2.00", isEditable = true),
            autoCashOutState = SwitchState.ON,
            autoCashOutTarget = 2.00,
            viewportBounds = RectBounds(0, 0, 1080, 1920)
        )
        val betBundle = TargetSpecResolver.resolve(betTabScan)
        assertEquals(ResolutionLevel.NONE, betBundle[ControlId.TOGGLE_AUTO_CASH_OUT].source)
        assertEquals(ResolutionLevel.NONE, betBundle[ControlId.INPUT_ACO_VALUE].source)
        assertEquals("Control requires Auto tab", betBundle[ControlId.INPUT_ACO_VALUE].diagnostic)

        val autoTabBundle = TargetSpecResolver.resolve(betTabScan.copy(activeTab = ActiveTabState.AUTO))
        assertEquals(ResolutionLevel.ACCESSIBILITY, autoTabBundle[ControlId.TOGGLE_AUTO_CASH_OUT].source)
        assertEquals(ResolutionLevel.ACCESSIBILITY, autoTabBundle[ControlId.INPUT_ACO_VALUE].source)
    }

    @Test
    fun testScanSchedulerHeartbeatUsesConfigured500msFloor() = runTest {
        val platform = MockDriverPlatform()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scheduler = ScanScheduler(
            platform = platform,
            scanDispatcher = dispatcher
        )
        var heartbeatTicks = 0
        scheduler.startHeartbeat(
            scope = this,
            intervalMs = 500L,
            onHeartbeatScan = { heartbeatTicks++ }
        )
        delay(1150L)
        scheduler.stopHeartbeat()
        assertTrue(
            "Expected at least 2 heartbeat scans within 1150ms at 500ms interval, got $heartbeatTicks",
            heartbeatTicks >= 2
        )
    }
}
