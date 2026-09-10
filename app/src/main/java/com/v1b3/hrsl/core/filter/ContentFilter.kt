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
                providerName.contains("Pixar", ignoreCase = true)
    }
}
