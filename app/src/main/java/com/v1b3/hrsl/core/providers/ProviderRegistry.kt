package com.v1b3.hrsl.core.providers

import androidx.compose.ui.graphics.Color
import com.lagradost.cloudstream3.MainAPI

/**
 * Systematic Provider Architecture Registry.
 *
 * Centralizes provider configuration, priority ranking, branding, edge contracts,
 * content filtering, and metadata across the entire HRSL application.
 *
 * Ranking Order (User Mandated):
 * 1. CNCVerse Mobile (Rank 1: NetflixM, PrimeVideoM, HotstarM, DisneyM, MarvelM, Star WarsM, PixarM)
 * 2. CNCVerse Desktop (Rank 2: Netflix, Prime Video, Hotstar, Disney, Marvel, Star Wars, Pixar)
 * 3. Piratexplay (Rank 3: Anime, Cartoons, Series)
 * 4. 4K HDHUB (Rank 4: 4K HDR & 1080p Scraper)
 * 5. MovieBox (Rank 5: Global Multi-Quality)
 * 6. MovieBox IN (Rank 6: Regional Indian Streams)
 */
object ProviderRegistry {

    enum class ProviderTier(val priority: Int, val description: String) {
        MOBILE_MIRRORS(1, "High-Speed Mobile OTT Mirrors"),
        DESKTOP_MIRRORS(2, "Desktop OTT Mirrors"),
        ANIME_SPECIALIST(3, "Specialized Anime & Animation Engine"),
        UHD_SCRAPER(4, "High-Bitrate 4K HDR Scraper"),
        GLOBAL_REST(5, "Global REST Proxy Provider"),
        REGIONAL_REST(6, "Regional Indian REST Provider"),
        UNKNOWN(99, "Generic Extension Provider")
    }

    data class ProviderConfig(
        val key: String,
        val displayName: String,
        val brandColor: Color,
        val tier: ProviderTier,
        val qualityBadge: String,
        val edgeSupported: Boolean = false,
        val isOttBypassFilter: Boolean = false,
        val isMobile: Boolean = false
    )

