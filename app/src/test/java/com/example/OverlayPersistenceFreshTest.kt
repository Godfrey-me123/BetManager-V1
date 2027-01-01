package com.example

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.reflect.Proxy
import java.time.Duration
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.FloatingHandState
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.GameRecoveryState
import com.example.service.FloatingHandsOverlayManager
import com.example.service.GamePhase
import com.example.service.OverlayInfo
import com.example.service.SwitchState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Verifies exclusive user control over overlay visibility and guarantees that no app process,
 * engine transition, ACO pass-through, keyboard state, config change, or service teardown
 * ever hides, removes, dims, or auto-collapses overlays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OverlayPersistenceFreshTest {

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var manager: FloatingHandsOverlayManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        manager = FloatingHandsOverlayManager(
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
    }

    @After
    fun tearDown() {
        manager.hideByUser()
        shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun hideTemporarily_appliesPassThroughOnly_withoutRemovingOrDimmingViews() = runBlocking {
        manager.isKeyboardVisibleProvider = { true }
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        val bubbleBefore: TextView? = ReflectionHelpers.getField(manager, "bubbleView")
        val betHandBefore: TextView? = ReflectionHelpers.getField(manager, "betHandView")
        assertNotNull("Bubble must be present", bubbleBefore)
        assertNotNull("BET hand must be present", betHandBefore)

        assertTrue(manager.hideTemporarilyForBounds(null))
        shadowOf(Looper.getMainLooper()).idle()

        val menuParams: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "layoutParams")
        val betParams: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "betHandLayoutParams")
        assertTrue(
            "Menu should have FLAG_NOT_TOUCHABLE during interaction",
            (menuParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
        )
        assertTrue(
            "BET hand should have FLAG_NOT_TOUCHABLE during interaction",
            (betParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
        )
        assertTrue("Overlay must stay visible", manager.isVisible)
        assertEquals(1.0f, betHandBefore!!.alpha, 0.001f)
        assertEquals(1.0f, betHandBefore.scaleX, 0.001f)
        assertEquals(1.0f, betHandBefore.scaleY, 0.001f)

        assertTrue(manager.restoreAfterInteraction(waitForKeyboardClose = true))
        shadowOf(Looper.getMainLooper()).idle()

        val menuParamsAfter: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "layoutParams")
        val betParamsAfter: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "betHandLayoutParams")
        assertEquals(0, menuParamsAfter.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertEquals(0, betParamsAfter.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertTrue("Overlay must stay visible after restore", manager.isVisible)
    }

    @Test
    fun setPassThrough_keepsHandsFullOpacityAndScale() {
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        manager.setPassThrough(isPassThrough = true, betHandDim = true, cashOutHandDim = true)
        shadowOf(Looper.getMainLooper()).idle()

        val betHand: TextView? = ReflectionHelpers.getField(manager, "betHandView")
        val betParams: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "betHandLayoutParams")
        assertNotNull(betHand)
        assertTrue((betParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertEquals(1.0f, betHand!!.alpha, 0.001f)
        assertEquals(1.0f, betHand.scaleX, 0.001f)
        assertEquals(1.0f, betHand.scaleY, 0.001f)

        manager.setPassThrough(isPassThrough = false, betHandDim = false, cashOutHandDim = false)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, betParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }

    @Test
    fun update_startingEngineDoesNotAutoCollapseExpandedPanel() {
        manager.showByUser()
        manager.setExpanded(true)
        shadowOf(Looper.getMainLooper()).idle()

        val panelBefore: LinearLayout? = ReflectionHelpers.getField(manager, "panelView")
        assertNotNull("Expanded panel must be shown", panelBefore)

        manager.update(OverlayInfo(isRunning = false))
        manager.update(OverlayInfo(isRunning = true, isAlarmActive = false, statusLine = "Monitoring"))
        shadowOf(Looper.getMainLooper()).idle()

        val panelAfter: LinearLayout? = ReflectionHelpers.getField(manager, "panelView")
        val bubbleAfter: TextView? = ReflectionHelpers.getField(manager, "bubbleView")
        assertNotNull("Expanded panel must NOT auto-collapse on start", panelAfter)
        assertNull("Bubble must not replace expanded panel automatically", bubbleAfter)
        assertTrue(manager.isVisible)
    }

    @Test
    fun update_acrossStatesErrorsAlarmsAndRecovery_neverHidesOverlays() {
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        val states = listOf(
            OverlayInfo(isRunning = true, phase = GamePhase.BETTING_OPEN, handState = FloatingHandState.READY),
            OverlayInfo(isRunning = true, phase = GamePhase.IN_FLIGHT, handState = FloatingHandState.LOCKED),
            OverlayInfo(isRunning = true, isAlarmActive = true, activeAlarmTitle = "Target Hit"),
            OverlayInfo(isRunning = false, serviceConnected = false, statusLine = "Error"),
            OverlayInfo(isRunning = true, recoveryState = GameRecoveryState.GAME_MISSING),
            OverlayInfo(isRunning = true, recoveryState = GameRecoveryState.REOPENING_GAME),
            OverlayInfo(isRunning = true, recoveryState = GameRecoveryState.RECOVERY_FAILED),
            OverlayInfo(
                isRunning = true,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutState = SwitchState.UNREADABLE,
                gameAutoCashOutStatus = AutoCashOutConfigStatus.VERIFICATION_FAILED
            ),
            OverlayInfo(isRunning = true, timedAutoCashOutEnabled = true)
        )
        states.forEach { info ->
            manager.update(info)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Overlay must remain visible across update=$info", manager.isVisible)
        }
        assertNotNull(
            "Timed cash-out hand should be visible when TIMED mode is active",
            ReflectionHelpers.getField<TextView?>(manager, "cashOutHandView")
        )
    }

    @Test
    fun show_doesNotOverrideExplicitUserHide_untilShowByUserCalled() {
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(manager.isVisible)

        manager.hideByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(manager.isVisible)
        assertTrue(manager.isUserHidden)

        // Automatic show(), update(), and onConfigurationChanged() must NOT override user hide.
        manager.show()
        manager.update(OverlayInfo(isRunning = true))
        manager.onConfigurationChanged()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Automatic show() must never override explicit user hide", manager.isVisible)
        assertTrue(manager.isUserHidden)

        // Only explicit showByUser() restores visibility.
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("showByUser() must restore overlay visibility", manager.isVisible)
        assertFalse(manager.isUserHidden)
    }

    @Test
    fun destroyForServiceTeardown_preservesUserVisibility_andReattachesOnShow() {
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(manager.isVisible)

        manager.destroyForServiceTeardown()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Views should be detached during teardown", manager.isVisible)
        assertFalse("Service teardown must NOT mark overlay user-hidden", manager.isUserHidden)

        manager.show()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Overlays must automatically reattach on service reconnect", manager.isVisible)
    }

    @Test
    fun onConfigurationChanged_clampsCoordinatesAndKeepsOverlayVisible() {
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        val menuParams: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "layoutParams")
        val betParams: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "betHandLayoutParams")
        menuParams.x = 99_999
        menuParams.y = 99_999
        betParams.x = -500
        betParams.y = 99_999

        manager.onConfigurationChanged()
        shadowOf(Looper.getMainLooper()).idle()

        val dm = context.resources.displayMetrics
        assertTrue("Menu X should be clamped within display", menuParams.x in 0..dm.widthPixels)
        assertTrue("Menu Y should be clamped within display", menuParams.y in 0..dm.heightPixels)
        assertTrue("BET hand X should be clamped >= 0", betParams.x >= 0)
        assertTrue("BET hand Y should be clamped within display", betParams.y in 0..dm.heightPixels)
        assertTrue("Overlays must remain visible after config change", manager.isVisible)
    }

    @Test
    fun setExpanded_togglesCleanlyWithoutLosingMenuView() {
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        repeat(4) {
            manager.setExpanded(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull("Panel must exist when expanded", ReflectionHelpers.getField<View?>(manager, "panelView"))

            manager.setExpanded(false)
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull("Bubble must exist when collapsed", ReflectionHelpers.getField<View?>(manager, "bubbleView"))
        }
    }

    @Test
    fun showByUser_marksEverAttachedSynchronously_andSelfHealsOnUnexpectedDetachWithoutUpdate() {
        val realWm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        val bubbleBefore: TextView = ReflectionHelpers.getField(manager, "bubbleView")!!
        val betHandBefore: TextView = ReflectionHelpers.getField(manager, "betHandView")!!
        assertTrue(
            "bubbleEverAttached must be set even when attach callback fires synchronously",
            ReflectionHelpers.getField(manager, "bubbleEverAttached")
        )
        assertTrue(
            "betHandEverAttached must be set even when attach callback fires synchronously",
            ReflectionHelpers.getField(manager, "betHandEverAttached")
        )

        // Simulate WindowManager unexpectedly detaching both views (no update() call follows).
        realWm.removeView(bubbleBefore)
        realWm.removeView(betHandBefore)
        shadowOf(Looper.getMainLooper()).idle()

        val bubbleAfter: TextView? = ReflectionHelpers.getField(manager, "bubbleView")
        val betHandAfter: TextView? = ReflectionHelpers.getField(manager, "betHandView")
        assertNotNull("Bubble must auto-reattach after unexpected detach", bubbleAfter)
        assertNotNull("BET hand must auto-reattach after unexpected detach", betHandAfter)
        assertTrue("Reattached bubble must be a fresh attached instance", bubbleAfter !== bubbleBefore)
        assertTrue("Reattached BET hand must be a fresh attached instance", betHandAfter !== betHandBefore)
        assertTrue(bubbleAfter!!.isAttachedToWindow)
        assertTrue(betHandAfter!!.isAttachedToWindow)
    }

    @Test
    fun watchdog_healsCorruptedVisibilityAndAlphaAndMissingTimedCashOutHand() {
        manager.showByUser()
        manager.update(OverlayInfo(isRunning = true, timedAutoCashOutEnabled = true))
        shadowOf(Looper.getMainLooper()).idle()

        val bubble: TextView = ReflectionHelpers.getField(manager, "bubbleView")!!
        val betHand: TextView = ReflectionHelpers.getField(manager, "betHandView")!!
        val cashOutHand: TextView = ReflectionHelpers.getField(manager, "cashOutHandView")!!

        // Corrupt visibility and alpha directly.
        bubble.visibility = View.GONE
        betHand.alpha = 0f
        cashOutHand.visibility = View.INVISIBLE

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_600L))

        assertEquals(View.VISIBLE, bubble.visibility)
        assertEquals(1.0f, betHand.alpha, 0.001f)
        assertEquals(View.VISIBLE, cashOutHand.visibility)
    }

    @Test
    fun transientAddViewFailure_retriesWithBackoffAndRecoversAutomatically() {
        val realWm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        var failRemaining = 2
        var addAttempts = 0
        val flakyWm = Proxy.newProxyInstance(
            WindowManager::class.java.classLoader,
            arrayOf(WindowManager::class.java)
        ) { _, method, args ->
            if (method.name == "addView") {
                addAttempts++
                if (failRemaining > 0) {
                    failRemaining--
                    throw WindowManager.BadTokenException("Transient token error")
                }
            }
            if (args == null) method.invoke(realWm) else method.invoke(realWm, *args)
        } as WindowManager

        ReflectionHelpers.setField(manager, "wm", flakyWm)

        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Initial addView should have been attempted", addAttempts >= 1)

        // Advance past backoff window (300ms + 600ms) so retries run and succeed.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500L))

        val bubble: TextView? = ReflectionHelpers.getField(manager, "bubbleView")
        val betHand: TextView? = ReflectionHelpers.getField(manager, "betHandView")
        assertNotNull("Bubble must recover after transient addView failures", bubble)
        assertNotNull("BET hand must recover after transient addView failures", betHand)
        assertTrue(bubble!!.isAttachedToWindow)
        assertTrue(betHand!!.isAttachedToWindow)
    }

    @Test
    fun updateViewLayoutFailure_triggersAutomaticReattach() {
        val realWm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        var failNextUpdate = true
        val flakyWm = Proxy.newProxyInstance(
            WindowManager::class.java.classLoader,
            arrayOf(WindowManager::class.java)
        ) { _, method, args ->
            if (method.name == "updateViewLayout" && failNextUpdate) {
                failNextUpdate = false
                throw IllegalArgumentException("View not attached to window manager")
            }
            if (args == null) method.invoke(realWm) else method.invoke(realWm, *args)
        } as WindowManager

        ReflectionHelpers.setField(manager, "wm", flakyWm)
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        val bubbleBefore: TextView = ReflectionHelpers.getField(manager, "bubbleView")!!
        manager.onConfigurationChanged()
        shadowOf(Looper.getMainLooper()).idle()

        val bubbleAfter: TextView? = ReflectionHelpers.getField(manager, "bubbleView")
        assertNotNull("Bubble must remain attached after updateViewLayout failure", bubbleAfter)
        assertTrue("Recovery should replace the failed view cleanly", bubbleAfter !== bubbleBefore)
    }

    @Test
    fun dragBubbleAndCashOutHand_clampsCoordinatesInsideDisplayBounds() {
        manager.showByUser()
        manager.update(OverlayInfo(isRunning = true, timedAutoCashOutEnabled = true))
        shadowOf(Looper.getMainLooper()).idle()

        val bubble: TextView = ReflectionHelpers.getField(manager, "bubbleView")!!
        val cashHand: TextView = ReflectionHelpers.getField(manager, "cashOutHandView")!!
        val menuParams: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "layoutParams")
        val cashParams: WindowManager.LayoutParams = ReflectionHelpers.getField(manager, "cashOutHandLayoutParams")
        val dm = context.resources.displayMetrics

        val now = SystemClock.uptimeMillis()
        bubble.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_MOVE, 50_000f, -50_000f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, 50_000f, -50_000f, 0))

        cashHand.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        cashHand.dispatchTouchEvent(MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_MOVE, -50_000f, 50_000f, 0))
        cashHand.dispatchTouchEvent(MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, -50_000f, 50_000f, 0))
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("Bubble X must remain inside display (got ${menuParams.x})", menuParams.x in 0..dm.widthPixels)
        assertTrue("Bubble Y must remain inside display (got ${menuParams.y})", menuParams.y in 0..dm.heightPixels)
        assertTrue("CASH hand X must remain inside display (got ${cashParams.x})", cashParams.x in 0..dm.widthPixels)
        assertTrue("CASH hand Y must remain inside display (got ${cashParams.y})", cashParams.y in 0..dm.heightPixels)
    }

    @Test
    fun hideByUserAndTeardown_cancelWatchdogAndPreventReattach_untilRestored() {
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        manager.hideByUser()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10_000L))
        assertFalse("Watchdog must never reattach after hideByUser", manager.isVisible)
        assertTrue(manager.isUserHidden)

        manager.onDisplayOrUserActive()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5_000L))
        assertFalse("onDisplayOrUserActive must respect userHidden", manager.isVisible)

        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(manager.isVisible)

        manager.destroyForServiceTeardown()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10_000L))
        assertFalse("Watchdog must not reattach while service is torn down", manager.isVisible)
        assertFalse("Teardown must preserve userHidden=false", manager.isUserHidden)

        manager.show()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("show() after reconnect must reattach overlays", manager.isVisible)
    }

    @Test
    fun setExpanded_whenMenuViewsUnexpectedlyNull_reattachesPanelInsteadOfReturning() {
        manager.showByUser()
        shadowOf(Looper.getMainLooper()).idle()

        // Simulate both menu refs disappearing without user hide.
        val realWm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val oldBubble: TextView? = ReflectionHelpers.getField(manager, "bubbleView")
        ReflectionHelpers.setField(manager, "bubbleView", null)
        ReflectionHelpers.setField(manager, "panelView", null)
        if (oldBubble != null) realWm.removeView(oldBubble)

        manager.setExpanded(true)
        shadowOf(Looper.getMainLooper()).idle()

        val panelAfter: LinearLayout? = ReflectionHelpers.getField(manager, "panelView")
        assertNotNull("setExpanded(true) must reattach panel when menu views are missing", panelAfter)
        assertTrue(panelAfter!!.isAttachedToWindow)
    }
}
