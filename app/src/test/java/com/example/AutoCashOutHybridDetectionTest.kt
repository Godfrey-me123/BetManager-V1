package com.example

import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutoCashOutEnforcer
import com.example.data.engine.AutoCashOutNoticeKind
import com.example.data.engine.AutoCashOutVerificationManager
import com.example.data.model.StrategyConfig
import com.example.service.ActiveTabState
import com.example.service.AutoTouchDriver
import com.example.service.ControlId
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.NormalizedRoi
import com.example.service.RectBounds
import com.example.service.ResolutionLevel
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.TargetSpecResolver
import com.example.service.UiTarget
import com.example.service.ocr.ArgbRegion
import com.example.service.ocr.OcrFrame
import com.example.service.ocr.OcrLine
import com.example.service.ocr.OcrMapEnricher
import com.example.service.ocr.OcrNumberParser
import com.example.service.ocr.OcrScreenInterpreter
import com.example.service.ocr.PixelSource
import com.example.service.ocr.SwitchVisualAnalyzer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated JVM unit tests covering all 22 Phase 11 scenarios for the hybrid
 * Auto Cash Out detection, calibration, occlusion, tab-awareness, and verification pipeline.
 */
class AutoCashOutHybridDetectionTest {

    private class HybridFakePlatform : DriverPlatform {
        override val ownPackageName: String = "com.example.betmanager"

        var packageName: String = "com.android.chrome"
        var gameName: String = "Aviator"
        var detectedGameId: String = "aviator"
        var panelIndex: Int = 1
        var viewportBounds: RectBounds = RectBounds(0, 0, 1080, 2400)
        var switchState: SwitchState = SwitchState.OFF
        var targetValue: Double? = 1.50
        var targetText: String = "1.50"
        var activeTab: ActiveTabState = ActiveTabState.AUTO
        var hasTabs: Boolean = true
        var treeEmpty: Boolean = false
        var controlsVisible: Boolean = true
        var switchFlipsOnTap: Boolean = true
        var overrideReadBackTargetAfterEdit: Double? = null
        var stateSource: String = "OCR"
        var targetSource: String = "OCR"
        var lowConfidence: Boolean = false
        var timestampMs: Long = 10_000L

        val switchTapCount = mutableListOf<String>()
        val autoTabTapCount = mutableListOf<String>()
        val gestureTaps = mutableListOf<Pair<Float, Float>>()
        val betTapCount = mutableListOf<String>()
        val setTextCalls = mutableListOf<Pair<String, String>>()

        val panelBounds = RectBounds(40, 1400, 1040, 2000)
        val betTabBounds = RectBounds(100, 1420, 320, 1500)
        val autoTabBounds = RectBounds(340, 1420, 560, 1500)
        val switchBounds = RectBounds(260, 1600, 380, 1680)
        val targetBounds = RectBounds(420, 1600, 680, 1680)
        val betBtnBounds = RectBounds(680, 1750, 1000, 1950)

