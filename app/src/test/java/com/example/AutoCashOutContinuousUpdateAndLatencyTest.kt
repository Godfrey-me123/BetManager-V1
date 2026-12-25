package com.example

import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutoCashOutEnforcer
import com.example.data.engine.AutoCashOutVerificationManager
import com.example.data.engine.AutoCashOutVerificationSnapshot
import com.example.data.model.StrategyConfig
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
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
                autoCashOutState = SwitchState.ON,
                autoCashOutTarget = 2.00
            )
        )
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertTrue(manager.hasMatchingSessionVerifiedTarget(config, "aviator", "com.android.chrome"))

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
}
