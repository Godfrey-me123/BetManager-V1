package com.example

import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutoCashOutEnforcer
import com.example.data.engine.AutoCashOutNoticeKind
import com.example.data.engine.AutoCashOutVerificationManager
import com.example.data.model.StrategyConfig
import com.example.service.AccessibilityController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.RectBounds
import com.example.service.ScannedNode
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import com.example.service.ocr.OcrEvidenceSummary
import com.example.service.ocr.OcrNumberParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCashOutControlTest {

    private class FakeGamePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"

        var packageName: String = "com.android.chrome"
        var gameName: String = "Aviator"
        var detectedGameId: String = "aviator"
        var panelIndex: Int = 1
        var viewportBounds: RectBounds = RectBounds(0, 0, 1080, 2400)
        var switchState: SwitchState = SwitchState.OFF
        var targetValue: Double? = 1.50
        var targetText: String = "1.50"
        var hasAutoTab: Boolean = false
        var controlsVisible: Boolean = true
        var switchFlipsOnTap: Boolean = true
        var becomesUnreadableOnTap: Boolean = false
        var acceptSetText: Boolean = true
        var overrideReadBackTargetAfterEdit: Double? = null
        var ocrConflicts: List<String> = emptyList()
        var stateSource: String = "ACCESSIBILITY"
        var targetSource: String = "ACCESSIBILITY"
        var timestampMs: Long = 1_000L

        val switchTapCount = mutableListOf<String>()
        val autoTabTapCount = mutableListOf<String>()
        val betTapCount = mutableListOf<String>()
        val setTextCalls = mutableListOf<Pair<String, String>>()
        val imeEnterCalls = mutableListOf<String>()
        val clearFocusCalls = mutableListOf<String>()

        val panelBounds = RectBounds(40, 1400, 1040, 2000)
        val autoTabNode = UiTarget(
            nodeId = "auto_tab",
            bounds = RectBounds(520, 1420, 740, 1500),
            text = "Auto",
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )
        val switchNode = UiTarget(
            nodeId = "aco_switch",
            bounds = RectBounds(180, 1600, 320, 1680),
            text = "Auto Cash Out",
            isCheckable = true,
            isChecked = false,
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )
        val targetNode = UiTarget(
            nodeId = "aco_target",
            bounds = RectBounds(420, 1600, 680, 1680),
            text = "1.50",
            isEditable = true,
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )
        val betButtonNode = UiTarget(
            nodeId = "bet_btn",
            bounds = RectBounds(680, 1750, 1000, 1950),
            text = "BET 20.00",
            isClickable = true,
            isEnabled = true,
            isVisible = true
        )

        override fun scanScreen(): ScreenMap {
            timestampMs += 50L
            return ScreenMap(
                timestampMs = timestampMs,
                packageName = packageName,
                gameName = gameName,
                detectedGameId = detectedGameId,
                phase = GamePhase.BETTING_OPEN,
                usingHandIndex = panelIndex,
                betButton = betButtonNode,
                autoTabButton = if (hasAutoTab) autoTabNode else null,
                autoCashOutState = if (controlsVisible) switchState else SwitchState.UNREADABLE,
                autoCashOutTarget = if (controlsVisible) targetValue else null,
                autoCashOutSwitchTarget = if (controlsVisible) switchNode.copy(
                    isChecked = when (switchState) {
                        SwitchState.ON -> true
                        SwitchState.OFF -> false
                        SwitchState.UNREADABLE -> null
                    }
                ) else null,
                autoCashOutTargetField = if (controlsVisible) targetNode.copy(text = targetText) else null,
                autoCashOutStateSource = if (controlsVisible) stateSource else "NONE",
                autoCashOutTargetSource = if (controlsVisible) targetSource else "NONE",
                ocrEvidence = if (ocrConflicts.isNotEmpty()) OcrEvidenceSummary(timestampMs, emptyList(), ocrConflicts) else null,
                viewportBounds = viewportBounds
            )
        }

        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = scanScreen()
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget? = null
        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            when (nodeId) {
                "aco_switch" -> {
                    switchTapCount += nodeId
                    if (becomesUnreadableOnTap) {
                        switchState = SwitchState.UNREADABLE
                    } else if (switchFlipsOnTap) {
                        switchState = if (switchState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                    }
                }
                "auto_tab" -> {
                    autoTabTapCount += nodeId
                    controlsVisible = true
                }
                "bet_btn" -> betTapCount += nodeId
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            setTextCalls += nodeId to text
            if (!acceptSetText) return false
            if (nodeId == "aco_target") {
                if (overrideReadBackTargetAfterEdit != null && text.isNotBlank()) {
                    targetValue = overrideReadBackTargetAfterEdit
                    targetText = AutoCashOutEnforcer.formatTarget(overrideReadBackTargetAfterEdit!!)
                } else {
                    targetText = text
                    targetValue = OcrNumberParser.parseTargetValue(text)
                }
            }
            return true
        }

        override fun performImeEnter(nodeId: String): Boolean {
            imeEnterCalls += nodeId
            return true
        }

        override fun performClearFocus(nodeId: String): Boolean {
            clearFocusCalls += nodeId
            return true
        }

        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
        override fun performGlobalBack(): Boolean = true
    }

    private fun baseConfig(enabled: Boolean = true, target: Double = 2.00) = StrategyConfig(
        gameAutoCashOutEnabled = enabled,
        gameAutoCashOutTarget = target
    )

    // 1. Auto Cash Out switch already ON
    @Test
    fun scenario01_switchAlreadyOn_doesNotToggle() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertTrue(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertEquals(0, platform.switchTapCount.size)
        assertEquals(0, platform.setTextCalls.size)
        assertEquals(0, platform.betTapCount.size)
    }

    // 2. Auto Cash Out switch OFF and turned ON successfully
    @Test
    fun scenario02_switchOff_toggledOnAndVerified() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.OFF
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertTrue(outcome.isReadyToBet)
        assertEquals(SwitchState.ON, outcome.snapshot.detectedState)
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertEquals(1, platform.switchTapCount.size)
        assertEquals(AutoCashOutNoticeKind.CONFIG_SUCCESS, outcome.notice?.kind)
        assertTrue(outcome.snapshot.lastResultMessage.contains("2.00x"))
    }

    // 3. Auto Cash Out switch activation failure
    @Test
    fun scenario03_switchActivationFails_blocksBetWithWarning() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.OFF
            switchFlipsOnTap = false
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.VERIFY_MISMATCH, outcome.snapshot.status)
        assertEquals(2, platform.switchTapCount.size) // Initial tap + 1 controlled retry on explicit OFF
        assertEquals(AutoCashOutNoticeKind.SWITCH_ACTIVATION_FAILED, outcome.notice?.kind)
        assertNotNull(outcome.snapshot.warningMessage)
    }

    // 4. Switch cannot be detected
    @Test
    fun scenario04_switchNotDetected_blocksBetAndWarns() = runTest {
        val platform = FakeGamePlatform().apply {
            controlsVisible = false
            hasAutoTab = false
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.NOT_DETECTED, outcome.snapshot.status)
        assertEquals(AutoCashOutNoticeKind.NOT_DETECTED, outcome.notice?.kind)
        assertEquals(0, platform.switchTapCount.size)
    }

    // 5. Auto tab initially hidden and selected successfully
    @Test
    fun scenario05_autoTabHidden_selectedThenConfigured() = runTest {
        val platform = FakeGamePlatform().apply {
            controlsVisible = false
            hasAutoTab = true
            switchState = SwitchState.OFF
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertTrue(outcome.isReadyToBet)
        assertEquals(1, platform.autoTabTapCount.size)
        assertEquals(1, platform.switchTapCount.size)
        assertEquals(0, platform.betTapCount.size)
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
    }

    // 6. Correct tab selected and controls scoped to same panel (never cross-panel)
    @Test
    fun scenario06_accessibilityDetection_scopesControlsToActivePanel() {
        val panel1Bounds = RectBounds(20, 1400, 520, 2000)
        val panel2Bounds = RectBounds(560, 1400, 1060, 2000)

        val nodes = listOf(
            ScannedNode("p1_bet", UiTarget("p1_bet", RectBounds(300, 1750, 500, 1950), text = "BET 20"), null, 1),
            ScannedNode("p1_label", UiTarget("p1_label", RectBounds(40, 1580, 220, 1640), text = "Auto Cash Out"), "p1_row", 2),
            ScannedNode("p1_switch", UiTarget("p1_switch", RectBounds(230, 1580, 300, 1640), isCheckable = true, isChecked = true), "p1_row", 3),
            ScannedNode("p1_target", UiTarget("p1_target", RectBounds(320, 1580, 480, 1640), text = "2.00x", isEditable = true), "p1_row", 4),
            ScannedNode("p2_bet", UiTarget("p2_bet", RectBounds(840, 1750, 1040, 1950), text = "BET 50"), null, 5),
            ScannedNode("p2_label", UiTarget("p2_label", RectBounds(580, 1580, 760, 1640), text = "Auto Cash-Out"), "p2_row", 6),
            ScannedNode("p2_switch", UiTarget("p2_switch", RectBounds(770, 1580, 840, 1640), isCheckable = true, isChecked = false), "p2_row", 7),
            ScannedNode("p2_target", UiTarget("p2_target", RectBounds(860, 1580, 1020, 1640), text = "1.50x", isEditable = true), "p2_row", 8)
        )

        val map1 = AccessibilityController.scanNodes("com.android.chrome", nodes, preferredBetPanelBounds = panel1Bounds)
        val map2 = AccessibilityController.scanNodes("com.android.chrome", nodes, preferredBetPanelBounds = panel2Bounds)

        assertEquals(SwitchState.ON, map1.autoCashOutState)
        assertEquals(2.00, map1.autoCashOutTarget!!, 0.01)
        assertEquals(SwitchState.OFF, map2.autoCashOutState)
        assertEquals(1.50, map2.autoCashOutTarget!!, 0.01)
    }

    // 7. Correct target multiplier entered and verified
    @Test
    fun scenario07_targetClearedEnteredConfirmedAndVerified() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 1.50
            targetText = "1.50"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.50),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertTrue(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertEquals(2.50, outcome.snapshot.verifiedTarget!!, 0.01)
        assertEquals("aco_target" to "", platform.setTextCalls[0])
        assertEquals("aco_target" to "2.50", platform.setTextCalls[1])
        assertTrue(platform.imeEnterCalls.isNotEmpty())
        assertTrue(platform.clearFocusCalls.isNotEmpty())
    }

    // 8. Target remains unchanged when already matching
    @Test
    fun scenario08_targetAlreadyMatches_doesNotEdit() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 2.00
            targetText = "2"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertTrue(outcome.isReadyToBet)
        assertEquals(0, platform.setTextCalls.size)
        assertEquals(0, platform.switchTapCount.size)
    }

    // 9. Target entry failure
    @Test
    fun scenario09_targetEntryFails_returnsVerificationFailed() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = null
            targetText = ""
            acceptSetText = false
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.VERIFICATION_FAILED, outcome.snapshot.status)
        assertEquals(AutoCashOutNoticeKind.TARGET_EDITING_FAILED, outcome.notice?.kind)
    }

    // 10. Target read-back differs from requested target
    @Test
    fun scenario10_targetMismatchAfterEdit_reportsExactValues() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 1.50
            targetText = "1.50"
            overrideReadBackTargetAfterEdit = 1.50
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.VERIFY_MISMATCH, outcome.snapshot.status)
        assertEquals(AutoCashOutNoticeKind.VERIFY_MISMATCH, outcome.notice?.kind)
        assertEquals("Requested: 2.00x. Detected: 1.50x.", outcome.notice?.message)
    }

    // 11. Decimal multiplier formatting (1.50, 1.80, 2.00, 2.50, 3.00)
    @Test
    fun scenario11_decimalMultiplierFormattingAndParsing() {
        val targets = listOf(1.50, 1.80, 2.00, 2.50, 3.00)
        val formatted = targets.map { AutoCashOutEnforcer.formatTarget(it) }
        assertEquals(listOf("1.50", "1.80", "2.00", "2.50", "3.00"), formatted)
        assertTrue(AutoCashOutEnforcer.targetsMatch(OcrNumberParser.parseTargetValue("2"), 2.00))
        assertTrue(AutoCashOutEnforcer.targetsMatch(OcrNumberParser.parseTargetValue("2,00x"), 2.00))
        assertTrue(AutoCashOutEnforcer.targetsMatch(OcrNumberParser.parseTargetValue("1.80x"), 1.80))
        assertFalse(AutoCashOutEnforcer.isValidTarget(0.0))
        assertFalse(AutoCashOutEnforcer.isValidTarget(-2.0))
        assertFalse(AutoCashOutEnforcer.isValidTarget(Double.NaN))
        assertFalse(AutoCashOutEnforcer.isValidTarget(1.00))
    }

    // 12. Game panel changes -> recheck triggered
    @Test
    fun scenario12_panelChange_invalidatesCacheAndEmitsChangeNotice() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        assertTrue(manager.ensureConfiguredAndVerified(baseConfig(), platform.scanScreen(), platform.panelBounds, driver).isReadyToBet)

        platform.panelIndex = 2
        platform.switchState = SwitchState.OFF
        val eval = manager.evaluateLiveScan(baseConfig(), platform.scanScreen(), RectBounds(560, 1400, 1060, 2000))
        assertFalse(eval.isReadyToBet)
        assertEquals(AutoCashOutNoticeKind.CONFIG_CHANGED, eval.notice?.kind)
    }

    // 13. Game changes -> recheck triggered
    @Test
    fun scenario13_gameChange_invalidatesCacheAndRechecks() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        assertTrue(manager.ensureConfiguredAndVerified(baseConfig(), platform.scanScreen(), platform.panelBounds, driver).isReadyToBet)

        platform.gameName = "JetX"
        platform.detectedGameId = "jetx"
        platform.switchState = SwitchState.OFF
        val recheck = manager.ensureConfiguredAndVerified(baseConfig(), platform.scanScreen(), platform.panelBounds, driver)
        assertTrue(recheck.isReadyToBet)
        assertEquals(1, platform.switchTapCount.size)
        assertEquals("JetX", recheck.snapshot.gameName)
    }

    // 14. Orientation or layout change -> recheck triggered
    @Test
    fun scenario14_orientationChange_invalidatesSessionCache() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        assertTrue(manager.ensureConfiguredAndVerified(baseConfig(), platform.scanScreen(), platform.panelBounds, driver).isReadyToBet)

        platform.viewportBounds = RectBounds(0, 0, 2400, 1080)
        platform.switchState = SwitchState.OFF
        val eval = manager.evaluateLiveScan(baseConfig(), platform.scanScreen(), platform.panelBounds)
        assertFalse(eval.isReadyToBet)
        assertEquals(AutoCashOutNoticeKind.CONFIG_CHANGED, eval.notice?.kind)
    }

    // 15. Repeated verification does not repeatedly toggle; UNREADABLE post-tap never double-taps
    @Test
    fun scenario15_repeatedVerificationAndUncertainPostTap_noBlindDoubleTap() = runTest {
        val stablePlatform = FakeGamePlatform().apply {
            switchState = SwitchState.OFF
            targetValue = 2.00
            targetText = "2.00"
        }
        val stableDriver = AutoTouchDriver(stablePlatform)
        val stableManager = AutoCashOutVerificationManager()
        assertTrue(stableManager.ensureConfiguredAndVerified(baseConfig(), stablePlatform.scanScreen(), stablePlatform.panelBounds, stableDriver).isReadyToBet)
        assertTrue(stableManager.ensureConfiguredAndVerified(baseConfig(), stablePlatform.scanScreen(), stablePlatform.panelBounds, stableDriver).isReadyToBet)
        assertEquals(1, stablePlatform.switchTapCount.size)

        val uncertainPlatform = FakeGamePlatform().apply {
            switchState = SwitchState.OFF
            becomesUnreadableOnTap = true
            targetValue = 2.00
            targetText = "2.00"
        }
        val uncertainDriver = AutoTouchDriver(uncertainPlatform)
        val toggleRes = uncertainDriver.setVerifiedAutoCashOutStateDetailed(
            switchTarget = uncertainPlatform.switchNode,
            desiredState = SwitchState.ON,
            preferredBetPanelBounds = uncertainPlatform.panelBounds
        )
        assertFalse(toggleRes.success)
        assertTrue(toggleRes.uncertain)
        assertEquals(1, uncertainPlatform.switchTapCount.size)
    }

    // 16. Warning notifications fire for real failures and deduplicate repeats
    @Test
    fun scenario16_warningNotifications_deduplicateRepeatedIdenticalState() {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.OFF
            targetValue = 1.50
            targetText = "1.50"
        }
        val manager = AutoCashOutVerificationManager()

        val first = manager.evaluateLiveScan(baseConfig(target = 2.00), platform.scanScreen(), platform.panelBounds)
        val second = manager.evaluateLiveScan(baseConfig(target = 2.00), platform.scanScreen(), platform.panelBounds)

        assertNotNull(first.notice)
        assertTrue(first.notice!!.isWarning)
        assertNull(second.notice) // Deduplicated

        // After recovery, a future real failure must warn again.
        platform.switchState = SwitchState.ON
        platform.targetValue = 2.00
        platform.targetText = "2.00"
        val recovered = manager.evaluateLiveScan(baseConfig(target = 2.00), platform.scanScreen(), platform.panelBounds)
        assertTrue(recovered.isReadyToBet)
        assertEquals(AutoCashOutNoticeKind.CONFIG_SUCCESS, recovered.notice?.kind)

        platform.switchState = SwitchState.OFF
        val drifted = manager.evaluateLiveScan(baseConfig(target = 2.00), platform.scanScreen(), platform.panelBounds)
        assertFalse(drifted.isReadyToBet)
        assertNotNull(drifted.notice)
        assertEquals(AutoCashOutNoticeKind.CONFIG_CHANGED, drifted.notice?.kind)
    }

    // 17. Betting is blocked when required external Auto Cash Out is unverified (including OCR conflict)
    @Test
    fun scenario17_ocrConflictOrUnverified_blocksBetting() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 2.00
            targetText = "2.00"
            ocrConflicts = listOf("autoCashOutState a11y=ON ocr=OFF")
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )

        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.VERIFY_MISMATCH, outcome.snapshot.status)
        assertNotNull(outcome.notice)
        assertEquals(0, platform.betTapCount.size)
    }

    // 18. Normal betting allowed without blocking when external Auto Cash Out setting is off; OCR fallback honored
    @Test
    fun scenario18_disabledRequirementAllowsBetting_andOcrSourceTracked() = runTest {
        val platform = FakeGamePlatform().apply {
            switchState = SwitchState.OFF
            stateSource = "OCR"
            targetSource = "OCR"
            targetValue = 1.50
            targetText = "1.50"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()

        val offOutcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(enabled = false, target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )
        assertTrue(offOutcome.isReadyToBet)
        assertEquals("OCR", offOutcome.snapshot.evidenceSource)
        assertEquals(SwitchState.OFF, offOutcome.snapshot.detectedState)
        assertNotNull(offOutcome.snapshot.warningMessage) // Still warns user switch is OFF!
    }

    @Test
    fun scenario19_fullSequence_autoTab_toggleRevealsField_editsAndVerifies() = runTest {
        var targetFieldRevealed = false
        val platform = object : DriverPlatform {
            override val ownPackageName: String = "com.example.betmanager"
            var controlsVisible = false
            var switchState = SwitchState.OFF
            var targetValue: Double? = 1.50
            var targetText = "1.50"
            var ts = 2_000L
            val actions = mutableListOf<String>()

            val autoTab = UiTarget("tab_auto", RectBounds(520, 1420, 740, 1500), text = "Auto", isClickable = true)
            val switchNode = UiTarget("aco_sw", RectBounds(180, 1600, 320, 1680), text = "Auto Cash Out", isCheckable = true, isChecked = false)
            val fieldNode = UiTarget("aco_fld", RectBounds(420, 1600, 680, 1680), text = "1.50", isEditable = true)
            val betBtn = UiTarget("bet_btn", RectBounds(680, 1750, 1000, 1950), text = "BET 20.00")

            override fun scanScreen(): ScreenMap {
                ts += 50L
                return ScreenMap(
                    timestampMs = ts,
                    packageName = "com.android.chrome",
                    gameName = "Aviator",
                    detectedGameId = "aviator",
                    phase = GamePhase.BETTING_OPEN,
                    betButton = betBtn,
                    autoTabButton = autoTab,
                    autoCashOutState = if (controlsVisible) switchState else SwitchState.UNREADABLE,
                    autoCashOutTarget = if (controlsVisible && targetFieldRevealed) targetValue else null,
                    autoCashOutSwitchTarget = if (controlsVisible) switchNode.copy(isChecked = switchState == SwitchState.ON) else null,
                    autoCashOutTargetField = if (controlsVisible && targetFieldRevealed) fieldNode.copy(text = targetText) else null,
                    viewportBounds = RectBounds(0, 0, 1080, 2400)
                )
            }
            override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = scanScreen()
            override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
            override fun findFocusedInput(): UiTarget? = null
            override fun hasImeWindow(): Boolean = false
            override fun performNodeClick(nodeId: String): Boolean {
                actions += "click:$nodeId"
                when (nodeId) {
                    "tab_auto" -> controlsVisible = true
                    "aco_sw" -> {
                        switchState = SwitchState.ON
                        targetFieldRevealed = true // Field only appears AFTER toggling ON
                    }
                }
                return true
            }
            override fun performSetText(nodeId: String, text: String): Boolean {
                actions += "set:$nodeId=$text"
                targetText = text
                targetValue = OcrNumberParser.parseTargetValue(text)
                return true
            }
            override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean = true
            override fun performGlobalBack(): Boolean = true
        }

        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.scanScreen(),
            preferredBounds = RectBounds(40, 1400, 1040, 2000),
            driver = driver,
            scanWithPanel = null // Forces use of driver.scanPanel after toggle
        )

        assertTrue(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertEquals(2.00, outcome.snapshot.verifiedTarget!!, 0.01)
        assertTrue(platform.actions.contains("click:tab_auto"))
        assertTrue(platform.actions.contains("click:aco_sw"))
        assertTrue(platform.actions.contains("set:aco_fld=2.00"))
    }

    @Test
    fun scenario20_autoTabDetection_promotesClickableParentWithLargerYOffset() {
        val nodes = listOf(
            ScannedNode("bet_btn", UiTarget("bet_btn", RectBounds(680, 1750, 1000, 1950), text = "BET 20"), null, 1),
            ScannedNode("bet_tab_lbl", UiTarget("bet_tab_lbl", RectBounds(140, 1420, 260, 1470), text = "Bet", isClickable = false), "tab_row", 2),
            ScannedNode("auto_tab_parent", UiTarget("auto_tab_parent", RectBounds(360, 1430, 560, 1520), isClickable = true), "tab_row", 3),
            ScannedNode("auto_tab_lbl", UiTarget("auto_tab_lbl", RectBounds(400, 1470, 520, 1510), text = "Auto", isClickable = false), "auto_tab_parent", 4)
        )
        val map = AccessibilityController.scanNodes("com.android.chrome", nodes)
        assertNotNull(map.autoTabButton)
        assertEquals("auto_tab_parent", map.autoTabButton!!.nodeId)
        assertEquals("Auto", map.autoTabButton!!.primaryText())
    }
}
