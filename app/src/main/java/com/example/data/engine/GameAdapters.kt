package com.example.data.engine

import com.example.data.model.ColorClassifier
import com.example.data.model.CrashColorCategory
import com.example.service.ScreenMap
import java.util.Locale

interface GameAdapter {
    val gameId: String
    val displayedGameName: String
    val supportedPlatforms: List<String>

    fun detectGame(
        packageName: String,
        url: String?,
        pageHints: List<String> = emptyList(),
        rawTexts: List<String> = emptyList()
    ): Boolean

    fun detectMultiplierColor(
        pixelSampleHex: String?,
        multiplier: Double?,
        lowThreshold: Double = 2.00,
        bigThreshold: Double = 10.00
    ): Triple<String, CrashColorCategory, Boolean> {
        if (!pixelSampleHex.isNullOrBlank()) {
            val normalized = ColorClassifier.normalizeHex(pixelSampleHex)
            val category = ColorClassifier.classifyHex(normalized)
            return Triple(normalized, category, true)
        }
        val cat = if (multiplier != null && multiplier >= 1.0) {
            ColorClassifier.fallbackCategoryForMultiplier(multiplier, lowThreshold, bigThreshold)
        } else {
            CrashColorCategory.Other
        }
        return Triple(cat.defaultHex, cat, false)
    }
}

class AviatorGameAdapter : GameAdapter {
    override val gameId: String = "aviator"
    override val displayedGameName: String = "Aviator"
    override val supportedPlatforms: List<String> = listOf(
        "SportyBet",
        "BetPawa",
        "Betway",
        "Chrome Web",
        "Mobile Browser",
        "Spribe Aviator"
    )

    override fun detectGame(
        packageName: String,
        url: String?,
        pageHints: List<String>,
        rawTexts: List<String>
    ): Boolean {
        val lowerUrl = url?.lowercase(Locale.US).orEmpty()
        val lowerPkg = packageName.lowercase(Locale.US)
        val combined = (pageHints + rawTexts).joinToString(" ").lowercase(Locale.US)
        if (lowerUrl.contains("jetx") || lowerUrl.contains("spaceman")) return false
        return lowerUrl.contains("aviator") ||
            lowerUrl.contains("spribe") ||
            lowerUrl.contains("betpawa") ||
            lowerUrl.contains("sportybet") ||
            lowerUrl.contains("betway") ||
            combined.contains("aviator") ||
            combined.contains("spribe") ||
            combined.contains("flew away") ||
            lowerPkg.contains("betpawa") ||
            lowerPkg.contains("sportybet") ||
            lowerPkg.contains("betway")
    }

    companion object {
        fun detectExplicitAviator(
            url: String?,
            pageHints: List<String> = emptyList(),
            rawTexts: List<String> = emptyList()
        ): Boolean {
            val lowerUrl = url?.lowercase(Locale.US).orEmpty()
            if (lowerUrl.contains("jetx") || lowerUrl.contains("spaceman")) return false
            val combined = (pageHints + rawTexts).joinToString(" ").lowercase(Locale.US)
            return lowerUrl.contains("aviator") ||
                lowerUrl.contains("spribe") ||
                combined.contains("aviator") ||
                combined.contains("spribe") ||
                combined.contains("flew away")
        }

        /** True when the screen belongs to Betway. BetPawa rules are untouched; Betway only adds a profile id. */
        fun isBetway(packageName: String, url: String?, pageHints: List<String> = emptyList()): Boolean {
            val hay = (listOf(packageName, url.orEmpty()) + pageHints).joinToString(" ").lowercase(Locale.US)
            return hay.contains("betway") && !hay.contains("betpawa")
        }
    }
}

class JetXGameAdapter : GameAdapter {
    override val gameId: String = "jetx"
    override val displayedGameName: String = "JetX"
    override val supportedPlatforms: List<String> = listOf(
        "SmartSoft JetX",
        "BetPawa",
        "SportyBet",
        "Chrome Web"
    )

    override fun detectGame(
        packageName: String,
        url: String?,
        pageHints: List<String>,
        rawTexts: List<String>
    ): Boolean {
        val lowerUrl = url?.lowercase(Locale.US).orEmpty()
        val combined = (pageHints + rawTexts).joinToString(" ").lowercase(Locale.US)
        return lowerUrl.contains("jetx") ||
            combined.contains("jetx") ||
            combined.contains("smartsoft") ||
            (combined.contains("collect") && combined.contains("jet"))
    }
}

class SpacemanGameAdapter : GameAdapter {
    override val gameId: String = "spaceman"
    override val displayedGameName: String = "Spaceman"
    override val supportedPlatforms: List<String> = listOf(
        "Pragmatic Spaceman",
        "SportyBet",
        "Chrome Web"
    )

    override fun detectGame(
        packageName: String,
        url: String?,
        pageHints: List<String>,
        rawTexts: List<String>
    ): Boolean {
        val lowerUrl = url?.lowercase(Locale.US).orEmpty()
        val combined = (pageHints + rawTexts).joinToString(" ").lowercase(Locale.US)
        return lowerUrl.contains("spaceman") ||
            combined.contains("spaceman") ||
            combined.contains("pragmatic")
    }
}

