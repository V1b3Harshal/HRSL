package com.v1b3.hrsl.core.filter

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SearchResponse

object ContentFilter {
    // Strict regex matching unmonitored adult platforms, B-grade erotica, and explicit scraper tags
    private val ADULT_PATTERN = Regex(
        "(?i)\\b(" +
        "18\\s*\\+|" +
        "18\\s*plus|" +
        "xxx|" +
        "porn\\w*|" +
        "erotic\\w*|" +
        "jav|" +
        "hentai|" +
        "nsfw|" +
        "ullu|" +
        "kooku|" +
        "primeplay|" +
        "rabbit\\s*movies|" +
        "fliz|" +
        "hot\\s*shots|" +
        "hot\\s*web\\s*series|" +
        "hot\\s*romance|" +
        "erotic\\s*romance|" +
        "adult\\s*romance|" +
        "chikooflix|" +
        "boon|" +
        "neonx|" +
        "uncensored\\s*(?:adult|video|episodes?)|" +
        "desi\\s*bhabhi|" +
        "bhabhi|" +
        "aunty|" +
        "sexy?\\s*(?:video|clip|scene|movie)?|" +
        "hot\\s*scenes?|" +
        "bold\\s*scenes?|" +
        "unrated\\s*(?:version|edition|scenes?)|" +
        "leaked\\s*(?:video|mms)|" +
        "mms|" +
        "webcam|" +
        "nude|" +
        "naked|" +
        "strip\\s*(?:club|show|tease)?|" +
        "escort|" +
        "call\\s*girl|" +
        "gupchup|" +
        "hunters|" +
        "cinemadaddi|" +
        "mangoflix|" +
        "besharams" +
        ")\\b"
    )

    private val BLOCKED_SECTIONS = Regex("(?i)\\b(18\\+|adult|erotica?|hot\\s*movies|hot\\s*web|hot\\s*romance|erotic\\s*romance|uncensored)\\b")

    fun isAdultOrBlockedTitle(title: String): Boolean = ADULT_PATTERN.containsMatchIn(title)

    /**
     * Checks if an item is a legitimate film or TV show.
     * CNCVerse providers (Netflix, Prime, Hotstar, Disney, Marvel) are already 100% verified and pass immediately.
     * Unmonitored scrapers (MovieBox, MovieBoxIN) are strictly filtered.
     */
    fun isLegit(item: SearchResponse, providerName: String): Boolean {
        // CNCVerse providers only carry verified OTT content
        if (isCncVerseProvider(providerName)) {
            return true
        }
        // Strictly require valid poster image (scrapers often have missing/broken covers)
        if (item.posterUrl.isNullOrBlank()) {
            return false
        }

        // Strictly require valid Movie or TV series category
        val validTypes = setOf(
            TvType.Movie,
            TvType.TvSeries,
            TvType.AnimeMovie,
            TvType.Cartoon,
            TvType.Anime,
            TvType.AsianDrama,
            TvType.Documentary
        )
        if (item.type != null && !validTypes.contains(item.type)) {
            return false
        }

        val name = item.name
        val url = item.url
        val poster = item.posterUrl ?: ""

        if (ADULT_PATTERN.containsMatchIn(name)) return false
        if (ADULT_PATTERN.containsMatchIn(url) || ADULT_PATTERN.containsMatchIn(poster)) return false

        return true
    }
    /**
     * Validates full media details from MovieBox / MovieBoxIN.
     */
    fun isLegitLoadResponse(resp: com.lagradost.cloudstream3.LoadResponse, providerName: String): Boolean {
        if (isCncVerseProvider(providerName)) return true

        // Check title
        if (ADULT_PATTERN.containsMatchIn(resp.name)) return false

        // Check tags (e.g. "Hot Romance", "18+", "Erotica")
        val tags = resp.tags.orEmpty()
        if (tags.any { ADULT_PATTERN.containsMatchIn(it) || BLOCKED_SECTIONS.containsMatchIn(it) }) {
            return false
        }

        // Check plot summary
        val plot = resp.plot.orEmpty()
        if (ADULT_PATTERN.containsMatchIn(plot)) return false

        return true
    }

    /**
     * High-value, rich categories for MovieBox to avoid querying 39 redundant categories.
     * Prevents network exhaustion and strips out empty/duplicative country dub categories.
     */
    private val MOVIEBOX_CURATED_CATEGORIES = listOf(
        "Trending",
        "Bollywood",
        "South Indian",
        "Hollywood",
        "Top Series This Week",
        "Indian (Movies)",
        "Action (Movies)",
        "Korean Drama",
        "Comedy (Movies)",
        "Indian (Series)",
        "Romance (Movies)",
        "Anime",
        "USA (Movies)",
        "Crime (Series)"
    )

    /**
     * Curates category pages before fetching to prevent querying 39 redundant categories.
     * Reduces network load, prevents timeouts, and focuses on high-value rails.
     */
    fun curateCategories(pages: List<com.lagradost.cloudstream3.MainPageData>, providerName: String): List<com.lagradost.cloudstream3.MainPageData> {
        if (!providerName.contains("MovieBox", ignoreCase = true) || pages.size <= 10) {
            return pages
        }

        val curated = mutableListOf<com.lagradost.cloudstream3.MainPageData>()
        for (targetName in MOVIEBOX_CURATED_CATEGORIES) {
            val match = pages.firstOrNull { it.name.equals(targetName, ignoreCase = true) }
            if (match != null && !curated.any { it.name.equals(match.name, ignoreCase = true) }) {
                curated.add(match)
            }
        }
        return if (curated.isNotEmpty()) curated else pages.take(8)
    }

