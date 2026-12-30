package com.example

import com.example.data.engine.GameSessionRecoveryManager
import com.example.data.engine.RecoveryActionPlan
import com.example.data.model.GameRecoveryState
import com.example.data.model.GameSessionSnapshot
import com.example.service.GamePhase
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScreenMap
import com.example.service.UiTarget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fresh unit tests verifying GameSessionRecoveryManager invariants:
 * - Leaving the game while running keeps recovery active (never sets IDLE/intentionallyStopped).
 * - Explicit intentionallyStopped=true or isRunning=false disables recovery cleanly.
 * - Wrong game active ALWAYS exits via lobby navigation or NavigateBack before matching a game card.
 * - findMatchingGameTarget enforces exact/word-boundary matching only (no loose substring,
 *   no conflicting peer game names, no disqualified suffixes like "2"/"Pro").
 */
class GameRecoveryAndWrongGameFreshTest {

    private val manager = GameSessionRecoveryManager()

    private fun baseSession(
        recoveryState: GameRecoveryState = GameRecoveryState.SESSION_ACTIVE,
        intentionallyStopped: Boolean = false,
        gameMissingSinceMs: Long = 0L,
        missingScanCount: Int = 0
    ) = GameSessionSnapshot(
        sessionActive = true,
        intentionallyStopped = intentionallyStopped,
        wasAutomationRunning = true,
        platformPackage = "com.betpawa.app",
        siteName = "BetPawa",
        gameId = "aviator",
        gameTitle = "Aviator",
        recoveryState = recoveryState,
        gameMissingSinceMs = gameMissingSinceMs,
        missingScanCount = missingScanCount
    )

    private fun clickable(
        id: String,
        text: String,
        bounds: RectBounds = RectBounds(100, 400, 400, 520),
        viewId: String = ""
    ) = UiTarget(
        nodeId = id,
        bounds = bounds,
        text = text,
        contentDescription = text,
        viewId = viewId,
        isClickable = true,
        isEnabled = true,
        isVisible = true
    )

    @Test
    fun evaluate_leavingGameWhileRunning_keepsRecoveryActiveAndNeverStops() = runBlocking {
        val saved = baseSession(recoveryState = GameRecoveryState.SESSION_ACTIVE)
        val launcherFirst = ScreenMap(
            timestampMs = 1_000L,
            packageName = "com.google.android.apps.nexuslauncher",
            gameName = "",
            phase = GamePhase.UNKNOWN
        )
        val first = manager.evaluate(
            saved = saved,
            map = launcherFirst,
            isRunning = true,
            driver = null,
            eventTimeMs = 1_000L
        )
        assertTrue(first.updatedSnapshot?.intentionallyStopped == false)
        assertTrue(first.updatedSnapshot?.sessionActive == true)

        val launcherSecond = launcherFirst.copy(timestampMs = 2_600L)
        val second = manager.evaluate(
            saved = first.updatedSnapshot,
            map = launcherSecond,
            isRunning = true,
            driver = null,
            eventTimeMs = 2_600L
        )
        assertEquals(GameRecoveryState.GAME_MISSING, second.recoveryState)
        assertTrue(second.blockAutoBet)
        assertTrue(second.updatedSnapshot?.intentionallyStopped == false)
        assertTrue(second.updatedSnapshot?.sessionActive == true)
    }

    @Test
    fun evaluate_explicitStopOrNotRunning_returnsIdleAndNoPlan() = runBlocking {
        val stoppedSession = baseSession(intentionallyStopped = true)
        val lobbyMap = ScreenMap(
            timestampMs = 5_000L,
            packageName = "com.betpawa.app",
            gameName = "",
            platformScreenType = PlatformScreenType.GAME_LOBBY,
            clickableTargets = listOf(clickable("g1", "Aviator"))
        )
        val evalStopped = manager.evaluate(stoppedSession, lobbyMap, isRunning = true, driver = null, eventTimeMs = 5_000L)
        assertEquals(GameRecoveryState.IDLE, evalStopped.recoveryState)
        assertEquals(
            RecoveryActionPlan.None,
            manager.planReconnectionAction(stoppedSession, lobbyMap, "com.example", 5_000L)
        )

        val runningSession = baseSession(intentionallyStopped = false)
        val evalNotRunning = manager.evaluate(runningSession, lobbyMap, isRunning = false, driver = null, eventTimeMs = 5_000L)
        assertEquals(GameRecoveryState.IDLE, evalNotRunning.recoveryState)
    }