    // Master canonical list in strict user priority ranking order
    val RANKED_PROVIDERS = listOf(
        // Rank 1: CNCVerse Mobile
        ProviderConfig("netflixm", "Netflix (Mobile)", Color(0xFFE50914), ProviderTier.MOBILE_MIRRORS, "1080p Mobile · Fast CDN", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("primevideom", "Prime Video (Mobile)", Color(0xFF00A8E1), ProviderTier.MOBILE_MIRRORS, "1080p Mobile · Fast CDN", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("hotstarm", "Hotstar (Mobile)", Color(0xFF0084FF), ProviderTier.MOBILE_MIRRORS, "1080p Mobile · Fast CDN", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("disneym", "Disney+ (Mobile)", Color(0xFF113CCF), ProviderTier.MOBILE_MIRRORS, "1080p Mobile · Fast CDN", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("marvelm", "Marvel (Mobile)", Color(0xFFE23636), ProviderTier.MOBILE_MIRRORS, "1080p Mobile · Fast CDN", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("star warsm", "Star Wars (Mobile)", Color(0xFFFFE81F), ProviderTier.MOBILE_MIRRORS, "1080p Mobile · Fast CDN", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("pixarm", "Pixar (Mobile)", Color(0xFF4FC3F7), ProviderTier.MOBILE_MIRRORS, "1080p Mobile · Fast CDN", edgeSupported = true, isOttBypassFilter = true, isMobile = true),

        // Rank 2: CNCVerse Desktop
        ProviderConfig("netflix", "Netflix (CNCVerse)", Color(0xFFE50914), ProviderTier.DESKTOP_MIRRORS, "1080p Web-DL · Netflix", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("prime video", "Prime Video (CNCVerse)", Color(0xFF00A8E1), ProviderTier.DESKTOP_MIRRORS, "1080p Web-DL · Prime Video", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("hotstar", "Hotstar (CNCVerse)", Color(0xFF0084FF), ProviderTier.DESKTOP_MIRRORS, "1080p Web-DL · Hotstar", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("disney", "Disney+ (CNCVerse)", Color(0xFF113CCF), ProviderTier.DESKTOP_MIRRORS, "1080p Web-DL · Disney+", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("marvel", "Marvel", Color(0xFFE23636), ProviderTier.DESKTOP_MIRRORS, "1080p Web-DL · Marvel", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("star wars", "Star Wars", Color(0xFFFFE81F), ProviderTier.DESKTOP_MIRRORS, "1080p Web-DL · Star Wars", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("pixar", "Pixar", Color(0xFF4FC3F7), ProviderTier.DESKTOP_MIRRORS, "1080p Web-DL · Pixar", edgeSupported = true, isOttBypassFilter = true),

        // Rank 3: Piratexplay
        ProviderConfig("piratexplay", "Piratexplay (Anime)", Color(0xFF00E676), ProviderTier.ANIME_SPECIALIST, "1080p Web-DL · Anime", isOttBypassFilter = true),

        // Rank 4: 4K HDHUB
        ProviderConfig("4k hdhub", "4K HDHUB", Color(0xFF00E5FF), ProviderTier.UHD_SCRAPER, "4K HDR · 1080p Fast CDN", isOttBypassFilter = true),
        ProviderConfig("fourkhdhub", "4K HDHUB", Color(0xFF00E5FF), ProviderTier.UHD_SCRAPER, "4K HDR · 1080p Fast CDN", isOttBypassFilter = true),

        // Rank 5: MovieBox
        ProviderConfig("moviebox", "MovieBox", Color(0xFFFFB800), ProviderTier.GLOBAL_REST, "Multi-Quality · Fast CDN", edgeSupported = true),

        // Rank 6: MovieBox IN
        ProviderConfig("movieboxin", "MovieBox IN", Color(0xFFFF5722), ProviderTier.REGIONAL_REST, "Multi-Audio · Fast CDN", edgeSupported = true)
    )

    fun resolveConfig(rawName: String?): ProviderConfig? {
        if (rawName.isNullOrBlank()) return null
        val n = rawName.lowercase().trim()
        val isM = n.endsWith("m")
        return RANKED_PROVIDERS.firstOrNull { cfg ->
            if (cfg.isMobile != isM) false
            else if (n == cfg.key) true
            else if (n.replace(" ", "") == cfg.key.replace(" ", "")) true
            else if (n.contains(cfg.key)) true
            else false
        } ?: RANKED_PROVIDERS.firstOrNull { cfg ->
            n.contains(cfg.key)
        }
    }

    fun getDisplayName(rawName: String): String {
        val cfg = resolveConfig(rawName)
        if (cfg != null) return cfg.displayName
        val n = rawName.lowercase().trim()
        return when {
            n.endsWith("m") -> "${rawName.removeSuffix("M").removeSuffix("m")} (Mobile)"
            else -> rawName
        }
    }

    fun getBrandColor(rawName: String): Color {
        return resolveConfig(rawName)?.brandColor ?: Color(0xFF9E9E9E)
    }

    fun getServerQualityBadge(rawName: String, candidateTitle: String = ""): String {
        val hasHindi = candidateTitle.contains("hindi", ignoreCase = true) ||
                       candidateTitle.contains("dual", ignoreCase = true) ||
                       candidateTitle.contains("multi", ignoreCase = true)
        val cfg = resolveConfig(rawName)
        val base = cfg?.qualityBadge ?: "Available Server"
        return if (hasHindi && !base.contains("Hindi")) {
            "$base (Hindi)"
        } else {
            base
        }
    }

    fun getRank(rawName: String): Int {
        val cfg = resolveConfig(rawName)
        return cfg?.tier?.priority ?: 99
    }

    fun isOttBypassFilter(rawName: String): Boolean {
        return resolveConfig(rawName)?.isOttBypassFilter ?: false
    }

    fun isEdgeRecipeSupported(rawName: String): Boolean {
        return resolveConfig(rawName)?.edgeSupported ?: false
    }

    fun isProviderMatch(nameA: String?, nameB: String?): Boolean {
        if (nameA.isNullOrBlank() || nameB.isNullOrBlank()) return false
        if (nameA.equals(nameB, ignoreCase = true)) return true
        val a = nameA.lowercase().trim()
        val b = nameB.lowercase().trim()
        if (a == b) return true

        val aIsM = a.endsWith("m")
        val bIsM = b.endsWith("m")
        if (aIsM != bIsM) return false

        val cfgA = resolveConfig(a)
        val cfgB = resolveConfig(b)
        if (cfgA != null && cfgB != null) {
            return cfgA.key == cfgB.key || (cfgA.tier == cfgB.tier && cfgA.displayName == cfgB.displayName)
        }
        return false
    }

    fun <T : MainAPI> sortProvidersByRank(providers: List<T>): List<T> {
        return providers.sortedWith(compareBy({ getRank(it.name) }, { it.name }))
    }
}