        fun buildScan(syntheticPrefix: String = "ocr_"): ScreenMap {
            timestampMs += 100L
            val autoTabTarget = if (hasTabs) {
                UiTarget(
                    nodeId = "${syntheticPrefix}tab_auto",
                    bounds = autoTabBounds,
                    text = "Auto",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val betTabTarget = if (hasTabs) {
                UiTarget(
                    nodeId = "${syntheticPrefix}tab_bet",
                    bounds = betTabBounds,
                    text = "Bet",
                    isClickable = true,
                    isEnabled = true,
                    isVisible = true
                )
            } else null
            val showAutoControls = controlsVisible && activeTab == ActiveTabState.AUTO
            return ScreenMap(
                timestampMs = timestampMs,
                packageName = packageName,
                gameName = gameName,
                detectedGameId = detectedGameId,
                phase = GamePhase.BETTING_OPEN,
                usingHandIndex = panelIndex,
                betButton = if (treeEmpty) null else UiTarget("bet_btn", betBtnBounds, text = "BET 20.00", isClickable = true, isEnabled = true, isVisible = true),
                betTabButton = betTabTarget,
                autoTabButton = autoTabTarget,
                activeTab = activeTab,
                autoCashOutState = if (showAutoControls) switchState else SwitchState.UNREADABLE,
                autoCashOutTarget = if (showAutoControls) targetValue else null,
                autoCashOutSwitchTarget = if (showAutoControls) {
                    UiTarget(
                        nodeId = "${syntheticPrefix}aco_switch",
                        bounds = switchBounds,
                        text = "Auto Cash Out",
                        isCheckable = true,
                        isChecked = switchState == SwitchState.ON,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutTargetField = if (showAutoControls) {
                    UiTarget(
                        nodeId = "${syntheticPrefix}aco_target_field",
                        bounds = targetBounds,
                        text = targetText,
                        isEditable = true,
                        isClickable = true,
                        isEnabled = true,
                        isVisible = true
                    )
                } else null,
                autoCashOutStateSource = if (showAutoControls) stateSource else "NONE",
                autoCashOutTargetSource = if (showAutoControls) targetSource else "NONE",
                viewportBounds = viewportBounds,
                lowConfidenceAutoCashOut = lowConfidence,
                autoCashOutConfidence = if (lowConfidence) 0.45f else 0.90f,
                treeEmpty = treeEmpty
            )
        }

        override fun scanScreen(): ScreenMap = buildScan()
        override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap = buildScan()
        override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
        override fun findFocusedInput(): UiTarget? = null
        override fun hasImeWindow(): Boolean = false

        override fun performNodeClick(nodeId: String): Boolean {
            when {
                nodeId.contains("tab_auto") -> {
                    autoTabTapCount += nodeId
                    activeTab = ActiveTabState.AUTO
                    controlsVisible = true
                }
                nodeId.contains("switch") -> {
                    switchTapCount += nodeId
                    if (switchFlipsOnTap) {
                        switchState = if (switchState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                    }
                }
                nodeId == "bet_btn" -> betTapCount += nodeId
            }
            return true
        }

        override fun performSetText(nodeId: String, text: String): Boolean {
            setTextCalls += nodeId to text
            if (nodeId.contains("target")) {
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

        override fun performImeEnter(nodeId: String): Boolean = true
        override fun performClearFocus(nodeId: String): Boolean = true
        override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
            gestureTaps += x to y
            if (autoTabBounds.containsPoint(x, y)) {
                autoTabTapCount += "gesture_tab_auto"
                activeTab = ActiveTabState.AUTO
                controlsVisible = true
            } else if (switchBounds.containsPoint(x, y)) {
                switchTapCount += "gesture_switch"
                if (switchFlipsOnTap) {
                    switchState = if (switchState == SwitchState.ON) SwitchState.OFF else SwitchState.ON
                }
            }
            return true
        }
        override fun performGlobalBack(): Boolean = true
    }

    private fun makeSwitchPixels(isOn: Boolean, width: Int = 80, height: Int = 36): ArgbRegion {
        val pixels = IntArray(width * height) { if (isOn) 0xFF1F9D55.toInt() else 0xFF4A4A4A.toInt() }
        val knobStart = if (isOn) (width * 0.62f).toInt() else (width * 0.08f).toInt()
        val knobEnd = if (isOn) (width * 0.90f).toInt() else (width * 0.36f).toInt()
        for (y in 4 until (height - 4)) {
            for (x in knobStart until knobEnd) {
                pixels[y * width + x] = 0xFFFFFFFF.toInt()
            }
        }
        return ArgbRegion(width, height, pixels)
    }

    private fun makeSolidRegion(luminance: Int, width: Int = 80, height: Int = 36): ArgbRegion {
        val c = (0xFF shl 24) or (luminance shl 16) or (luminance shl 8) or luminance
        return ArgbRegion(width, height, IntArray(width * height) { c })
    }

    private fun baseConfig(enabled: Boolean = true, target: Double = 1.10) = StrategyConfig(
        gameAutoCashOutEnabled = enabled,
        gameAutoCashOutTarget = target
    )

    // 1. Empty Accessibility tree with visible controls detected through OCR
    @Test
    fun scenario01_emptyA11yTree_visibleControlsDetectedViaOcr() {
        val emptyA11y = ScreenMap(
            timestampMs = 1_000L,
            packageName = "com.android.chrome",
            gameName = "Aviator",
            viewportBounds = RectBounds(0, 0, 1080, 2400)
        )
        val lines = listOf(
            OcrLine("Bet", RectBounds(100, 1420, 260, 1480), 0.95f),
            OcrLine("Auto", RectBounds(300, 1420, 460, 1480), 0.95f),
            OcrLine("Auto Cash Out", RectBounds(80, 1600, 320, 1650), 0.95f),
            OcrLine("1.10", RectBounds(480, 1600, 620, 1650), 0.95f)
        )
        val frame1 = OcrFrame(
            lines = lines,
            width = 1080,
            height = 2400,
            capturedAtMs = 1_000L,
            pixels = PixelSource { b ->
                when {
                    b.left >= 300 && b.bottom <= 1500 -> makeSolidRegion(210) // Auto tab bright
                    b.bottom <= 1500 -> makeSolidRegion(70) // Bet tab dark
                    else -> makeSwitchPixels(isOn = true, width = b.width.coerceAtLeast(40), height = b.height.coerceAtLeast(20))
                }
            }
        )
        val frame2 = frame1.copy(capturedAtMs = 1_400L)
        val enricher = OcrMapEnricher()
        val after1 = enricher.enrich(emptyA11y, frame1)
        val after2 = enricher.enrich(emptyA11y, frame2)

        assertTrue(after1.treeEmpty)
        assertNotNull(after2.autoTabButton)
        assertNotNull(after2.autoCashOutSwitchTarget)
        assertNotNull(after2.autoCashOutTargetField)
        assertEquals(ActiveTabState.AUTO, after2.activeTab)
        assertEquals(SwitchState.ON, after2.autoCashOutState)
        assertEquals(1.10, after2.autoCashOutTarget ?: 0.0, 0.001)
    }

    // 2. Visual OCR detects Auto tab & bounds cleanly while ignoring overlay labels
    @Test
    fun scenario02_visualOcrDetectsAutoTabAndIgnoresOverlayText() {
        val frame = OcrFrame(
            lines = listOf(
                OcrLine("BetManager", RectBounds(20, 100, 260, 150), 0.99f),
                OcrLine("Game ACO: Not Detected", RectBounds(20, 160, 400, 210), 0.99f),
                OcrLine("Bet", RectBounds(100, 1420, 260, 1480), 0.92f),
                OcrLine("Auto", RectBounds(300, 1420, 460, 1480), 0.92f),
                OcrLine("Place your bet", RectBounds(400, 900, 700, 960), 0.92f)
            ),
            width = 1080,
            height = 2400,
            capturedAtMs = 2_000L
        )
        val reading = OcrScreenInterpreter.interpret(frame)
        assertNotNull(reading.betTabTarget)
        assertNotNull(reading.autoTabTarget)
        assertEquals("ocr_tab_auto", reading.autoTabTarget?.value?.nodeId)
        assertEquals(RectBounds(300, 1420, 460, 1480), reading.autoTabTarget?.value?.bounds)
        assertEquals(ActiveTabState.BET, reading.activeTab?.value)
    }

    // 3. Bet tab active reported as TAB_NOT_ACTIVE (not NOT_DETECTED)
    @Test
    fun scenario03_betTabActive_reportsTabNotActive() {
        val platform = HybridFakePlatform().apply {
            activeTab = ActiveTabState.BET
            controlsVisible = false
        }
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.evaluateLiveScan(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds
        )
        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.TAB_NOT_ACTIVE, outcome.snapshot.status)
        assertEquals(AutoCashOutNoticeKind.TAB_NOT_ACTIVE, outcome.notice?.kind)
    }

    // 4. Auto tab active
    @Test
    fun scenario04_autoTabActive_evaluatesReadyWhenVerified() {
        val platform = HybridFakePlatform().apply {
            activeTab = ActiveTabState.AUTO
            switchState = SwitchState.ON
            targetValue = 1.10
            targetText = "1.10"
        }
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.evaluateLiveScan(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds
        )
        assertTrue(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertEquals(ActiveTabState.AUTO, outcome.snapshot.activeTab)
    }

    // 5. Auto tab switching enabled -> selects Auto tab, rescans, configures & verifies
    @Test
    fun scenario05_autoTabSwitchEnabled_switchesTabAndConfigures() = runTest {
        val platform = HybridFakePlatform().apply {
            activeTab = ActiveTabState.BET
            switchState = SwitchState.OFF
            targetValue = 1.50
            targetText = "1.50"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver,
            autoTabSwitchEnabled = true
        )
        assertTrue(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertEquals(1, platform.autoTabTapCount.size)
        assertEquals(1, platform.switchTapCount.size)
        assertEquals(1.10, outcome.snapshot.verifiedTarget ?: 0.0, 0.001)
    }

    // 6. Auto tab switching disabled -> reports TAB_NOT_ACTIVE without tapping
    @Test
    fun scenario06_autoTabSwitchDisabled_neverTapsAndReportsTabNotActive() = runTest {
        val platform = HybridFakePlatform().apply {
            activeTab = ActiveTabState.BET
            controlsVisible = false
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver,
            autoTabSwitchEnabled = false
        )
        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.TAB_NOT_ACTIVE, outcome.snapshot.status)
        assertEquals(0, platform.autoTabTapCount.size)
        assertEquals(0, platform.switchTapCount.size)
    }

    // 7. BetManager overlay covering switch -> OVERLAY_OCCLUDED, never taps, never NOT_DETECTED
    @Test
    fun scenario07_overlayCoveringSwitch_reportsOverlayOccludedWithoutTapping() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.OFF
        }
        val overlayRect = RectBounds(240, 1580, 400, 1700)
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver,
            overlayBounds = listOf(overlayRect)
        )
        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.OVERLAY_OCCLUDED, outcome.snapshot.status)
        assertEquals(AutoCashOutNoticeKind.OVERLAY_OCCLUDED, outcome.notice?.kind)
        assertTrue(outcome.snapshot.warningMessage!!.contains("floating window", ignoreCase = true))
        assertEquals(0, platform.switchTapCount.size)
        assertEquals(0, platform.gestureTaps.size)
    }

    // 8. Overlay moved away -> re-scan succeeds
    @Test
    fun scenario08_overlayMovedAway_rescanSucceeds() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.OFF
            targetValue = 1.10
            targetText = "1.10"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val blocked = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver,
            overlayBounds = listOf(RectBounds(250, 1590, 390, 1690))
        )
        assertEquals(AutoCashOutConfigStatus.OVERLAY_OCCLUDED, blocked.snapshot.status)

