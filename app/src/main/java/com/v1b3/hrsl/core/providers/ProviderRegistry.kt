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
 * 5. Aura Cinema (Rank 5: Global Multi-Quality)
 */
object ProviderRegistry {

    enum class ProviderTier(val priority: Int, val description: String) {
        MOBILE_MIRRORS(1, "High-Speed Mobile OTT Mirrors"),
        DESKTOP_MIRRORS(2, "Desktop OTT Mirrors"),
        ANIME_SPECIALIST(3, "Specialized Anime & Animation Engine"),
        UHD_SCRAPER(4, "High-Bitrate 4K HDR Scraper"),
        GLOBAL_REST(5, "Global REST Proxy Provider"),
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
        // Rank 1: Mobile Network -> Velvet & Elements (Mobile)
        ProviderConfig("velvetm", "Velvet Turbo", Color(0xFFE50914), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("cobaltm", "Cobalt Turbo", Color(0xFF00A8E1), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("solarism", "Solaris Turbo", Color(0xFF0084FF), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("fablem", "Fable+ Turbo", Color(0xFF113CCF), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("apexherom", "Apex Hero", Color(0xFFE23636), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("cosmosm", "Cosmos Turbo", Color(0xFFFFE81F), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("tooncraftm", "ToonCraft Turbo", Color(0xFF4FC3F7), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),

        // Backward-compatible keys for Rank 1
        ProviderConfig("netflixm", "Velvet Turbo", Color(0xFFE50914), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("primevideom", "Cobalt Turbo", Color(0xFF00A8E1), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("hotstarm", "Solaris Turbo", Color(0xFF0084FF), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("disneym", "Fable+ Turbo", Color(0xFF113CCF), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("marvelm", "Apex Hero", Color(0xFFE23636), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("star warsm", "Cosmos Turbo", Color(0xFFFFE81F), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),
        ProviderConfig("pixarm", "ToonCraft Turbo", Color(0xFF4FC3F7), ProviderTier.MOBILE_MIRRORS, "1080p Turbo · Direct Stream", edgeSupported = true, isOttBypassFilter = true, isMobile = true),

        // Rank 2: Desktop Network -> Velvet & Elements (Master)
        ProviderConfig("velvet", "Velvet Master", Color(0xFFE50914), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("cobalt", "Cobalt Master", Color(0xFF00A8E1), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("solaris", "Solaris Master", Color(0xFF0084FF), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("fable", "Fable+ Master", Color(0xFF113CCF), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("apexhero", "Apex Action", Color(0xFFE23636), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("cosmos", "Cosmos Galaxy", Color(0xFFFFE81F), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("tooncraft", "ToonCraft Studio", Color(0xFF4FC3F7), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),

        // Backward-compatible keys for Rank 2
        ProviderConfig("netflix", "Velvet Master", Color(0xFFE50914), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("prime video", "Cobalt Master", Color(0xFF00A8E1), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("hotstar", "Solaris Master", Color(0xFF0084FF), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("disney", "Fable+ Master", Color(0xFF113CCF), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("marvel", "Apex Action", Color(0xFFE23636), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("star wars", "Cosmos Galaxy", Color(0xFFFFE81F), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),
        ProviderConfig("pixar", "ToonCraft Studio", Color(0xFF4FC3F7), ProviderTier.DESKTOP_MIRRORS, "1080p Master · Cinema Stream", edgeSupported = true, isOttBypassFilter = true),

        // Rank 3: Anime Specialist
        ProviderConfig("kitsuneanime", "Kitsune Anime", Color(0xFF00E676), ProviderTier.ANIME_SPECIALIST, "1080p · Multi-Audio Anime", isOttBypassFilter = true),
        ProviderConfig("piratexplay", "Kitsune Anime", Color(0xFF00E676), ProviderTier.ANIME_SPECIALIST, "1080p · Multi-Audio Anime", isOttBypassFilter = true),

    // Rank 4: 4K UHD Scraper (Content-filtered)
    ProviderConfig("onyx4k", "Onyx 4K UHD", Color(0xFF00E5FF), ProviderTier.UHD_SCRAPER, "4K HDR Master Bitrate", isOttBypassFilter = false),
    ProviderConfig("4k hdhub", "Onyx 4K UHD", Color(0xFF00E5FF), ProviderTier.UHD_SCRAPER, "4K HDR Master Bitrate", isOttBypassFilter = false),
    ProviderConfig("fourkhdhub", "Onyx 4K UHD", Color(0xFF00E5FF), ProviderTier.UHD_SCRAPER, "4K HDR Master Bitrate", isOttBypassFilter = false),
        // Rank 5: Global Multi-Quality
        ProviderConfig("auracinema", "Aura Cinema", Color(0xFF8B5CF6), ProviderTier.GLOBAL_REST, "Global CDN · Multi-Quality", edgeSupported = true)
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

    /**
     * Strict catalog display ranking:
     * 1. Netflix / Velvet (Desktop & Mobile)
     * 2. Prime Video / Cobalt (Desktop & Mobile)
     * 3. Hotstar / Solaris (Desktop & Mobile)
     * 4. Fable+ / Disney+ (Desktop & Mobile)
     * 5. Apex Action / Marvel (Desktop & Mobile)
     * 6. Cosmos Galaxy / Star Wars (Desktop & Mobile)
     * 7. ToonCraft Studio / Pixar (Desktop & Mobile)
     * 8. Onyx 4K UHD Scraper
     * 9. Aura Cinema (Global CDN / Regional)
     * 10. Kitsune Anime
     */
    fun getRank(rawName: String): Int {
        val n = rawName.lowercase().trim()
        return when {
            n.contains("netflix") || n.contains("velvet") -> if (n.endsWith("m")) 12 else 10
            n.contains("prime") || n.contains("cobalt") -> if (n.endsWith("m")) 22 else 20
            n.contains("hotstar") || n.contains("solaris") -> if (n.endsWith("m")) 32 else 30
            n.contains("fable") || n.contains("disney") -> if (n.endsWith("m")) 42 else 40
            n.contains("apex") || n.contains("marvel") -> if (n.endsWith("m")) 52 else 50
            n.contains("cosmos") || n.contains("star wars") -> if (n.endsWith("m")) 62 else 60
            n.contains("tooncraft") || n.contains("pixar") -> if (n.endsWith("m")) 72 else 70
            n.contains("onyx") || n.contains("4k hdhub") || n.contains("fourkhdhub") -> 80
            n.contains("aura") -> 90
            n.contains("kitsune") || n.contains("piratexplay") -> 100
            else -> 999
        }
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
