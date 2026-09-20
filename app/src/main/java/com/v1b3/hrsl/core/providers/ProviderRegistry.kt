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
        // Rank 1: CNCVerse Mobile -> Turbo Network
        ProviderConfig("netflixm", "Neftlix (Turbo)", Color(0xFFE50914), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Fast Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("primevideom", "PrimVideo (Turbo)", Color(0xFF00A8E1), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Fast Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("hotstarm", "HotStarr (Turbo)", Color(0xFF0084FF), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Fast Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("disneym", "Dizzy+ (Turbo)", Color(0xFF113CCF), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Fast Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("marvelm", "Marvl (Turbo)", Color(0xFFE23636), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Fast Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("star warsm", "Space Wars (Turbo)", Color(0xFFFFE81F), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Fast Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("pixarm", "Pixart (Turbo)", Color(0xFF4FC3F7), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Fast Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),

        // Rank 2: CNCVerse Desktop -> Alpha Network
        ProviderConfig("netflix", "Neftlix (Alpha)", Color(0xFFE50914), ProviderTier.DESKTOP_MIRRORS, "1080p Alpha · Master Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("prime video", "PrimVideo (Alpha)", Color(0xFF00A8E1), ProviderTier.DESKTOP_MIRRORS, "1080p Alpha · Master Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("hotstar", "HotStarr (Alpha)", Color(0xFF0084FF), ProviderTier.DESKTOP_MIRRORS, "1080p Alpha · Master Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("disney", "Dizzy+ (Alpha)", Color(0xFF113CCF), ProviderTier.DESKTOP_MIRRORS, "1080p Alpha · Master Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("marvel", "Marvl (Alpha)", Color(0xFFE23636), ProviderTier.DESKTOP_MIRRORS, "1080p Alpha · Master Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("star wars", "Space Wars (Alpha)", Color(0xFFFFE81F), ProviderTier.DESKTOP_MIRRORS, "1080p Alpha · Master Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("pixar", "Pixart (Alpha)", Color(0xFF4FC3F7), ProviderTier.DESKTOP_MIRRORS, "1080p Alpha · Master Stream", edgeSupported = true, isOttBypassFilter = true),

        // Rank 3: Piratexplay -> PiratePlay
        ProviderConfig("piratexplay", "PiratePlay (Anime)", Color(0xFF00E676), ProviderTier.ANIME_SPECIALIST, "1080p · Multi-Audio Anime", isOttBypassFilter = true),

        // Rank 4: 4K HDHUB -> 4K Hubby
        ProviderConfig("4k hdhub", "4K Hubby (UHD)", Color(0xFF00E5FF), ProviderTier.UHD_SCRAPER, "4K HDR · Ultra Bitrate", isOttBypassFilter = true),
        ProviderConfig("fourkhdhub", "4K Hubby (UHD)", Color(0xFF00E5FF), ProviderTier.UHD_SCRAPER, "4K HDR · Ultra Bitrate", isOttBypassFilter = true),

        // Rank 5: MovieBox -> MoviBox Global
        ProviderConfig("moviebox", "MoviBox (Global)", Color(0xFFFFB800), ProviderTier.GLOBAL_REST, "Global CDN · Multi-Quality", edgeSupported = true),

        // Rank 6: MovieBox IN -> MoviBox Desi
        ProviderConfig("movieboxin", "MoviBox (Desi)", Color(0xFFFF5722), ProviderTier.REGIONAL_REST, "Desi Regional · Multi-Audio", edgeSupported = true)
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
