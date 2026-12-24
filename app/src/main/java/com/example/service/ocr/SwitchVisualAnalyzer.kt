package com.example.service.ocr

import com.example.service.SwitchState

/**
 * Decides a toggle's state from its geometry (where the knob sits inside the track), NOT from colour alone.
 * Heuristic: find the contiguous run of near-white columns (the knob). Knob in the right part => ON,
 * left part => OFF, middle / no knob / several knobs => UNREADABLE.
 * Ambiguity always yields UNREADABLE, never a guess.
 */
object SwitchVisualAnalyzer {
    data class Result(
        val state: SwitchState,
        val confidence: Float,
        val trackLeft: Int = -1,
        val trackRight: Int = -1,
        val trackTop: Int = -1,
        val trackBottom: Int = -1
    ) {
        /** Returns tight screen bounds centered on the detected switch pill, or null if unavailable. */
        fun tightScreenBounds(searchBounds: com.example.service.RectBounds): com.example.service.RectBounds? {
            if (trackLeft < 0 || trackRight <= trackLeft + 8) return null
            val left = (searchBounds.left + trackLeft).coerceIn(searchBounds.left, searchBounds.right - 2)
            val right = (searchBounds.left + trackRight).coerceIn(left + 2, searchBounds.right)
            val hasVert = trackTop >= 0 && trackBottom > trackTop + 6
            val top = if (hasVert) (searchBounds.top + trackTop).coerceIn(searchBounds.top, searchBounds.bottom - 2) else searchBounds.top
            val bottom = if (hasVert) (searchBounds.top + trackBottom).coerceIn(top + 2, searchBounds.bottom) else searchBounds.bottom
            return com.example.service.RectBounds(left, top, right, bottom)
                .takeIf { !it.isEmpty }
        }
    }

    fun analyse(region: ArgbRegion): Result {
        val w = region.width
        val h = region.height
        if (w < 12 || h < 6 || region.pixels.size < w * h) return Result(SwitchState.UNREADABLE, 0f)

        // Pass 1: crisp white / near-white circular knob (ON on colored tracks, light-mode OFF on grey tracks).
        val whiteResult = detectByKnobPredicate(region, minRunHeightFraction = 0.18f) { px ->
            isNearWhite(px)
        }
        if (whiteResult != null && whiteResult.state != SwitchState.UNREADABLE) {
            return whiteResult
        }

        // Pass 2: neutral grey/silver circular knob clearly brighter than the pill track
        // (common in dark-mode crash-game OFF/ON pill toggles with no ON/OFF text).
        val baselineLum = estimateBaselineLuminance(region)
        val isDarkSurface = baselineLum <= 75.0
        val trackDiff = if (isDarkSurface) 15 else 28
        val greyResult = detectByKnobPredicate(
            region = region,
            minRunHeightFraction = 0.20f,
            minTrackRgbDiff = trackDiff
        ) { px ->
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val maxC = maxOf(r, maxOf(g, b))
            val minC = minOf(r, minOf(g, b))
            val lum = 0.299 * r + 0.587 * g + 0.114 * b
            (maxC - minC) <= 38 && lum >= baselineLum + 38.0 && lum >= 95.0
        }
        if (greyResult != null && greyResult.state != SwitchState.UNREADABLE) {
            return greyResult
        }

        // Pass 3: low-contrast dark-mode pill toggle (verified against real betPawa Aviator screenshot):
        // recessed dark trough (e.g. #141517, lum ~21) inside dark panel (#1B1C1E, lum ~28),
        // with a slate-grey circular knob (e.g. #2C2D31, lum ~45) on LEFT (OFF) or silver/grey (#A3A3A3, lum ~163) on RIGHT (ON).
        val lowContrastResult = detectLowContrastRecessedToggle(region)
        if (lowContrastResult != null && lowContrastResult.state != SwitchState.UNREADABLE) {
            return lowContrastResult
        }

        return whiteResult ?: greyResult ?: lowContrastResult ?: Result(SwitchState.UNREADABLE, 0f)
    }