class GenericCrashGameAdapter(
    dynamicGameId: String = "unknown",
    dynamicGameTitle: String = "Unknown"
) : GameAdapter {
    override val gameId: String = dynamicGameId
    override val displayedGameName: String = dynamicGameTitle
    override val supportedPlatforms: List<String> = listOf("Chrome Web", "Mobile Browser", "Native App")

    override fun detectGame(
        packageName: String,
        url: String?,
        pageHints: List<String>,
        rawTexts: List<String>
    ): Boolean {
        val pkgLower = packageName.lowercase(Locale.US)
        val combined = (pageHints + rawTexts).joinToString(" ").lowercase(Locale.US)
        return pkgLower.contains("chrome") ||
            pkgLower.contains("browser") ||
            combined.contains("crash") ||
            combined.contains("round history") ||
            combined.contains("flew away") ||
            combined.contains("multiplier")
    }
}

object GameAdapterRegistry {
    private val specificAdapters: List<GameAdapter> = listOf(
        JetXGameAdapter(),
        SpacemanGameAdapter(),
        AviatorGameAdapter()
    )

    fun allAdapters(): List<GameAdapter> = specificAdapters + GenericCrashGameAdapter()

    fun isGenericGameIdentity(gameId: String?, gameTitle: String? = null): Boolean {
        val idLower = gameId?.trim()?.lowercase(Locale.US).orEmpty()
        val titleLower = gameTitle?.trim()?.lowercase(Locale.US).orEmpty()
        val idGeneric = idLower.isBlank() || idLower == "unknown" || idLower == "crash_game"
        val titleGeneric = titleLower.isBlank() || titleLower == "unknown" || titleLower == "crash game"
        return idGeneric && (titleLower.isBlank() || titleGeneric)
    }

    fun resolveForScreenMap(map: ScreenMap): GameAdapter =
        resolveForScreenMap(map, lockedGameId = null, lockedGameTitle = null)

    fun resolveForScreenMap(
        map: ScreenMap,
        lockedGameId: String?,
        lockedGameTitle: String? = null
    ): GameAdapter {
        val cleanLockedId = lockedGameId?.trim()?.takeIf { !isGenericGameIdentity(it, lockedGameTitle) }
        val cleanLockedTitle = lockedGameTitle?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) && !it.equals("Crash Game", ignoreCase = true)
        }

        val explicitId = map.detectedGameId?.trim()?.takeIf { !isGenericGameIdentity(it) }
        if (explicitId != null) {
            specificAdapters.firstOrNull { it.gameId.equals(explicitId, ignoreCase = true) }?.let { return it }
            if (cleanLockedId == null || !explicitId.equals(cleanLockedId, ignoreCase = true)) {
                val explicitTitle = map.gameName.trim().takeIf {
                    it.isNotBlank() && !it.equals("Crash Game", ignoreCase = true) && !it.equals("Unknown", ignoreCase = true)
                } ?: explicitId.replaceFirstChar { ch -> ch.uppercaseChar() }
                return GenericCrashGameAdapter(dynamicGameId = explicitId, dynamicGameTitle = explicitTitle)
            }
        }

        val hints = listOfNotNull(map.gameName, map.siteUrl, map.fullUrl)
        val urlOrPrimary = map.fullUrl ?: map.siteUrl
        val rawTexts = map.visibleTexts.ifEmpty { hints }

        // If a non-generic game is already locked for this session, only switch when a DIFFERENT specific
        // game clearly matches via game-specific tokens (never platform brand alone, never Generic fallback).
        if (cleanLockedId != null) {
            val specificSwitch = specificAdapters.firstOrNull { adapter ->
                if (adapter.gameId.equals(cleanLockedId, ignoreCase = true)) return@firstOrNull false
                if (adapter is AviatorGameAdapter) {
                    AviatorGameAdapter.detectExplicitAviator(urlOrPrimary, hints, rawTexts)
                } else {
                    adapter.detectGame(map.packageName, urlOrPrimary, hints, rawTexts)
                }
            }
            if (specificSwitch != null) {
                return specificSwitch
            }
            specificAdapters.firstOrNull { it.gameId.equals(cleanLockedId, ignoreCase = true) }?.let { return it }
            return GenericCrashGameAdapter(
                dynamicGameId = cleanLockedId,
                dynamicGameTitle = cleanLockedTitle ?: cleanLockedId.replaceFirstChar { ch -> ch.uppercaseChar() }
            )
        }

        specificAdapters.firstOrNull {
            it.detectGame(map.packageName, urlOrPrimary, hints, rawTexts)
        }?.let { return it }

        val slugId = map.gameName.trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "unknown" }
        val title = map.gameName.ifBlank { "Aviator" }
        return GenericCrashGameAdapter(dynamicGameId = slugId, dynamicGameTitle = title)
    }
}
