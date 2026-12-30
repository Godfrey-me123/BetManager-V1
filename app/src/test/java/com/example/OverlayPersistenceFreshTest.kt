package com.example

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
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
}