    private fun detectLowContrastRecessedToggle(region: ArgbRegion): Result? {
        val w = region.width
        val h = region.height
        val bgRgb = sampleOuterBackgroundRgb(region) ?: return null
        val bgLum = 0.299 * bgRgb[0] + 0.587 * bgRgb[1] + 0.114 * bgRgb[2]
        // Only apply on dark UI surfaces (light surfaces use Pass 1/2).
        if (bgLum > 75.0) return null

        // Find the recessed dark trough baseline luminance from the interior middle rows.
        val midYStart = (h / 4).coerceIn(0, h - 1)
        val midYEnd = ((h * 3) / 4).coerceIn(midYStart, h - 1)
        var minBandLum = 255.0
        val darkSamples = ArrayList<Double>(64)
        for (y in midYStart..midYEnd step maxOf(1, (midYEnd - midYStart) / 6)) {
            for (x in 0 until w step maxOf(1, w / 28)) {
                val px = region.pixels[y * w + x]
                val lum = luminanceOf(px)
                if (lum < minBandLum) minBandLum = lum
                darkSamples += lum
            }
        }
        if (darkSamples.isEmpty()) return null
        darkSamples.sort()
        val troughLum = darkSamples[(darkSamples.size * 0.15).toInt().coerceIn(0, darkSamples.lastIndex)]
        // Require a dark trough region strictly darker than knob candidates.
        val knobLumFloor = maxOf(troughLum + 16.0, bgLum + 10.0)
        val knobLumCeil = 185.0

        val res = detectByKnobPredicate(
            region = region,
            minRunHeightFraction = 0.22f,
            minTrackRgbDiff = 15,
            minKnobRatio = 0.20f,
            maxKnobRatio = 0.58f,
            requireDarkTroughRatio = true,
            troughLumRef = troughLum
        ) { px ->
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val chroma = maxOf(r, maxOf(g, b)) - minOf(r, minOf(g, b))
            val lum = 0.299 * r + 0.587 * g + 0.114 * b
            chroma <= 24 && lum >= knobLumFloor && lum <= knobLumCeil
        } ?: return null

        // Enforce realistic pill aspect ratio when vertical pill bounds were tightened cleanly.
        val tw = res.trackRight - res.trackLeft
        val th = if (res.trackTop >= 0 && res.trackBottom > res.trackTop) res.trackBottom - res.trackTop else h
        if (tw < 24 || th < 10) return null
        if (tw < th * 1.15f || tw > th * 4.2f) return null
        return res
    }

