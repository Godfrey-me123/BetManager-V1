package com.example

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.BetManagerRepository
import com.example.diagnostics.AppDiagnostics
import com.example.diagnostics.TerminationClassification
import com.example.service.ScreenEarnerAccessibilityService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression tests for the silent-application-closure investigation, focused on exit paths:
 * - A normal launch / background / foreground cycle never requests an exit.
 * - An activity that is finished without an exit request is recorded as such and is never
 *   promoted to an intentional exit.
 * - ACTION_EXIT_APP is applied exactly once and is consumed so a re-delivered or restored
 *   intent cannot silently finish the app again.
 * - The deliberate exit path records its provenance and stays distinguishable from a crash.
 * - Non-fatal failures never overwrite fatal crash evidence or get classified as a crash.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SilentClosureExitPathFreshTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppDiagnostics.clearDiagnostics(context)
        BetManagerRepository.setAppExited(context, false)
        ScreenEarnerAccessibilityService.syncExitedFromRepository(false)
    }

    @After
    fun tearDown() {
        BetManagerRepository.setAppExited(context, false)
        ScreenEarnerAccessibilityService.syncExitedFromRepository(false)
        AppDiagnostics.clearDiagnostics(context)
    }

    @Test
    fun backgroundForegroundCycle_neverRequestsExit() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()

        controller.pause().stop().start().resume()

        assertFalse("Background/foreground must not finish the activity", activity.isFinishing)
        assertFalse("Background/foreground must not persist an exit", BetManagerRepository.isAppExited(context))
        assertFalse("Background/foreground must not set the exited mirror", ScreenEarnerAccessibilityService.exited)
        assertEquals("", AppDiagnostics.getLastExitRequestSource(context))
        assertFalse(AppDiagnostics.getLifecycleBreadcrumbs(context).any { it.contains("performFullExit") })
    }

    @Test
    fun activityFinishedWithoutExitRequest_isRecordedAndNotTreatedAsIntentionalExit() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()

        activity.finish()
        controller.pause().stop().destroy()

        val breadcrumbs = AppDiagnostics.getLifecycleBreadcrumbs(context)
        assertTrue(
            "A finish without an exit request must leave an explicit evidence breadcrumb",
            breadcrumbs.any { it.contains("MainActivity.finishWithoutExitRequest") }
        )
        assertFalse("A non-explicit finish must never run the full-exit path", breadcrumbs.any { it.contains("performFullExit") })
        assertFalse("A non-explicit finish must not persist an exit", BetManagerRepository.isAppExited(context))
        assertEquals(TerminationClassification.NORMAL_OR_UNKNOWN, AppDiagnostics.classifyPreviousTermination(context))
    }

    @Test
    fun exitIntent_isConsumedOnceAndCannotFinishActivityAgainOnResume() {
        val exitIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_EXIT_APP
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, exitIntent).create()
        val activity = controller.get()

        assertTrue("ACTION_EXIT_APP must finish the activity", activity.isFinishing)
        assertNull("The exit action must be consumed so it cannot be replayed", activity.intent?.action)
        assertEquals("action_exit_app", AppDiagnostics.getLastExitRequestSource(context))

        controller.start().resume()

        val handleCount = AppDiagnostics.getLifecycleBreadcrumbs(context)
            .count { it.contains("MainActivity.handleExitIntent") }
        assertEquals("A consumed exit intent must not be handled again", 1, handleCount)
    }

    @Test
    fun deliberateExit_recordsProvenanceAndIsDistinguishableFromCrash() {
        ScreenEarnerAccessibilityService.performFullExit(
            context,
            relaunchExit = false,
            source = "regression_test_exit"
        )

        assertEquals("regression_test_exit", AppDiagnostics.getLastExitRequestSource(context))
        assertTrue("Explicit exit must persist the exited state", BetManagerRepository.isAppExited(context))
        assertTrue("Explicit exit must flip the in-memory mirror", ScreenEarnerAccessibilityService.exited)
        assertEquals(
            TerminationClassification.INTENTIONAL_EXIT,
            AppDiagnostics.classifyPreviousTermination(context)
        )
        assertNull("An intentional exit must not fabricate a crash report", AppDiagnostics.getLastFatalCrashReport(context))
        assertTrue(
            AppDiagnostics.getLifecycleBreadcrumbs(context).any {
                it.contains("performFullExit") && it.contains("regression_test_exit")
            }
        )
    }

    @Test
    fun finishFromExit_marksIntentionalExitAndFinishesActivity() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()

        activity.finishFromExit()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertTrue("The explicit exit path must finish the activity", activity.isFinishing)
        assertTrue(
            AppDiagnostics.getLifecycleBreadcrumbs(context).any { it.contains("MainActivity.finishFromExit") }
        )
    }

    @Test
    fun nonFatalFailure_isNotClassifiedAsCrashAndKeepsFatalEvidence() {
        val fatal = IllegalStateException("fatal")
        AppDiagnostics.persistCrashReport(
            context = context,
            source = AppDiagnostics.SOURCE_UNCAUGHT_EXCEPTION,
            threadName = "main",
            throwable = fatal
        )
        val fatalReport = AppDiagnostics.getLastFatalCrashReport(context)
        assertNotNull("Fatal crash must be stored separately", fatalReport)
        assertEquals("java.lang.IllegalStateException", fatalReport!!.exceptionType)

        AppDiagnostics.recordNonFatalCrash(context, "OverlayManager.update", RuntimeException("benign"))

        val lastFatal = AppDiagnostics.getLastFatalCrashReport(context)
        assertNotNull("A non-fatal record must never overwrite the fatal crash evidence", lastFatal)
        assertEquals("fatal", lastFatal!!.message)
        assertEquals(TerminationClassification.CRASH, AppDiagnostics.classifyPreviousTermination(context))
    }

    @Test
    fun nonFatalOnly_isNotReportedAsCrash() {
        AppDiagnostics.recordNonFatalCrash(context, "OverlayManager.update", RuntimeException("benign"))

        assertNull(AppDiagnostics.getLastFatalCrashReport(context))
        assertEquals(
            TerminationClassification.NORMAL_OR_UNKNOWN,
            AppDiagnostics.classifyPreviousTermination(context)
        )
    }

    @Test
    fun crashHistory_keepsRecentReportsNewestFirst() {
        repeat(7) { index ->
            AppDiagnostics.persistCrashReport(
                context = context,
                source = AppDiagnostics.SOURCE_UNCAUGHT_EXCEPTION,
                threadName = "main",
                throwable = IllegalStateException("crash-$index")
            )
        }

        val history = AppDiagnostics.getCrashHistory(context)
        assertEquals("History must be capped", 5, history.size)
        assertEquals("crash-6", history.first().message)
        assertTrue(history.all { it.isFatal })
    }
}
