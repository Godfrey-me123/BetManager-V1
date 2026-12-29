package com.example

import com.example.data.engine.AcoChipState
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.BetLifecycleState
import com.example.data.engine.UiPresentationMapper
import com.example.data.engine.UiSystemState
import com.example.data.engine.UiSystemStateStabilizer
import com.example.data.model.CashOutMode
import com.example.data.model.GameRecoveryState
import com.example.data.model.StrategyConfig
import com.example.service.FloatingHandsOverlayManager.Companion.BubbleSystemColorStabilizer
import com.example.service.GamePhase
import com.example.service.OverlayInfo
import com.example.service.SwitchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPresentationCoordinationTest {

    @Test
    fun resolveSystemState_coversAllSixSharedStatesAndColors() {
        assertEquals(
            UiSystemState.STOPPED,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = false,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.STOPPED,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = false,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.FINDING_GAME,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.REOPENING_GAME,
                cashOutMode = CashOutMode.GAME_ACO,
                acoChipState = AcoChipState.READY,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.ACO_SETUP,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.GAME_ACO,
                acoChipState = AcoChipState.SETUP,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.ACO_SETUP,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.GAME_ACO,
                acoChipState = AcoChipState.FIX_NEEDED,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.WATCHING,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.GAME_ACO,
                acoChipState = AcoChipState.READY,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.IN_ROUND,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.GAME_ACO,
                acoChipState = AcoChipState.READY,
                inRound = true
            )
        )
        assertEquals(
            UiSystemState.BLOCKED_SAFETY,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = false,
                isSafetyStopped = true,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.MANUAL,
                acoChipState = AcoChipState.OFF,
                inRound = false
            )
        )
        assertEquals(
            UiSystemState.BLOCKED_SAFETY,
            UiPresentationMapper.resolveSystemState(
                serviceConnected = true,
                isRunning = true,
                isAlarmActive = true,
                isSafetyStopped = false,
                recoveryState = GameRecoveryState.SESSION_ACTIVE,
                cashOutMode = CashOutMode.GAME_ACO,
                acoChipState = AcoChipState.READY,
                inRound = true
            )
        )

        assertEquals(0xFF6B7280.toInt(), UiSystemState.STOPPED.colorArgb)
        assertEquals(0xFFD97706.toInt(), UiSystemState.FINDING_GAME.colorArgb)
        assertEquals(0xFF2563EB.toInt(), UiSystemState.ACO_SETUP.colorArgb)
        assertEquals(0xFF16A34A.toInt(), UiSystemState.WATCHING.colorArgb)
        assertEquals(0xFF7C3AED.toInt(), UiSystemState.IN_ROUND.colorArgb)
        assertEquals(0xFFDC2626.toInt(), UiSystemState.BLOCKED_SAFETY.colorArgb)
    }

    @Test
    fun mapAcoChip_neverLeaksRawEnumNamesAndCoversOverlayOccluded() {
        val disabled = UiPresentationMapper.mapAcoChip(
            enabled = false,
            status = AutoCashOutConfigStatus.OVERLAY_OCCLUDED,
            switchState = SwitchState.OFF,
            requestedTarget = 2.5,
            verifiedTarget = null
        )
        assertEquals(AcoChipState.OFF, disabled.state)
        assertEquals("Off", disabled.chipText)

        val ready = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.READY,
            switchState = SwitchState.ON,
            requestedTarget = 2.5,
            verifiedTarget = 2.5
        )
        assertEquals(AcoChipState.READY, ready.state)
        assertTrue(ready.chipText.contains("Ready"))
        assertTrue(ready.chipText.contains("2.50×"))

        val occluded = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.OVERLAY_OCCLUDED,
            switchState = SwitchState.UNREADABLE,
            requestedTarget = 2.5,
            verifiedTarget = null
        )
        assertEquals(AcoChipState.FIX_NEEDED, occluded.state)
        assertEquals("Fix needed", occluded.chipText)
        assertTrue(occluded.shortReason.contains("Overlay blocking ACO", ignoreCase = true))

        val mismatch = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.VERIFY_MISMATCH,
            switchState = SwitchState.ON,
            requestedTarget = 2.5,
            verifiedTarget = 1.8
        )
        assertEquals(AcoChipState.FIX_NEEDED, mismatch.state)
        assertTrue(mismatch.shortReason.contains("1.80×"))
        assertTrue(mismatch.shortReason.contains("2.50×"))

        AutoCashOutConfigStatus.entries.forEach { status ->
            val chip = UiPresentationMapper.mapAcoChip(
                enabled = true,
                status = status,
                switchState = SwitchState.UNREADABLE,
                requestedTarget = 2.0,
                verifiedTarget = null
            )
            assertFalse("Raw enum leaked in chipText for $status", chip.chipText.contains(status.name))
            assertFalse("Raw enum leaked in shortReason for $status", chip.shortReason.contains(status.name))
        }
    }

    @Test
    fun cashOutMode_enforcesExclusivity() {
        val base = StrategyConfig(gameAutoCashOutEnabled = false, timedAutoCashOutEnabled = false)

        val gameAco = base.withCashOutMode(CashOutMode.GAME_ACO)
        assertTrue(gameAco.gameAutoCashOutEnabled)
        assertFalse(gameAco.timedAutoCashOutEnabled)
        assertEquals(CashOutMode.GAME_ACO, gameAco.resolvedCashOutMode())

        val timed = gameAco.withCashOutMode(CashOutMode.TIMED)
        assertFalse(timed.gameAutoCashOutEnabled)
        assertTrue(timed.timedAutoCashOutEnabled)
        assertEquals(CashOutMode.TIMED, timed.resolvedCashOutMode())

        val manual = timed.withCashOutMode(CashOutMode.MANUAL)
        assertFalse(manual.gameAutoCashOutEnabled)
        assertFalse(manual.timedAutoCashOutEnabled)
        assertEquals(CashOutMode.MANUAL, manual.resolvedCashOutMode())
    }

    @Test
    fun buildRecoveryStrip_formatsDebtAndClearedStateOnlyWhenZero() {
        val withDebt = UiPresentationMapper.buildRecoveryStrip(
            baseStake = 10.0,
            nextStake = 20.0,
            consecutiveLosses = 2,
            recoveryDeficit = 30.0,
            currency = "KES",
            debtJustCleared = true
        )
        assertTrue(withDebt.hasDebt)
        assertFalse(withDebt.debtJustCleared)
        assertTrue(withDebt.toHomeLine().contains("Base 10.00 KES → Next 20.00 KES"))
        assertTrue(withDebt.toHomeLine().contains("Losses 2"))
        assertTrue(withDebt.toHomeLine().contains("Debt 30.00 KES"))
        assertTrue(withDebt.toOverlayLine().contains("L:2"))

        val cleared = UiPresentationMapper.buildRecoveryStrip(
            baseStake = 10.0,
            nextStake = 10.0,
            consecutiveLosses = 0,
            recoveryDeficit = 0.0,
            currency = "KES",
            debtJustCleared = true
        )
        assertFalse(cleared.hasDebt)
        assertTrue(cleared.debtJustCleared)
        assertTrue(cleared.toHomeLine().contains("Losses 0"))
        assertTrue(cleared.toHomeLine().contains("Debt 0"))
    }

    @Test
    fun resolveShortSubtitle_staysConciseAndHonorsPriority() {
        val acoReady = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.READY,
            switchState = SwitchState.ON,
            requestedTarget = 2.0,
            verifiedTarget = 2.0
        )

        val alarmSub = UiPresentationMapper.resolveShortSubtitle(
            uiState = UiSystemState.BLOCKED_SAFETY,
            isAlarmActive = true,
            activeAlarmTitle = "9 Lows Hit",
            acoPresentation = acoReady,
            rawStatusLine = "A very long raw status line that should never compete as headline text",
            isScanStale = true,
            lastScanAgeMs = 8000L,
            debtJustCleared = true
        )
        assertEquals("Alarm: 9 Lows Hit", alarmSub)

        val staleSub = UiPresentationMapper.resolveShortSubtitle(
            uiState = UiSystemState.WATCHING,
            isAlarmActive = false,
            activeAlarmTitle = null,
            acoPresentation = acoReady,
            rawStatusLine = "Auto Cash Out READY — monitoring",
            isScanStale = true,
            lastScanAgeMs = 4200L
        )
        assertEquals("Scan paused (4s)", staleSub)

        val clearedSub = UiPresentationMapper.resolveShortSubtitle(
            uiState = UiSystemState.WATCHING,
            isAlarmActive = false,
            activeAlarmTitle = null,
            acoPresentation = acoReady,
            rawStatusLine = "Monitoring",
            isScanStale = false,
            lastScanAgeMs = 0L,
            debtJustCleared = true
        )
        assertEquals("Debt cleared — back to base stake", clearedSub)

        val longInRound = UiPresentationMapper.resolveShortSubtitle(
            uiState = UiSystemState.IN_ROUND,
            isAlarmActive = false,
            activeAlarmTitle = null,
            acoPresentation = acoReady,
            rawStatusLine = "WARNING: This is an exceptionally long diagnostic message from the engine that must be truncated",
            isScanStale = false,
            lastScanAgeMs = 0L
        )
        assertTrue(longInRound.length <= 44)
        assertTrue(longInRound.endsWith("…"))
    }

    @Test
    fun bubbleSystemColorStabilizer_debouncesTransientLowConfidenceOnly() {
        val stabilizer = BubbleSystemColorStabilizer(
            transientDropHoldMs = 1_200L,
            transientDropConsecutiveFrames = 2
        )
        val readyChip = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.READY,
            switchState = SwitchState.ON,
            requestedTarget = 2.0,
            verifiedTarget = 2.0
        )
        val lowConfChip = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE,
            switchState = SwitchState.UNREADABLE,
            requestedTarget = 2.0,
            verifiedTarget = null
        )
        val mismatchChip = UiPresentationMapper.mapAcoChip(
            enabled = true,
            status = AutoCashOutConfigStatus.VERIFY_MISMATCH,
            switchState = SwitchState.ON,
            requestedTarget = 2.0,
            verifiedTarget = 1.5
        )

        val baseInfo = OverlayInfo(
            serviceConnected = true,
            isRunning = true,
            gameAutoCashOutEnabled = true,
            gameAutoCashOutState = SwitchState.ON,
            gameAutoCashOutStatus = AutoCashOutConfigStatus.READY,
            phase = GamePhase.BETTING_OPEN,
            betLifecycleState = BetLifecycleState.WAITING_FOR_SIGNAL
        )

        // Establish WATCHING (green)
        assertEquals(
            UiSystemState.WATCHING.colorArgb,
            stabilizer.resolve(baseInfo, UiSystemState.WATCHING, readyChip, nowMs = 1000L)
        )

        // Brief transient SCAN_LOW_CONFIDENCE holds green
        val lowConfInfo = baseInfo.copy(
            gameAutoCashOutState = SwitchState.UNREADABLE,
            gameAutoCashOutStatus = AutoCashOutConfigStatus.SCAN_LOW_CONFIDENCE
        )
        assertEquals(
            UiSystemState.WATCHING.colorArgb,
            stabilizer.resolve(lowConfInfo, UiSystemState.ACO_SETUP, lowConfChip, nowMs = 1300L)
        )

        // Hard mismatch flips immediately to ACO_SETUP (blue)
        val mismatchInfo = baseInfo.copy(gameAutoCashOutStatus = AutoCashOutConfigStatus.VERIFY_MISMATCH)
        assertEquals(
            UiSystemState.ACO_SETUP.colorArgb,
            stabilizer.resolve(mismatchInfo, UiSystemState.ACO_SETUP, mismatchChip, nowMs = 1350L)
        )

        // Back to WATCHING, then sustained SCAN_LOW_CONFIDENCE past 1200ms flips to ACO_SETUP
        assertEquals(
            UiSystemState.WATCHING.colorArgb,
            stabilizer.resolve(baseInfo, UiSystemState.WATCHING, readyChip, nowMs = 2000L)
        )
        assertEquals(
            UiSystemState.WATCHING.colorArgb,
            stabilizer.resolve(lowConfInfo, UiSystemState.ACO_SETUP, lowConfChip, nowMs = 2500L)
        )
        assertEquals(
            UiSystemState.ACO_SETUP.colorArgb,
            stabilizer.resolve(lowConfInfo, UiSystemState.ACO_SETUP, lowConfChip, nowMs = 3800L)
        )

        // Alarm / safety flips immediately to red
        val alarmInfo = baseInfo.copy(isAlarmActive = true)
        assertEquals(
            UiSystemState.BLOCKED_SAFETY.colorArgb,
            stabilizer.resolve(alarmInfo, UiSystemState.BLOCKED_SAFETY, readyChip, nowMs = 3850L)
        )
    }

    @Test
    fun uiSystemStateStabilizer_suppressesNonHardAcoFlickers_acrossHomeAndOverlay() {
        val stabilizer = UiSystemStateStabilizer(
            transientDropHoldMs = 1_800L,
            transientDropConsecutiveFrames = 3
        )
        // Start in WATCHING
        assertEquals(
            UiSystemState.WATCHING,
            stabilizer.resolveState(
                rawState = UiSystemState.WATCHING,
                acoChipState = AcoChipState.READY,
                acoStatus = AutoCashOutConfigStatus.READY,
                acoSwitchState = SwitchState.ON,
                nowMs = 1_000L
            )
        )
        // Consecutive non-hard misses (NOT_DETECTED, TAB_NOT_ACTIVE, TREE_EMPTY) within < 1.8s hold WATCHING
        val transientStatuses = listOf(
            AutoCashOutConfigStatus.NOT_DETECTED,
            AutoCashOutConfigStatus.TAB_NOT_ACTIVE,
            AutoCashOutConfigStatus.TREE_EMPTY
        )
        transientStatuses.forEachIndexed { idx, status ->
            assertEquals(
                "Transient $status must hold WATCHING during brief flicker",
                UiSystemState.WATCHING,
                stabilizer.resolveState(
                    rawState = UiSystemState.ACO_SETUP,
                    acoChipState = AcoChipState.SETUP,
                    acoStatus = status,
                    acoSwitchState = SwitchState.UNREADABLE,
                    nowMs = 1_200L + idx * 400L
                )
            )
        }
        // Sustained >= 1.8s and >= 3 frames flips to ACO_SETUP
        assertEquals(
            UiSystemState.ACO_SETUP,
            stabilizer.resolveState(
                rawState = UiSystemState.ACO_SETUP,
                acoChipState = AcoChipState.SETUP,
                acoStatus = AutoCashOutConfigStatus.VERIFYING,
                acoSwitchState = SwitchState.UNREADABLE,
                nowMs = 3_100L
            )
        )
        // Return to IN_ROUND, then switch OFF (hard failure) flips immediately
        assertEquals(
            UiSystemState.IN_ROUND,
            stabilizer.resolveState(
                rawState = UiSystemState.IN_ROUND,
                acoChipState = AcoChipState.READY,
                acoStatus = AutoCashOutConfigStatus.READY,
                acoSwitchState = SwitchState.ON,
                nowMs = 3_500L
            )
        )
        assertEquals(
            UiSystemState.ACO_SETUP,
            stabilizer.resolveState(
                rawState = UiSystemState.ACO_SETUP,
                acoChipState = AcoChipState.FIX_NEEDED,
                acoStatus = AutoCashOutConfigStatus.ENABLED,
                acoSwitchState = SwitchState.OFF,
                nowMs = 3_600L
            )
        )
    }
}