    private fun detectByKnobPredicate(
        region: ArgbRegion,
        minRunHeightFraction: Float,
        minTrackRgbDiff: Int = 28,
        minKnobRatio: Float = 0.10f,
        maxKnobRatio: Float = 0.60f,
        requireDarkTroughRatio: Boolean = false,
        troughLumRef: Double = 0.0,
        isKnobPixel: (Int) -> Boolean
    ): Result? {
        val w = region.width
        val h = region.height
        val minVertRun = maxOf(3, (h * minRunHeightFraction).toInt())

        val knobCols = BooleanArray(w)
        for (x in 0 until w) {
            var curRun = 0
            var bestRun = 0
            for (y in 0 until h) {
                if (isKnobPixel(region.pixels[y * w + x])) {
                    curRun++
                    if (curRun > bestRun) bestRun = curRun
                } else {
                    curRun = 0
                }
            }
            knobCols[x] = bestRun >= minVertRun
        }

        val runs = mutableListOf<IntRange>()
        var start = -1
        for (x in 0..w) {
            val on = x < w && knobCols[x]
            if (on && start < 0) start = x
            if (!on && start >= 0) { runs += start until x; start = -1 }
        }
        val minKnobW = minOf(w * 0.10f, maxOf(4f, h * 0.16f))
        val knobRuns = runs.filter { it.count() >= minKnobW && it.count() <= w * 0.6f }
        if (knobRuns.size != 1) return null

        val knob = knobRuns[0]
        val (tightL, tightR, tightT, tightB) = estimateTrackBounds(region, knob, minTrackRgbDiff)
        val spanW = (tightR - tightL).coerceAtLeast(1)
        val spanStart = if (spanW < w) tightL else 0
        val spanEnd = if (spanW < w) (tightR - 1).coerceAtLeast(spanStart + 1) else (w - 1).coerceAtLeast(1)
        val knobRatio = knob.count().toFloat() / spanW
        if (knobRatio < minKnobRatio || knobRatio > maxKnobRatio) return null

        if (requireDarkTroughRatio) {
            val troughPixels = countNonKnobTroughPixels(region, tightL, tightR, tightT, tightB, knob, troughLumRef + 8.0)
            val nonKnobArea = ((tightR - tightL) - knob.count()).coerceAtLeast(1) * (tightB - tightT).coerceAtLeast(1)
            if (troughPixels.toFloat() / nonKnobArea < 0.30f) return null
        }

        val knobMid = (knob.first + knob.last) / 2f
        val centre = ((knobMid - spanStart) / (spanEnd - spanStart).coerceAtLeast(1)).coerceIn(0f, 1f)
        val trackLeftExists = (knob.first - spanStart) >= spanW * 0.08f
        val trackRightExists = (spanEnd - knob.last) >= spanW * 0.08f || centre >= 0.5f
        if (!trackLeftExists && !trackRightExists) return null

        val trackChroma = meanNonKnobChroma(region, tightL, tightR, tightT, tightB, knob)
        val geomConf = (kotlin.math.abs(centre - 0.5f) * 2f).coerceIn(0f, 1f)
        val colorSupport = when {
            centre >= 0.60f && trackChroma >= 40f -> 0.15f
            centre <= 0.40f && trackChroma <= 30f -> 0.10f
            else -> 0f
        }
        val conf = (geomConf + colorSupport).coerceIn(0f, 1f)
        return when {
            centre >= 0.60f -> Result(SwitchState.ON, conf, tightL, tightR, tightT, tightB)
            centre <= 0.40f -> Result(SwitchState.OFF, conf, tightL, tightR, tightT, tightB)
            else -> Result(SwitchState.UNREADABLE, geomConf, tightL, tightR, tightT, tightB)
        }
    }

    private data class TrackBounds(val left: Int, val right: Int, val top: Int, val bottom: Int)

