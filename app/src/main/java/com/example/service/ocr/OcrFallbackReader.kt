package com.example.service.ocr

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import com.example.service.RectBounds
import com.example.service.ScreenMap
import com.example.service.SwitchState
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Recognises text in a bitmap. Swappable so tests never need ML Kit. */
fun interface OcrEngine {
    suspend fun recognize(bitmap: Bitmap): List<OcrLine>
}

/** Splits an ML Kit line's word elements into separate [OcrLine]s when elements span separate UI controls. */
object OcrLineSplitter {
    private val CLEAR_GLYPHS = setOf("x", "×", "✕", "✖", "✗", "✘")

    fun splitElements(
        elements: List<OcrWord>,
        fallbackText: String,
        fallbackBounds: RectBounds,
        fallbackConfidence: Float
    ): List<OcrLine> {
        if (elements.isEmpty()) {
            return listOf(OcrLine(fallbackText, fallbackBounds, fallbackConfidence))
        }
        val sorted = elements.filter { it.text.isNotBlank() && !it.bounds.isEmpty }.sortedBy { it.bounds.left }
        if (sorted.isEmpty()) {
            return listOf(OcrLine(fallbackText, fallbackBounds, fallbackConfidence))
        }
        if (sorted.size == 1) {
            val only = sorted[0]
            return listOf(OcrLine(only.text, only.bounds, only.confidence))
        }

        val clusters = mutableListOf<MutableList<OcrWord>>()
        var curCluster = mutableListOf(sorted[0])
        clusters += curCluster

        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val next = sorted[i]
            val gap = next.bounds.left - prev.bounds.right
            val h = maxOf(prev.bounds.height, next.bounds.height, 14)
            val gapThreshold = maxOf((h * 1.15f).toInt(), 22)

            val curTextLower = curCluster.joinToString(" ") { it.text.trim() }.lowercase()
            val prevLower = prev.text.trim().lowercase()
            val nextLower = next.text.trim().lowercase()

            val isTabPairSplit = prevLower == "bet" && nextLower == "auto" && gap >= maxOf(6, h / 4)
            val isAutoBetBoundary = curTextLower.endsWith("auto bet") && nextLower == "auto"
            val isAcoClearGlyphSplit = nextLower in CLEAR_GLYPHS &&
                (OcrNumberParser.parseTargetValue(prev.text) != null || gap >= maxOf(8, h / 3))
            val isNumericToAcoSplit = isAutoCashOutPrefix(curTextLower) &&
                OcrNumberParser.parseTargetValue(next.text) != null

            val shouldSplit = gap > gapThreshold ||
                isTabPairSplit ||
                isAutoBetBoundary ||
                isAcoClearGlyphSplit ||
                isNumericToAcoSplit

            if (shouldSplit) {
                curCluster = mutableListOf(next)
                clusters += curCluster
            } else {
                curCluster += next
            }
        }

        return clusters.map { group ->
            val joinedText = group.joinToString(" ") { it.text.trim() }
            val bounds = RectBounds(
                left = group.minOf { it.bounds.left },
                top = group.minOf { it.bounds.top },
                right = group.maxOf { it.bounds.right },
                bottom = group.maxOf { it.bounds.bottom }
            )
            val avgConf = group.map { it.confidence }.average().toFloat().coerceIn(0f, 1f)
            OcrLine(joinedText, bounds, avgConf)
        }
    }

    private fun isAutoCashOutPrefix(lower: String): Boolean {
        val compact = lower.replace(Regex("[\\s_-]+"), "")
        return compact.contains("autocashout") || compact.contains("autocash") || compact.contains("cashoutat")
    }
}

/** Google ML Kit (bundled Latin model; works offline). */
class MlKitOcrEngine : OcrEngine {
    private val recognizer by lazy {
        com.google.mlkit.vision.text.TextRecognition.getClient(
            com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS
        )
    }

    override suspend fun recognize(bitmap: Bitmap): List<OcrLine> = suspendCancellableCoroutine { cont ->
        try {
            if (bitmap.isRecycled) {
                if (cont.isActive) cont.resume(emptyList())
                return@suspendCancellableCoroutine
            }
            val image = com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap, 0)
            recognizer.process(image)
                .addOnSuccessListener { text ->
                    val out = runCatching {
                        val list = mutableListOf<OcrLine>()
                        for (block in text.textBlocks) for (line in block.lines) {
                            val b = line.boundingBox ?: continue
                            val lineBounds = RectBounds(b.left, b.top, b.right, b.bottom)
                            val lineConf = runCatching { line.confidence }.getOrDefault(0.8f).takeIf { it > 0f } ?: 0.8f
                            val words = line.elements.mapNotNull { el ->
                                val eb = el.boundingBox ?: return@mapNotNull null
                                val eConf = runCatching { el.confidence }.getOrDefault(lineConf).takeIf { it > 0f } ?: lineConf
                                OcrWord(
                                    text = el.text,
                                    bounds = RectBounds(eb.left, eb.top, eb.right, eb.bottom),
                                    confidence = eConf
                                )
                            }
                            list += OcrLineSplitter.splitElements(words, line.text, lineBounds, lineConf)
                        }
                        list
                    }.getOrDefault(emptyList())
                    if (cont.isActive) cont.resume(out)
                }
                .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(emptyList())
        }
    }
}