        val cleared = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver,
            overlayBounds = listOf(RectBounds(0, 0, 140, 140)) // moved to top-left corner
        )
        assertTrue(cleared.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.READY, cleared.snapshot.status)
    }

    // 9. Switch already ON -> no toggle tap
    @Test
    fun scenario09_switchAlreadyOn_noToggle() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )
        assertTrue(outcome.isReadyToBet)
        assertEquals(0, platform.switchTapCount.size)
    }

    // 10. Switch OFF -> enabled and verified ON
    @Test
    fun scenario10_switchOff_enabledAndVerifiedOn() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.OFF
            targetValue = 2.00
            targetText = "2.00"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 2.00),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )
        assertTrue(outcome.isReadyToBet)
        assertEquals(SwitchState.ON, outcome.snapshot.detectedState)
        assertEquals(1, platform.switchTapCount.size)
    }

    // 11. Switch activation failure -> VERIFY_MISMATCH + warning
    @Test
    fun scenario11_switchActivationFailure_reportsVerifyMismatch() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.OFF
            switchFlipsOnTap = false
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )
        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.VERIFY_MISMATCH, outcome.snapshot.status)
        assertEquals(AutoCashOutNoticeKind.SWITCH_ACTIVATION_FAILED, outcome.notice?.kind)
        assertTrue(outcome.snapshot.warningMessage!!.contains("Unable to activate"))
    }

    // 12. Target 1.10 entered and numerically verified
    @Test
    fun scenario12_target110_enteredAndNumericallyVerified() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 1.50
            targetText = "1.50"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )
        assertTrue(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.READY, outcome.snapshot.status)
        assertEquals(1.10, outcome.snapshot.verifiedTarget ?: 0.0, 0.001)
        assertTrue(platform.setTextCalls.any { it.second == "1.10" })
    }

    // 13. Target mismatch reports exact values
    @Test
    fun scenario13_targetMismatch_reportsExactRequestedAndDetected() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 1.50
            targetText = "1.50"
            overrideReadBackTargetAfterEdit = 1.80
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )
        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.VERIFY_MISMATCH, outcome.snapshot.status)
        assertEquals("Requested: 1.10x. Detected: 1.80x.", outcome.notice?.message)
    }

    // 14. OCR low-confidence result -> SCAN_LOW_CONFIDENCE, no tap
    @Test
    fun scenario14_lowConfidenceOcr_blocksWithoutTapping() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.OFF
            lowConfidence = true
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )
        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE, outcome.snapshot.status)
        assertEquals(0, platform.switchTapCount.size)
        assertEquals(0, platform.gestureTaps.size)
    }

    // 15. Calibrated normalized ROI fallback resolves controls at Level 3
    @Test
    fun scenario15_calibratedNormalizedRoiFallback_resolvesLevel3() {
        val viewport = RectBounds(0, 0, 1080, 2400)
        val roi = NormalizedRoi.fromScreenBounds(RectBounds(270, 1680, 378, 1740), viewport, orientation = 1)!!
        val scan = ScreenMap(
            timestampMs = 5_000L,
            packageName = "com.android.chrome",
            gameName = "Aviator",
            viewportBounds = viewport
        )
        val bundle = TargetSpecResolver.resolve(
            scan = scan,
            calibratedRois = mapOf(ControlId.TOGGLE_AUTO_CASH_OUT to roi),
            currentOrientation = 1
        )
        val resolved = bundle[ControlId.TOGGLE_AUTO_CASH_OUT]
        assertTrue(resolved.isResolved)
        assertEquals(ResolutionLevel.CALIBRATED_ROI, resolved.source)
        assertEquals(RectBounds(270, 1680, 378, 1740), resolved.bounds)
    }

    // 16. Different screen aspect ratios scale & clamp normalized ROIs safely
    @Test
    fun scenario16_differentAspectRatios_scaleAndClampNormalizedRoi() {
        val refViewport = RectBounds(0, 0, 1080, 2400)
        val roi = NormalizedRoi.fromScreenBounds(RectBounds(108, 1440, 324, 1560), refViewport, orientation = 1)!!
        val tallerViewport = RectBounds(0, 0, 1440, 3040) // modest aspect difference
        val scaled = roi.toScreenBounds(tallerViewport, currentOrientation = 1)
        assertNotNull(scaled)
        assertTrue(scaled!!.left >= tallerViewport.left && scaled.right <= tallerViewport.right)
        assertTrue(scaled.top >= tallerViewport.top && scaled.bottom <= tallerViewport.bottom)
        assertEquals((0.10f * 1440).toInt(), scaled.left)
    }

    // 17. Screen orientation changes invalidate incompatible ROIs and cached verification
    @Test
    fun scenario17_orientationChange_invalidatesRoiAndCachedVerification() = runTest {
        val portraitVp = RectBounds(0, 0, 1080, 2400)
        val landscapeVp = RectBounds(0, 0, 2400, 1080)
        val roi = NormalizedRoi.fromScreenBounds(RectBounds(200, 1600, 360, 1680), portraitVp, orientation = 1)!!
        assertNull(roi.toScreenBounds(landscapeVp, currentOrientation = 2))

        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.ON
            targetValue = 1.10
            targetText = "1.10"
            viewportBounds = portraitVp
        }
        val manager = AutoCashOutVerificationManager()
        val ready = manager.evaluateLiveScan(baseConfig(target = 1.10), platform.buildScan(), platform.panelBounds, currentOrientation = 1)
        assertTrue(ready.isReadyToBet)

        platform.switchState = SwitchState.OFF
        platform.viewportBounds = landscapeVp
        val afterRotate = manager.evaluateLiveScan(baseConfig(target = 1.10), platform.buildScan(), platform.panelBounds, currentOrientation = 2)
        assertFalse(afterRotate.isReadyToBet)
        assertEquals(AutoCashOutNoticeKind.CONFIG_CHANGED, afterRotate.notice?.kind)
    }

    // 18. Game panel change triggers recheck
    @Test
    fun scenario18_gamePanelChange_triggersRecheck() {
        val platform = HybridFakePlatform().apply {
            panelIndex = 1
            switchState = SwitchState.ON
            targetValue = 1.10
            targetText = "1.10"
        }
        val manager = AutoCashOutVerificationManager()
        assertTrue(manager.evaluateLiveScan(baseConfig(target = 1.10), platform.buildScan(), platform.panelBounds).isReadyToBet)

        platform.panelIndex = 2
        platform.switchState = SwitchState.OFF
        val changed = manager.evaluateLiveScan(baseConfig(target = 1.10), platform.buildScan(), RectBounds(540, 1400, 1060, 2000))
        assertFalse(changed.isReadyToBet)
        assertEquals(AutoCashOutNoticeKind.CONFIG_CHANGED, changed.notice?.kind)
    }

    // 19. Unknown game requiring calibration -> NEEDS_CALIBRATION
    @Test
    fun scenario19_unknownGameWithoutControlsAfterOcr_reportsNeedsCalibration() {
        val scan = ScreenMap(
            timestampMs = 7_000L,
            packageName = "com.android.chrome",
            gameName = "UnknownCrashGame",
            detectedGameId = "unknown_crash",
            phase = GamePhase.BETTING_OPEN,
            betButton = UiTarget("bet_btn", RectBounds(680, 1750, 1000, 1950), text = "BET 20"),
            ocrEvidence = com.example.service.ocr.OcrEvidenceSummary(7_000L, listOf("phase"), emptyList()),
            viewportBounds = RectBounds(0, 0, 1080, 2400)
        )
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.evaluateLiveScan(baseConfig(target = 1.10), scan, RectBounds(40, 1400, 1040, 2000))
        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.NEEDS_CALIBRATION, outcome.snapshot.status)
        assertEquals(AutoCashOutNoticeKind.NEEDS_CALIBRATION, outcome.notice?.kind)
    }

    // 20. Repeated scans do not repeatedly toggle the switch
    @Test
    fun scenario20_repeatedScans_doNotRepeatedlyToggle() = runTest {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.OFF
            targetValue = 1.10
            targetText = "1.10"
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        repeat(5) {
            val out = manager.ensureConfiguredAndVerified(
                config = baseConfig(target = 1.10),
                scan = platform.buildScan(),
                preferredBounds = platform.panelBounds,
                driver = driver
            )
            assertTrue(out.isReadyToBet)
        }
        assertEquals(1, platform.switchTapCount.size)
    }

    // 21. Unverified config blocks dependent betting
    @Test
    fun scenario21_unverifiedConfig_blocksDependentBetting() = runTest {
        val platform = HybridFakePlatform().apply {
            controlsVisible = false
            treeEmpty = true
            hasTabs = false
        }
        val driver = AutoTouchDriver(platform)
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.ensureConfiguredAndVerified(
            config = baseConfig(target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds,
            driver = driver
        )
        assertFalse(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.TREE_EMPTY, outcome.snapshot.status)
        assertEquals(0, platform.betTapCount.size)
    }

    // 22. Normal betting remains unchanged when Auto Cash Out enforcement is off; visual tab comparator works
    @Test
    fun scenario22_normalBettingUnchangedAndVisualTabAnalyzerWorks() {
        val platform = HybridFakePlatform().apply {
            switchState = SwitchState.OFF
            activeTab = ActiveTabState.BET
        }
        val manager = AutoCashOutVerificationManager()
        val outcome = manager.evaluateLiveScan(
            config = baseConfig(enabled = false, target = 1.10),
            scan = platform.buildScan(),
            preferredBounds = platform.panelBounds
        )
        assertTrue(outcome.isReadyToBet)
        assertEquals(AutoCashOutConfigStatus.TAB_NOT_ACTIVE, outcome.snapshot.status)
        assertEquals(ActiveTabState.AUTO, SwitchVisualAnalyzer.detectActiveTab(makeSolidRegion(60), makeSolidRegion(210)))
        assertEquals(ActiveTabState.BET, SwitchVisualAnalyzer.detectActiveTab(makeSolidRegion(210), makeSolidRegion(60)))
    }
}