    private fun luminanceOf(px: Int): Double {
        val r = (px shr 16) and 0xFF
        val g = (px shr 8) and 0xFF
        val b = px and 0xFF
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    private fun sampleOuterBackgroundRgb(region: ArgbRegion): IntArray? {
        val w = region.width
        val h = region.height
        // Use leftmost & rightmost edge columns (avoids falling inside a tall pill or neighboring box padding when possible).
        val rs = ArrayList<Int>(32)
        val gs = ArrayList<Int>(32)
        val bs = ArrayList<Int>(32)
        val xs = listOf(0, 1, w - 2, w - 1).filter { it in 0 until w }.distinct()
        val ys = listOf(0, 1, h / 2, h - 2, h - 1).filter { it in 0 until h }.distinct()
        for (y in ys) {
            for (x in xs) {
                val px = region.pixels[y * w + x]
                rs += (px shr 16) and 0xFF
                gs += (px shr 8) and 0xFF
                bs += px and 0xFF
            }
        }
        if (rs.isEmpty()) return null
        rs.sort(); gs.sort(); bs.sort()
        // Use upper-quartile on dark panels so panel bg (#1B1C1E) beats any recessed trough pixels touching crop edge.
        val idx = (rs.size * 3 / 4).coerceIn(0, rs.lastIndex)
        return intArrayOf(rs[idx], gs[idx], bs[idx])
    }

    private fun countNonKnobTroughPixels(
        region: ArgbRegion,
        left: Int,
        right: Int,
        top: Int,
        bottom: Int,
        knob: IntRange,
        maxLum: Double
    ): Int {
        val w = region.width
        var hits = 0
        val yStart = top.coerceIn(0, region.height - 1)
        val yEnd = bottom.coerceIn(yStart + 1, region.height)
        for (y in yStart until yEnd) {
            for (x in left.coerceIn(0, w) until right.coerceIn(0, w)) {
                if (x in knob) continue
                if (luminanceOf(region.pixels[y * w + x]) <= maxLum) hits++
            }
        }
        return hits
    }

    private fun estimateBaselineLuminance(region: ArgbRegion): Double {
        val w = region.width
        val h = region.height
        val lums = ArrayList<Double>(32)
        val xs = listOf(0, 1, w - 2, w - 1).filter { it in 0 until w }
        val ys = listOf(0, 1, h / 2, h - 2, h - 1).filter { it in 0 until h }
        for (y in ys) {
            for (x in xs) {
                lums += luminanceOf(region.pixels[y * w + x])
            }
        }
        if (lums.isEmpty()) return 0.0
        lums.sort()
        return lums[lums.size / 2]
    }

    private fun meanNonKnobChroma(
        region: ArgbRegion,
        left: Int,
        right: Int,
        top: Int,
        bottom: Int,
        knob: IntRange
    ): Float {
        val w = region.width
        var sum = 0L
        var count = 0
        val yStart = top.coerceIn(0, region.height - 1)
        val yEnd = bottom.coerceIn(yStart + 1, region.height)
        for (y in yStart until yEnd) {
            for (x in left.coerceIn(0, w) until right.coerceIn(0, w)) {
                if (x in knob) continue
                val px = region.pixels[y * w + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                sum += (maxOf(r, maxOf(g, b)) - minOf(r, minOf(g, b)))
                count++
            }
        }
        return if (count == 0) 0f else sum.toFloat() / count
    }

    private fun estimateTrackBounds(region: ArgbRegion, knob: IntRange, minTrackRgbDiff: Int = 28): TrackBounds {
        val w = region.width
        val h = region.height
        val knobW = (knob.last - knob.first + 1).coerceAtLeast(4)
        // Sample background color from outer corners (for low-contrast dark mode, prefer panel bg over dark trough edge).
        val bg = if (minTrackRgbDiff < 28) {
            sampleOuterBackgroundRgb(region) ?: return TrackBounds(0, w, 0, h)
        } else {
            val bgSamplesX = listOf(0, 1, w - 2, w - 1).filter { it in 0 until w }
            val bgSamplesY = listOf(0, h - 1).filter { it in 0 until h }.distinct()
            var bgR = 0; var bgG = 0; var bgB = 0; var count = 0
            for (y in bgSamplesY) {
                for (x in bgSamplesX) {
                    val px = region.pixels[y * w + x]
                    bgR += (px shr 16) and 0xFF
                    bgG += (px shr 8) and 0xFF
                    bgB += px and 0xFF
                    count++
                }
            }
            if (count == 0) return TrackBounds(0, w, 0, h)
            intArrayOf(bgR / count, bgG / count, bgB / count)
        }
        val bgR = bg[0]; val bgG = bg[1]; val bgB = bg[2]

        fun pixelDiffersFromBg(x: Int, y: Int): Boolean {
            val px = region.pixels[y * w + x]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            return kotlin.math.abs(r - bgR) + kotlin.math.abs(g - bgG) + kotlin.math.abs(b - bgB) >= minTrackRgbDiff
        }

        val midYStart = (h / 4).coerceIn(0, h - 1)
        val midYEnd = ((h * 3) / 4).coerceIn(midYStart, h - 1)
        fun colMatchesTrack(x: Int): Boolean {
            if (x in knob) return true
            var diffSum = 0
            var matchingRows = 0
            var rows = 0
            for (y in midYStart..midYEnd) {
                val px = region.pixels[y * w + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val d = kotlin.math.abs(r - bgR) + kotlin.math.abs(g - bgG) + kotlin.math.abs(b - bgB)
                diffSum += d
                if (d >= minTrackRgbDiff) matchingRows++
                rows++
            }
            return rows > 0 && ((diffSum / rows) >= (minTrackRgbDiff + 2) || matchingRows >= maxOf(2, rows / 4))
        }

        var l = knob.first
        while (l > 0 && colMatchesTrack(l - 1)) l--
        var r = knob.last + 1
        while (r < w && colMatchesTrack(r)) r++

        val validHoriz = (r - l) >= knobW + 6 && (r - l) <= w
        val outL = if (validHoriz) l else 0
        val outR = if (validHoriz) r else w

        // Tight vertical track bounds inside [outL, outR]
        var t = 0
        while (t < h) {
            var diffCols = 0
            for (x in outL until outR) if (pixelDiffersFromBg(x, t)) diffCols++
            if (diffCols >= maxOf(3, (outR - outL) / 5)) break
            t++
        }
        var b = h
        while (b > t + 1) {
            var diffCols = 0
            for (x in outL until outR) if (pixelDiffersFromBg(x, b - 1)) diffCols++
            if (diffCols >= maxOf(3, (outR - outL) / 5)) break
            b--
        }
        val validVert = (b - t) >= 6 && (b - t) <= h
        return TrackBounds(
            left = outL,
            right = outR,
            top = if (validVert) t else 0,
            bottom = if (validVert) b else h
        )
    }

    /**
     * Compares Bet vs Auto tab regions to determine which tab pill is visually highlighted (active).
     * Combines mean pill luminance with top-quantile text/highlight brightness so both dark-mode
     * (#2C2D31 + bright white text vs #141517 + muted grey text) and light-mode themes work.
     */
    fun detectActiveTab(betRegion: ArgbRegion, autoRegion: ArgbRegion): com.example.service.ActiveTabState {
        val betLum = meanLuminance(betRegion) ?: return com.example.service.ActiveTabState.UNKNOWN
        val autoLum = meanLuminance(autoRegion) ?: return com.example.service.ActiveTabState.UNKNOWN
        val diff = autoLum - betLum
        if (diff >= 16f) return com.example.service.ActiveTabState.AUTO
        if (diff <= -16f) return com.example.service.ActiveTabState.BET

        val betPeak = topQuantileLuminance(betRegion) ?: return com.example.service.ActiveTabState.UNKNOWN
        val autoPeak = topQuantileLuminance(autoRegion) ?: return com.example.service.ActiveTabState.UNKNOWN
        val peakDiff = autoPeak - betPeak
        return when {
            diff >= 7f && peakDiff >= 25f -> com.example.service.ActiveTabState.AUTO
            diff <= -7f && peakDiff <= -25f -> com.example.service.ActiveTabState.BET
            else -> com.example.service.ActiveTabState.UNKNOWN
        }
    }

    private fun meanLuminance(region: ArgbRegion): Float? {
        val w = region.width
        val h = region.height
        val total = w * h
        if (w < 8 || h < 6 || region.pixels.size < total) return null
        var sum = 0.0
        for (i in 0 until total) {
            val argb = region.pixels[i]
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            sum += (0.299 * r + 0.587 * g + 0.114 * b)
        }
        return (sum / total).toFloat()
    }

    private fun topQuantileLuminance(region: ArgbRegion): Float? {
        val w = region.width
        val h = region.height
        val total = w * h
        if (w < 8 || h < 6 || region.pixels.size < total) return null
        val step = maxOf(1, total / 256)
        val samples = ArrayList<Double>(256)
        var idx = 0
        while (idx < total) {
            samples += luminanceOf(region.pixels[idx])
            idx += step
        }
        if (samples.isEmpty()) return null
        samples.sort()
        val from = (samples.size * 0.85).toInt().coerceIn(0, samples.lastIndex)
        var sum = 0.0
        var cnt = 0
        for (i in from until samples.size) {
            sum += samples[i]
            cnt++
        }
        return if (cnt == 0) null else (sum / cnt).toFloat()
    }

    private fun isNearWhite(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val maxC = maxOf(r, maxOf(g, b))
        val minC = minOf(r, minOf(g, b))
        return minC >= 205 && (maxC - minC) <= 28
    }
}