/**
 * Takes a screenshot through the EXISTING accessibility service (API 30+, android:canTakeScreenshot) and OCRs it.
 * No MediaProjection / screen-recording permission and no extra service. Produces evidence only.
 */
class OcrFallbackReader(
    private val service: AccessibilityService,
    private val engine: OcrEngine = MlKitOcrEngine(),
    private val excludedRegionsProvider: () -> List<RectBounds> = { emptyList() },
    private val minIntervalMs: Long = 200L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private var lastAtMs = 0L
    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** True when accessibility left something we need (so the screenshot cost is justified). */
    fun needsOcr(map: ScreenMap, includeAutoCashOut: Boolean = true): Boolean {
        if (!map.gameWindowFound && map.platformScreenType == com.example.service.PlatformScreenType.LOGIN_SCREEN) {
            return false
        }
        if (!map.gameWindowFound &&
            map.platformScreenType == com.example.service.PlatformScreenType.GAME_LOBBY &&
            map.clickableTargets.isNotEmpty()
        ) {
            return false
        }
        val missingPhaseMultiplier = when (map.phase) {
            com.example.service.GamePhase.IN_FLIGHT -> map.liveMultiplier == null
            com.example.service.GamePhase.CRASHED ->
                map.lastCrashMultiplier == null && map.liveMultiplier == null
            com.example.service.GamePhase.BETTING_OPEN ->
                (map.betButton == null && map.cancelButton == null && map.liveMultiplier == null) ||
                    (map.ribbonMultipliers.isEmpty() && map.lastCrashMultiplier == null)
            com.example.service.GamePhase.UNKNOWN -> true
        }
        // When the game's Bet tab is confirmed active with a visible Auto tab button,
        // ACO controls are hidden inside the Auto tab until switched, so don't force full-screen OCR on every frame.
        val onBetTabWithAutoTabVisible = map.activeTab == com.example.service.ActiveTabState.BET &&
            map.autoTabButton != null
        val missingAutoCashOutControls = includeAutoCashOut &&
            !onBetTabWithAutoTabVisible &&
            (
                map.autoCashOutState == SwitchState.UNREADABLE ||
                    (map.autoCashOutState == SwitchState.ON && map.autoCashOutTarget == null) ||
                    map.autoCashOutSwitchTarget == null ||
                    map.autoCashOutTargetField == null ||
                    map.autoTabButton == null ||
                    map.activeTab == com.example.service.ActiveTabState.UNKNOWN
                )
        return map.balance == null ||
            missingAutoCashOutControls ||
            missingPhaseMultiplier
    }

    suspend fun capture(bypassThrottle: Boolean = false): OcrFrame? {
        if (!isSupported) return null
        val now = clock()
        if (!bypassThrottle && now - lastAtMs < minIntervalMs) return null
        lastAtMs = now
        val bmp = screenshot() ?: return null
        return try {
            val lines = engine.recognize(bmp)
            OcrFrame(
                lines = lines,
                width = bmp.width,
                height = bmp.height,
                capturedAtMs = now,
                pixels = PixelSource { b ->
                    if (bmp.isRecycled) return@PixelSource null
                    val r = Rect(b.left.coerceAtLeast(0), b.top.coerceAtLeast(0), b.right.coerceAtMost(bmp.width), b.bottom.coerceAtMost(bmp.height))
                    if (r.width() <= 0 || r.height() <= 0) null else {
                        val px = IntArray(r.width() * r.height())
                        bmp.getPixels(px, 0, r.width(), r.left, r.top, r.width(), r.height())
                        ArgbRegion(r.width(), r.height(), px)
                    }
                },
                excludedRegions = excludedRegionsProvider(),
                onDispose = {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            )
        } catch (t: Throwable) {
            if (!bmp.isRecycled) bmp.recycle()
            throw t
        }
    }

    private suspend fun screenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            try {
                service.takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                            var hw: Bitmap? = null
                            var soft: Bitmap? = null
                            try {
                                hw = android.graphics.Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                                soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            } catch (_: Throwable) {
                                soft?.recycle()
                                soft = null
                            } finally {
                                runCatching { hw?.recycle() }
                                runCatching { result.hardwareBuffer.close() }
                            }
                            if (cont.isActive) cont.resume(soft) else soft?.recycle()
                        }
                        override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
                    }
                )
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }
}
