package com.v1b3.hrsl.core.filter

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SearchResponse

object ContentFilter {
    // Comprehensive regex matching adult stars, platforms, B-grade erotica & scraper tags
    private val ADULT_PATTERN = Regex(
        "(?i)\\b(" +
            "18\\s*\\+|18\\s*plus|xxx|porn\\w*|erotic\\w*|erotica|jav|hentai|nsfw|" +
            "ullu|kooku|primeplay|rabbit\\s*movies|fliz|hot\\s*shots|hot\\s*web\\s*series|hot\\s*web|" +
            "hot\\s*romance|erotic\\s*romance|adult\\s*romance|chikooflix|desipapa|boon|neonx|" +
            "uncensored\\s*(?:adult|video|episodes?|clip|movie|scenes?)|uncensored|" +
            "desi\\s*bhabhi|bhabhi|aunty|savita\\s*bhabhi|" +
            "mia\\s*khalifa|sunny\\s*leone|dani\\s*daniels|eva\\s*elfie|kendra\\s*lust|" +
            "riley\\s*reid|angela\\s*white|lana\\s*rhoades|brandi\\s*love|bangbros|brazzers|" +
            "(?:sex|sexy)\\s*(?:video|clip|scene|movie)?|" +
            "hot\\s*scenes?|bold\\s*scenes?|unrated\\s*(?:version|edition|scenes?)|" +
            "leaked\\s*(?:video|mms)|mms|webcam|nude\\s*(?:video|clip|scene|photo|pic)?|naked|" +
            "strip\\s*(?:tease|show|club)|escort|call\\s*girl|" +
            "gupchup|hunters|cinemadaddi|mangoflix|besharams|redprime|moodfresh|hitprime|" +
            "look\\s*movies\\s*hot|jalshamoviez\\s*adult|goldmines\\s*hot|bindasstimes|fescut" +
            ")\\b"
    )

    private val BLOCKED_SECTIONS = Regex(
        "(?i)\\b(" +
            "erotica?|hot\\s*movies|hot\\s*web|hot\\s*romance|erotic\\s*romance|adult\\s*romance|" +
            "18\\s*\\+|18\\s*plus|uncensored|bold|ullu|kooku|primeplay" +
            ")\\b"
    )

    fun isAdultOrBlockedTitle(title: String): Boolean = ADULT_PATTERN.containsMatchIn(title)

    fun isScraperProvider(providerName: String): Boolean {
        val lower = providerName.lowercase().trim()
        return lower.contains("aura") ||
            lower.contains("onyx") ||
            lower.contains("4k hdhub") ||
            lower.contains("fourkhdhub")
    }
    /**
     * Checks if an item is a legitimate film or TV show.
     * CNCVerse providers (Netflix, Prime, Hotstar, Disney, Marvel) are already 100% verified and pass immediately.
     * Unmonitored scrapers (Aura Cinema) are filtered for adult/erotica content and missing posters.
     */
    fun isLegit(item: SearchResponse, providerName: String): Boolean {
        // CNCVerse providers only carry verified OTT content
        if (isCncVerseProvider(providerName)) {
            return true
        }
        // Require valid poster image (scrapers often have missing/broken covers)
        if (item.posterUrl.isNullOrBlank()) {
            return false
        }

        val name = item.name
        val url = item.url
        val poster = item.posterUrl ?: ""

        if (isAdultOrBlockedTitle(name)) return false
        if (ADULT_PATTERN.containsMatchIn(url) || ADULT_PATTERN.containsMatchIn(poster)) return false

        return true
    }

    /**
     * Validates full media details from Aura Cinema.
     * Ensures actual adult platforms and explicit erotica tags are blocked,
     * while mainstream movies with standard certificate ratings (18+, Adult) or
     * regular synopsis plots are never falsely blocked.
     */
    fun isLegitLoadResponse(resp: com.lagradost.cloudstream3.LoadResponse, providerName: String): Boolean {
        if (!isScraperProvider(providerName)) return true

        // Check title against adult pattern
        if (isAdultOrBlockedTitle(resp.name)) return false

        // Check tags for explicit adult/erotica scraper tags
        val tags = resp.tags.orEmpty()
        val tagCombo = tags.joinToString(" ").lowercase()
        val explicitAdultTags = Regex("(?i)\\b(erotica|erotic|adult|softcore|porn|xxx|nsfw|hentai|jav|ullu|kooku|primeplay|fliz|hot\\s*web|hot\\s*shots|uncensored|bangbros|brazzers)\\b")
        if (tags.any { explicitAdultTags.containsMatchIn(it) }) {
            return false
        }
        // Provider tag combination check: e.g. "Hot" + "Romance"
        if (tagCombo.contains("hot") && tagCombo.contains("romance")) {
            return false
        }

        // Check synopsis / plot text
        val plot = resp.plot.orEmpty()
        if (plot.isNotBlank()) {
            if (ADULT_PATTERN.containsMatchIn(plot)) return false
            if (plot.contains("bangbros", ignoreCase = true) || plot.contains("brazzers", ignoreCase = true)) return false
        }

        return true
    }

    /**
     * High-value, rich categories for Aura Cinema to avoid querying 39 redundant categories.
     * Prevents network exhaustion and strips out empty/duplicative country dub categories.
     */
    private val AURACINEMA_CURATED_CATEGORIES = listOf(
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
        if (!providerName.contains("Aura", ignoreCase = true)) {
            return pages
        }

        // Filter out adult / blocked sections
        val cleanPages = pages.filter { isLegitSection(it.name, providerName) }
        if (cleanPages.size <= 12) {
            return cleanPages
        }

        val curated = mutableListOf<com.lagradost.cloudstream3.MainPageData>()
        for (targetName in AURACINEMA_CURATED_CATEGORIES) {
            val match = cleanPages.firstOrNull { it.name.equals(targetName, ignoreCase = true) || it.name.contains(targetName, ignoreCase = true) }
            if (match != null && !curated.any { it.name.equals(match.name, ignoreCase = true) }) {
                curated.add(match)
            }
        }
        for (p in cleanPages) {
            if (curated.size >= 12) break
            if (!curated.any { it.name.equals(p.name, ignoreCase = true) }) {
                curated.add(p)
            }
        }
        return if (curated.isNotEmpty()) curated else cleanPages.take(10)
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
        minItemsPerSection: Int = 2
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
        if (!isScraperProvider(providerName)) return true
        return !BLOCKED_SECTIONS.containsMatchIn(sectionName)
    }

    /**
     * Filters home catalog sections for scraper providers (Aura Cinema and Onyx 4K).
     */
    fun filterSections(sections: List<HomePageList>, providerName: String): List<HomePageList> {
        if (!isScraperProvider(providerName)) return sections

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
        return com.v1b3.hrsl.core.providers.ProviderRegistry.isOttBypassFilter(providerName)
    }
}