    /**
     * Formats raw scraper section strings into clean, user-friendly OTT rail titles.
     */
    fun formatSectionTitle(rawName: String): String {
        val trimmed = rawName.trim()
        return when {
            trimmed.equals("Indian (Movies)", ignoreCase = true) -> "Indian Movies"
            trimmed.equals("Indian (Series)", ignoreCase = true) -> "Indian Series"
            trimmed.equals("Action (Movies)", ignoreCase = true) -> "Action Movies"
            trimmed.equals("Comedy (Movies)", ignoreCase = true) -> "Comedy Movies"
            trimmed.equals("Romance (Movies)", ignoreCase = true) -> "Romance Movies"
            trimmed.equals("USA (Movies)", ignoreCase = true) -> "Hollywood (Hindi Dub)"
            trimmed.equals("USA (Series)", ignoreCase = true) -> "Hollywood Series"
            trimmed.equals("Crime (Series)", ignoreCase = true) -> "Crime & Thriller Series"
            trimmed.equals("Comedy (Series)", ignoreCase = true) -> "Comedy Series"
            trimmed.equals("Romance (Series)", ignoreCase = true) -> "Romantic Series"
            trimmed.equals("South Korean (Movies)", ignoreCase = true) -> "Korean Movies"
            trimmed.equals("South Korean (Series)", ignoreCase = true) -> "Korean Drama"
            trimmed.equals("Japan (Movies)", ignoreCase = true) -> "Japanese Cinema"
            trimmed.equals("banner", ignoreCase = true) -> "Featured Hits"
            else -> trimmed
        }
    }

    /**
     * Deduplicates items across sections and enforces minimum items per section.
     * Prevents repetitive titles appearing in multiple rails, and removes thin 1-2 item rails.
     */
    fun deduplicateAndPruneSections(
        sections: List<HomePageList>,
        providerName: String,
        minItemsPerSection: Int = 4
    ): List<HomePageList> {
        val seenTitles = mutableSetOf<String>()
        val seenSectionNames = mutableSetOf<String>()
        val result = mutableListOf<HomePageList>()

        for (sec in sections) {
            val cleanSecName = formatSectionTitle(sec.name)
            if (cleanSecName.isBlank()) continue
            if (!seenSectionNames.add(cleanSecName.lowercase())) continue

            val uniqueItems = mutableListOf<SearchResponse>()
            for (item in sec.list) {
                val normalized = ImdbVerifier.cleanTitleForCheck(item.name).lowercase()
                val checkKey = if (normalized.isNotBlank()) normalized else item.name.trim().lowercase()

                if (seenTitles.add(checkKey)) {
                    uniqueItems.add(item)
                }
            }

            // Strictly require at least minItemsPerSection items so rails are full and polished
            if (uniqueItems.size >= minItemsPerSection) {
                result.add(HomePageList(cleanSecName, uniqueItems, sec.isHorizontalImages))
            }
        }

        return result
    }

    /**
     * Strips adult/noise tags from the tags chip rail on Details screen.
     */
    fun filterTags(tags: List<String>?, providerName: String): List<String> {
        if (tags.isNullOrEmpty()) return emptyList()
        if (isCncVerseProvider(providerName)) return tags
        return tags.filter { !ADULT_PATTERN.containsMatchIn(it) && !BLOCKED_SECTIONS.containsMatchIn(it) }
    }

    /**
     * Checks if a catalog rail / section name is legitimate.
     */
    fun isLegitSection(sectionName: String, providerName: String): Boolean {
        if (!providerName.contains("MovieBox", ignoreCase = true)) {
            return true
        }
        return !BLOCKED_SECTIONS.containsMatchIn(sectionName)
    }

    /**
     * Filters home catalog sections for MovieBox / MovieBoxIN.
     */
    fun filterSections(sections: List<HomePageList>, providerName: String): List<HomePageList> {
        if (!providerName.contains("MovieBox", ignoreCase = true)) {
            return sections
        }

        return sections.mapNotNull { section ->
            if (!isLegitSection(section.name, providerName)) return@mapNotNull null
            val cleanList = section.list.filter { isLegit(it, providerName) }
            if (cleanList.isNotEmpty()) {
                HomePageList(section.name, cleanList, section.isHorizontalImages)
            } else {
                null
            }
        }
    }

    private fun isCncVerseProvider(providerName: String): Boolean {
        return providerName.contains("Netflix", ignoreCase = true) ||
                providerName.contains("Prime", ignoreCase = true) ||
                providerName.contains("Hotstar", ignoreCase = true) ||
                providerName.contains("Disney", ignoreCase = true) ||
                providerName.contains("Marvel", ignoreCase = true) ||
                providerName.contains("Star Wars", ignoreCase = true) ||
                providerName.contains("Pixar", ignoreCase = true) ||
                providerName.contains("4K HDHUB", ignoreCase = true) ||
                providerName.contains("FourKHDHub", ignoreCase = true)
    }
}