    @Test
    fun wrongGameActive_navigatesLobbyFirst_beforeAttemptingGameCardTap() {
        val saved = baseSession(recoveryState = GameRecoveryState.GAME_MISSING)
        val wrongGameWithBothLobbyAndCard = ScreenMap(
            timestampMs = 10_000L,
            packageName = "com.betpawa.app",
            gameName = "JetX",
            detectedGameId = "jetx",
            phase = GamePhase.BETTING_OPEN,
            betButton = clickable("bet", "BET"),
            platformScreenType = PlatformScreenType.GAME_ACTIVE,
            clickableTargets = listOf(
                clickable("card_aviator", "Aviator", RectBounds(50, 200, 300, 350)),
                clickable("nav_lobby", "Lobby", RectBounds(50, 900, 300, 1000))
            )
        )
        val plan = manager.planReconnectionAction(saved, wrongGameWithBothLobbyAndCard, "com.example", 10_000L)
        assertTrue("Expected lobby TapTarget, got $plan", plan is RecoveryActionPlan.TapTarget)
        assertEquals("nav_lobby", (plan as RecoveryActionPlan.TapTarget).target.nodeId)
    }

    @Test
    fun wrongGameActive_withoutLobbyTarget_navigatesBackInsteadOfTappingGameCard() {
        val saved = baseSession(recoveryState = GameRecoveryState.GAME_MISSING)
        val wrongGameNoLobby = ScreenMap(
            timestampMs = 10_000L,
            packageName = "com.betpawa.app",
            gameName = "JetX",
            detectedGameId = "jetx",
            phase = GamePhase.BETTING_OPEN,
            betButton = clickable("bet", "BET"),
            platformScreenType = PlatformScreenType.GAME_ACTIVE,
            clickableTargets = listOf(
                clickable("card_aviator", "Aviator", RectBounds(50, 200, 300, 350))
            )
        )
        val plan = manager.planReconnectionAction(saved, wrongGameNoLobby, "com.example", 10_000L)
        assertTrue("Expected NavigateBack on wrong game, got $plan", plan is RecoveryActionPlan.NavigateBack)
    }

    @Test
    fun findMatchingGameTarget_requiresExactOrWordBoundary_rejectsLooseSubstringsAndPeers() {
        val saved = baseSession(recoveryState = GameRecoveryState.GAME_MISSING)

        val looseOnly = listOf(
            clickable("sub1", "AviatorCrash"),
            clickable("sub2", "SuperAviatorGame"),
            clickable("peer1", "JetX Aviator"),
            clickable("suf1", "Aviator 2"),
            clickable("suf2", "Aviator Pro"),
            clickable("suf3", "Aviator VIP")
        )
        assertNull(manager.findMatchingGameTarget(saved, looseOnly))

        val withExact = looseOnly + clickable("exact", "Aviator\nSpribe")
        val matchedExact = manager.findMatchingGameTarget(saved, withExact)
        assertNotNull(matchedExact)
        assertEquals("exact", matchedExact!!.nodeId)

        val withWordBoundary = listOf(
            clickable("wb", "Play Aviator", viewId = "game_aviator")
        )
        val matchedWord = manager.findMatchingGameTarget(saved, withWordBoundary)
        assertNotNull(matchedWord)
        assertEquals("wb", matchedWord!!.nodeId)
    }
}
