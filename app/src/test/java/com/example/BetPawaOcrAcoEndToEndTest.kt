package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.engine.AutoCashOutConfigStatus
import com.example.data.engine.AutomationEngine
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import com.example.service.AccessibilityController
import com.example.service.ActiveTabState
import com.example.service.AlarmAudioController
import com.example.service.AutoTouchDriver
import com.example.service.DriverPlatform
import com.example.service.GamePhase
import com.example.service.PlatformScreenType
import com.example.service.RectBounds
import com.example.service.ScanScheduler
import com.example.service.ScannedNode
import com.example.service.ScreenMap
import com.example.service.SwitchState
import com.example.service.UiTarget
import com.example.service.ocr.ArgbRegion
import com.example.service.ocr.OcrFrame
import com.example.service.ocr.OcrLine
import com.example.service.ocr.OcrLineSplitter
import com.example.service.ocr.OcrMapEnricher
import com.example.service.ocr.OcrWord
import com.example.service.ocr.PixelSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BetPawaOcrAcoEndToEndTest {

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository
    private lateinit var engineScope: CoroutineScope
    private lateinit var engine: AutomationEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("betmanager_state", Context.MODE_PRIVATE).edit().clear().commit()
        AlarmAudioController.stopAlarm(context)
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = AutomationEngine(repository = repository, scope = engineScope)
        engine.attachExitAlarmContext(context)
    }

    @After
    fun tearDown() {
        engine.stop("test cleanup")
        runBlocking {
            engineScope.coroutineContext[Job]?.cancelAndJoin()
        }
        AlarmAudioController.stopAlarm(context)
        database.close()
    }

    @Test
    fun wrapperAccessibilityPlusOcrInFlight_tapsAutoTogglesOnEdits200ViaIme_thenUnblocksBettingOpen() = runBlocking {
        repository.saveConfig(
            StrategyConfig(
                baseStake = 400.0,
                autoBalanceBaseStakeEnabled = false,
                bettingMode = BettingMode.BET_EVERY_ROUND,
                gameAutoCashOutEnabled = true,
                gameAutoCashOutTarget = 2.00,
                timedAutoCashOutEnabled = false
            )
        )

        var onAutoTab = false
        var switchOn = false
        var targetBuffer = "1.10"
        var imeOpen = false
        var currentPhase = GamePhase.IN_FLIGHT
        var betClickCount = 0
        var betAccepted = false

        val betTabRect = RectBounds(265, 995, 515, 1045)
        val autoTabRect = RectBounds(565, 995, 815, 1045)
        val switchSearchRight = 842
        val targetRect = RectBounds(845, 1411, 915, 1437)
        val clearRect = RectBounds(965, 1411, 995, 1437)
        val betBtnRect = RectBounds(460, 1120, 1020, 1340)

        val panelBg = 0xFF1B1C1E.toInt()
        val tabActiveBg = 0xFF2C2D31.toInt()
        val tabInactiveBg = 0xFF141517.toInt()
        val knobOff = 0xFF4F545A.toInt()
        val knobOnGrey = 0xFFA3A3A3.toInt()

        val keypadTargets = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", ".", "Done").mapIndexed { idx, label ->
            UiTarget(
                nodeId = "ime_key_$idx",
                bounds = RectBounds(50 + idx * 70, 1800, 110 + idx * 70, 1900),
                text = label,
                isClickable = true,
                isEnabled = true,
                isVisible = true
            )
        }

        val enricher = OcrMapEnricher()
        var frameTs = 10_000L

        val platform = object : DriverPlatform {
            override val ownPackageName: String = "com.example.betmanager"

            private fun buildOcrFrame(ts: Long): OcrFrame {
                val tabLines = OcrLineSplitter.splitElements(
                    listOf(
                        OcrWord("Bet", RectBounds(265, 995, 495, 1045), 0.95f),
                        OcrWord("Auto", RectBounds(575, 995, 805, 1045), 0.95f)
                    ),
                    "Bet Auto",
                    RectBounds(265, 995, 805, 1045),
                    0.95f
                )
                val lines = mutableListOf(
                    OcrLine("5,468.22 TZS", RectBounds(590, 25, 880, 70), 0.95f),
                    OcrLine("12.19x", RectBounds(40, 150, 140, 180), 0.94f),
                    OcrLine("107.78x", RectBounds(160, 150, 290, 180), 0.94f),
                    OcrLine("4.13x", RectBounds(310, 150, 410, 180), 0.94f),
                    OcrLine("1.30x", RectBounds(430, 150, 530, 180), 0.94f),
                    OcrLine("400.00", RectBounds(150, 1150, 320, 1200), 0.92f),
                    OcrLine(if (betAccepted) "Cancel" else "Bet", RectBounds(540, 1140, 740, 1210), 0.96f),
                    OcrLine("400.00 TZS", RectBounds(510, 1220, 770, 1270), 0.92f),
                    OcrLine("All Bets", RectBounds(60, 1540, 220, 1580), 0.92f),
                    OcrLine("Total win TZS", RectBounds(760, 1690, 990, 1730), 0.92f)
                ).apply {
                    addAll(tabLines)
                    if (currentPhase == GamePhase.IN_FLIGHT) {
                        add(OcrLine(if (onAutoTab) "83.42x" else "11.19x", RectBounds(240, 500, 820, 680), 0.95f))
                    }
                    if (onAutoTab) {
                        addAll(
                            OcrLineSplitter.splitElements(
                                listOf(
                                    OcrWord("Auto", RectBounds(46, 1411, 108, 1437), 0.94f),
                                    OcrWord("bet", RectBounds(116, 1411, 180, 1437), 0.94f),
                                    OcrWord("Auto", RectBounds(446, 1411, 512, 1437), 0.95f),
                                    OcrWord("Cash", RectBounds(520, 1411, 594, 1437), 0.95f),
                                    OcrWord("Out", RectBounds(602, 1411, 676, 1437), 0.95f)
                                ),
                                "Auto bet Auto Cash Out",
                                RectBounds(46, 1411, 676, 1437),
                                0.95f
                            )
                        )
                        val conf = if (switchOn) 0.92f else 0.65f
                        add(OcrLine(targetBuffer.ifBlank { "0" }, targetRect, conf))
                        add(OcrLine("×", clearRect, 0.88f))
                    }
                }
                val pxSource = PixelSource { req ->
                    val rw = req.width
                    val rh = req.height
                    val px = IntArray(rw * rh) { panelBg }
                    when {
                        req.overlaps(betTabRect) -> {
                            px.fill(if (!onAutoTab) tabActiveBg else tabInactiveBg)
                            if (!onAutoTab) {
                                for (y in (rh / 3) until (2 * rh / 3)) for (x in (rw / 3) until (2 * rw / 3)) px[y * rw + x] = 0xFFE6E6E6.toInt()
                            }
                        }
                        req.overlaps(autoTabRect) -> {
                            px.fill(if (onAutoTab) tabActiveBg else tabInactiveBg)
                            if (onAutoTab) {
                                for (y in (rh / 3) until (2 * rh / 3)) for (x in (rw / 3) until (2 * rw / 3)) px[y * rw + x] = 0xFFE6E6E6.toInt()
                            }
                        }
                        onAutoTab && req.right <= switchSearchRight && req.top >= 1380 -> {
                            val pL = 12
                            val pR = minOf(rw - 24, 108)
                            val pT = (rh * 0.12f).toInt()
                            val pB = (rh * 0.88f).toInt()
                            val cY = (pT + pB) / 2
                            val rK = minOf(22, (pB - pT) / 2 - 4).coerceAtLeast(8)
                            for (y in pT until pB) for (x in pL until pR) px[y * rw + x] = tabInactiveBg
                            val kX = if (switchOn) (pR - rK - 4) else (pL + rK + 8)
                            val col = if (switchOn) knobOnGrey else knobOff
                            for (y in pT until pB) for (x in pL until pR) {
                                val dx = x - kX; val dy = y - cY
                                if (dx * dx + dy * dy <= rK * rK) px[y * rw + x] = col
                            }
                        }
                    }
                    ArgbRegion(rw, rh, px)
                }
                return OcrFrame(lines, 1080, 2267, ts, pixels = pxSource)
            }

            override fun scanScreen(): ScreenMap = scanScreenWithPanel(null)

            override fun scanScreenWithPanel(preferredBetPanelBounds: RectBounds?): ScreenMap {
                frameTs += 260L
                val wrapperNodes = listOf(
                    ScannedNode("wrap_close", UiTarget("wrap_close", RectBounds(30, 2140, 120, 2230), text = "×", isClickable = true, isEnabled = true, isVisible = true), null, 0),
                    ScannedNode("wrap_deposit", UiTarget("wrap_deposit", RectBounds(780, 2140, 1030, 2230), text = "Deposit", isClickable = true, isEnabled = true, isVisible = true), null, 1)
                )
                val base = AccessibilityController.scanNodes("com.betpawa.android", wrapperNodes, hasImeWindow = imeOpen)
                    .copy(timestampMs = frameTs, hasImeWindow = imeOpen, viewportBounds = RectBounds(0, 0, 1080, 2267))
                return enricher.enrich(base, buildOcrFrame(frameTs), nowMs = frameTs)
            }

            override fun findNode(query: String, editableOnly: Boolean): UiTarget? = null
            override fun findFocusedInput(): UiTarget? = null
            override fun hasImeWindow(): Boolean = imeOpen
            override fun findImeKeyTargets(): List<UiTarget> = if (imeOpen) keypadTargets else emptyList()

            override suspend fun clickImeKey(keyTarget: UiTarget): Boolean {
                if (!imeOpen) return false
                when (keyTarget.text) {
                    "Done" -> imeOpen = false
                    else -> targetBuffer += keyTarget.text
                }
                return true
            }

            override fun performNodeClick(nodeId: String): Boolean = false
            override fun performSetText(nodeId: String, text: String): Boolean = false

            override suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
                when {
                    autoTabRect.containsPoint(x, y) -> onAutoTab = true
                    onAutoTab && x in 676f..842f && y in 1380f..1470f -> switchOn = !switchOn
                    onAutoTab && clearRect.containsPoint(x, y) -> targetBuffer = ""
                    onAutoTab && targetRect.containsPoint(x, y) -> imeOpen = true
                    betBtnRect.containsPoint(x, y) -> {
                        betClickCount++
                        betAccepted = true
                    }
                }
                return true
            }

            override fun performGlobalBack(): Boolean {
                imeOpen = false
                return true
            }
        }

        val driver = AutoTouchDriver(platform)
        val scheduler = ScanScheduler(platform)
        engine.attachAccessibility(driver, scheduler)
        engine.start()
        val startDeadline = System.currentTimeMillis() + 2_000L
        while (!scheduler.isHeartbeatActive && System.currentTimeMillis() < startDeadline) {
            kotlinx.coroutines.delay(10L)
        }
        scheduler.stopHeartbeat()

        // 1. Engine starts on IN_FLIGHT Bet tab with wrapper Accessibility chrome -> OcrMapEnricher promotes GAME_ACTIVE & aviator.
        val initialInFlight = platform.scanScreen()
        assertEquals(PlatformScreenType.GAME_ACTIVE, initialInFlight.platformScreenType)
        assertEquals(ActiveTabState.BET, initialInFlight.activeTab)
        engine.handleScreenEvent(initialInFlight)

        // 2. Proactive/manual ACO runs immediately on Auto tab: taps Auto -> toggles ACO ON -> clears 1.10 & types 2.00 via IME -> READY!
        val acoOk = engine.verifyAndConfigureAutoCashOutNow(initialMap = initialInFlight)
        val acoLogs = database.betManagerDao().observeLogs().first().take(15).joinToString(" | ") { "${it.category}:${it.message}(${it.details})" }
        assertTrue(
            "ACO must configure cleanly via OCR + IME; status=${engine.state.value.gameAutoCashOutStatus} msg=${engine.state.value.gameAutoCashOutMessage} warn=${engine.state.value.gameAutoCashOutWarning} onAutoTab=$onAutoTab switchOn=$switchOn buf=$targetBuffer imeOpen=$imeOpen logs=[$acoLogs]",
            acoOk
        )
        assertEquals(AutoCashOutConfigStatus.READY, engine.state.value.gameAutoCashOutStatus)
        assertEquals(SwitchState.ON, engine.state.value.gameAutoCashOutState)
        assertEquals(2.00, engine.state.value.gameAutoCashOutVerifiedTarget ?: 0.0, 0.001)
        assertEquals(0, betClickCount)

        // 3. Round transitions to BETTING_OPEN -> ACO is READY -> BET_EVERY_ROUND immediately places the bet!
        currentPhase = GamePhase.BETTING_OPEN
        platform.scanScreen() // seed 2-frame agreement
        val openMap = platform.scanScreen()
        assertEquals(GamePhase.BETTING_OPEN, openMap.phase)
        engine.handleScreenEvent(openMap)

        val logs = database.betManagerDao().observeLogs().first().take(15).joinToString(" | ") { "${it.category}:${it.message}(${it.details})" }
        assertEquals(
            "Betting must proceed once ACO is READY; phase=${engine.state.value.phase} aco=${engine.state.value.gameAutoCashOutStatus} logs=[$logs]",
            1,
            betClickCount
        )
    }
}
