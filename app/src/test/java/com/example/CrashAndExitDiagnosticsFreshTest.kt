package com.example

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.LogCategory
import com.example.data.model.RoundRecord
import com.example.diagnostics.AppDiagnostics
import com.example.diagnostics.TerminationClassification
import com.example.service.FloatingHandsOverlayManager
import com.example.service.ScreenEarnerAccessibilityService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression tests for silent app closure investigation & diagnostics:
 * - Crash reports persist all required context fields and never swallow exceptions.
 * - Termination classification distinguishes CRASH, ANR, PROCESS_TERMINATION, and INTENTIONAL_EXIT.
 * - Repeated MainActivity launches, background/foreground transitions, and config recreation
 *   never trigger performFullExit() or mark intentionalExit = true.
 * - Explicit ACTION_EXIT_APP marks intentionalExit = true and finishes the activity.
 * - Database operations and BubbleColorSmoother remain safe under repeated cycles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CrashAndExitDiagnosticsFreshTest {

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppDiagnostics.clearDiagnostics(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
    }

    @After
    fun tearDown() {
        database.close()
        AppDiagnostics.clearDiagnostics(context)
    }

    @Test
    fun crashReport_persistsAllRequiredContextAndStackTrace() {
        AppDiagnostics.setActiveScreen("strategy")
        AppDiagnostics.setAccessibilityConnected(context, true)
        AppDiagnostics.setProcessRecreated(context, true)
        AppDiagnostics.setIntentionalExit(context, false)
        AppDiagnostics.recordLifecycleEvent(context, "MainActivity.onResume", "tab=strategy")

        val boom = IllegalStateException("simulated fatal state")
        val saved = AppDiagnostics.persistCrashReport(
            context = context,
            source = "UNCAUGHT_EXCEPTION",
            threadName = "main",
            throwable = boom
        )
        assertTrue(saved.timestampMs > 0L)

        val loaded = AppDiagnostics.getLastCrashReport(context)
        assertNotNull("Crash report must survive persistence round-trip", loaded)
        assertEquals("java.lang.IllegalStateException", loaded!!.exceptionType)
        assertEquals("simulated fatal state", loaded.message)
        assertTrue("Stack trace must contain exception message", loaded.stackTrace.contains("simulated fatal state"))
        assertEquals("strategy", loaded.activeScreen)
        assertEquals(true, loaded.accessibilityConnected)
        assertEquals(true, loaded.processRecreated)
        assertEquals(false, loaded.intentionalExit)
        assertEquals("ACCESSIBILITY_CONNECTED", loaded.backgroundServiceState)
        assertTrue("Last lifecycle event must be captured", loaded.lastLifecycleEvent.contains("MainActivity.onResume"))
        assertTrue("Java heap max MB must be populated", loaded.javaHeapMaxMb > 0L)

        val breadcrumbs = AppDiagnostics.getLifecycleBreadcrumbs(context)
        assertTrue(breadcrumbs.any { it.contains("MainActivity.onResume") })
        assertTrue(breadcrumbs.any { it.contains("CRASH_RECORDED:UNCAUGHT_EXCEPTION") })
    }

    @Test
    fun coroutineException_isPersistedAndDistinguishableFromProcessTermination() {
        AppDiagnostics.setIntentionalExit(context, false)
        AppDiagnostics.recordCoroutineException(context, "TestScope", NullPointerException("null ref"))

        val report = AppDiagnostics.getLastCrashReport(context)
        assertNotNull(report)
        assertEquals("COROUTINE_EXCEPTION:TestScope", report!!.source)
        assertEquals("java.lang.NullPointerException", report.exceptionType)
        assertEquals(TerminationClassification.CRASH, AppDiagnostics.classifyPreviousTermination(context))
    }

    @Test
    fun terminationClassification_distinguishesCrashAnrProcessKillAndIntentionalExit() {
        assertEquals(
            TerminationClassification.CRASH,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_CRASH, wasIntentionalExit = false, hasMatchingCrashReport = false)
        )
        assertEquals(
            TerminationClassification.CRASH,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_CRASH_NATIVE, wasIntentionalExit = false, hasMatchingCrashReport = false)
        )
        assertEquals(
            TerminationClassification.CRASH,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_EXIT_SELF, wasIntentionalExit = true, hasMatchingCrashReport = true)
        )
        assertEquals(
            TerminationClassification.ANR,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_ANR, wasIntentionalExit = false, hasMatchingCrashReport = false)
        )
        assertEquals(
            TerminationClassification.PROCESS_TERMINATION,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_LOW_MEMORY, wasIntentionalExit = false, hasMatchingCrashReport = false)
        )
        assertEquals(
            TerminationClassification.PROCESS_TERMINATION,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_SIGNALED, wasIntentionalExit = false, hasMatchingCrashReport = false)
        )
        assertEquals(
            TerminationClassification.PROCESS_TERMINATION,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_EXIT_SELF, wasIntentionalExit = false, hasMatchingCrashReport = false)
        )
        assertEquals(
            TerminationClassification.INTENTIONAL_EXIT,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_EXIT_SELF, wasIntentionalExit = true, hasMatchingCrashReport = false)
        )
        assertEquals(
            TerminationClassification.INTENTIONAL_EXIT,
            AppDiagnostics.classifyExitReason(AppDiagnostics.REASON_USER_REQUESTED, wasIntentionalExit = true, hasMatchingCrashReport = false)
        )
    }

    @Test
    fun repeatedLaunchesAndBackgroundForegroundTransitions_neverTriggerFullExit() {
        repeat(3) { cycle ->
            val controller = Robolectric.buildActivity(MainActivity::class.java)
                .create()
                .start()
                .resume()
            val activity = controller.get()
            assertFalse("Cycle $cycle: normal launch must not finish activity", activity.isFinishing)
            assertFalse("Cycle $cycle: normal launch must not set exited=true", ScreenEarnerAccessibilityService.exited)

            controller.pause().stop().start().resume()
            assertFalse("Cycle $cycle: background/foreground must not finish activity", activity.isFinishing)
            assertFalse("Cycle $cycle: background/foreground must not trigger full exit", ScreenEarnerAccessibilityService.exited)

            controller.pause().stop().destroy()
            assertFalse("Cycle $cycle: normal destroy without explicit exit must not set exited=true", ScreenEarnerAccessibilityService.exited)
        }

        val breadcrumbs = AppDiagnostics.getLifecycleBreadcrumbs(context)
        assertTrue(breadcrumbs.any { it.contains("MainActivity.onCreate") })
        assertTrue(breadcrumbs.any { it.contains("MainActivity.onResume") })
        assertTrue(breadcrumbs.any { it.contains("MainActivity.onPause") })
        assertTrue(breadcrumbs.any { it.contains("MainActivity.onStop") })
        assertTrue(breadcrumbs.any { it.contains("MainActivity.onDestroy") })
        assertFalse("Normal lifecycle must never call performFullExit", breadcrumbs.any { it.contains("performFullExit") })
    }

    @Test
    fun explicitActionExitAppIntent_marksIntentionalExitAndFinishesActivity() {
        val exitIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_EXIT_APP
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, exitIntent).create()
        val activity = controller.get()
        assertTrue("ACTION_EXIT_APP must finish activity", activity.isFinishing)
        assertEquals(TerminationClassification.INTENTIONAL_EXIT, AppDiagnostics.classifyPreviousTermination(context))
        assertTrue(AppDiagnostics.getLifecycleBreadcrumbs(context).any { it.contains("MainActivity.handleExitIntent") })
    }

    @Test
    fun databaseOperationsAndBubbleColorSmoother_doNotThrowUnderRepeatedCycles() = runBlocking {
        repository.ensureInitialized()
        repeat(10) { i ->
            repository.recordRound(
                RoundRecord(
                    roundId = "DIAG-$i",
                    timestampMs = System.currentTimeMillis(),
                    crashMultiplier = 1.5 + i * 0.1,
                    stakePlaced = 10.0,
                    targetMultiplier = 2.0,
                    won = i % 2 == 0,
                    profitDelta = if (i % 2 == 0) 10.0 else -10.0,
                    strategyName = "DiagTest",
                    siteName = "https://www.betpawa.com"
                )
            )
            repository.log(LogCategory.DETECTION, "diag_event_$i", "ok")
        }
        assertEquals(10, repository.getRecentRounds().size)

        val stabilizer = FloatingHandsOverlayManager.Companion.BubbleColorStabilizer(
            transientDropHoldMs = 100L,
            transientDropConsecutiveFrames = 2
        )
        val readyInfo = com.example.service.OverlayInfo(
            isRunning = true,
            statusLine = "Ready",
            gameLine = "Aviator",
            balanceText = "1000",
            stakeText = "10",
            baseStakeText = "10",
            lossStreak = 0,
            phaseText = "betting open",
            multiplierText = "",
            latestCrashText = "1.50x",
            monitoredCrashes = 1,
            lastResults = emptyList(),
            handState = com.example.data.engine.FloatingHandState.WAITING,
            betTargetDetected = true,
            handAutoBetEnabled = true,
            keepScreenAwake = false,
            canEditStake = false,
            serviceConnected = true
        )
        val waitingInfo = readyInfo.copy(isScanStale = true)
        val readyColor = stabilizer.resolve(readyInfo, nowMs = 1_000L)
        assertEquals(readyColor, stabilizer.resolve(waitingInfo, nowMs = 1_050L))
        val waitingColor = stabilizer.resolve(waitingInfo, nowMs = 1_200L)
        assertTrue("Expected bubble color stabilizer to transition without throwing", waitingColor != 0)
    }
}
