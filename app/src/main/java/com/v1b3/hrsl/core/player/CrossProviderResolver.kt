package com.v1b3.hrsl.core.player

import android.util.Log
import androidx.compose.ui.graphics.Color
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.v1b3.hrsl.core.model.StreamItem
import com.v1b3.hrsl.core.plugins.PluginLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import com.lagradost.cloudstream3.LoadResponse
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class DiscoveredProvider(
    val providerName: String,
    val displayName: String,
    val brandColor: Color,
    val detailsUrl: String,
    val movieData: String? = null,
    val episodes: List<Episode> = emptyList(),
    val isMovie: Boolean = true,
    val serverBadge: String = "AVAILABLE",
    val loadResponse: LoadResponse? = null
) {
    fun hasEpisode(season: Int, episode: Int): Boolean {
        if (isMovie) return true
        val s = if (season <= 0) 1 else season
        val e = if (episode <= 0) 1 else episode
        return episodes.any { ep ->
            val matchesSeason = if (s > 1) {
                ep.season == s
            } else {
                ep.season == 1 || ep.season == null || ep.season == 0
            }
            matchesSeason && ep.episode == e
        }
    }

    fun getEpisodeData(season: Int, episode: Int): String? {
        if (isMovie) return movieData ?: detailsUrl
        val s = if (season <= 0) 1 else season
        val e = if (episode <= 0) 1 else episode
        val match = episodes.firstOrNull { ep ->
            val matchesSeason = if (s > 1) {
                ep.season == s
            } else {
                ep.season == 1 || ep.season == null || ep.season == 0
            }
            matchesSeason && ep.episode == e
        }
        return match?.data ?: episodes.firstOrNull()?.data
    }
}

data class ProviderStreamsGroup(
    val providerName: String,
    val displayName: String,
    val brandColor: Color,
    val streams: List<StreamItem> = emptyList(),
    val isAvailable: Boolean = false,
    val isLoading: Boolean = false,
    val mediaData: String? = null,
    val error: String? = null
)

object CrossProviderResolver {
    private const val TAG = "CrossProviderResolver"

    private val discoveryCache = java.util.concurrent.ConcurrentHashMap<String, List<DiscoveredProvider>>()
    private val detailsCache = java.util.concurrent.ConcurrentHashMap<String, LoadResponse>()

    fun getCachedDiscovery(title: String, isMovie: Boolean = false): List<DiscoveredProvider>? {
        val clean = cleanTitleForSearch(title).lowercase()
        if (clean.isBlank()) return null
        return discoveryCache["$clean:$isMovie"] ?: discoveryCache[clean]
    }

    fun cacheDiscovery(title: String, isMovie: Boolean = false, list: List<DiscoveredProvider>) {
        val clean = cleanTitleForSearch(title).lowercase()
        if (clean.isBlank()) return
        discoveryCache["$clean:$isMovie"] = list
        discoveryCache[clean] = list
        list.forEach { dp ->
            dp.loadResponse?.let { lr ->
                detailsCache[dp.providerName.lowercase()] = lr
                if (dp.detailsUrl.isNotBlank()) {
                    detailsCache["${dp.providerName.lowercase()}:${dp.detailsUrl}"] = lr
                }
            }
        }
    }

    fun getCachedLoadResponse(providerName: String, url: String = ""): LoadResponse? {
        val p = providerName.lowercase().trim()
        if (url.isNotBlank()) {
            detailsCache["$p:$url"]?.let { return it }
        }
        return detailsCache[p]
    }

    fun cacheLoadResponse(providerName: String, url: String = "", response: LoadResponse) {
        val p = providerName.lowercase().trim()
        detailsCache[p] = response
        if (url.isNotBlank()) {
            detailsCache["$p:$url"] = response
        }
    }

    fun isProviderMatch(nameA: String?, nameB: String?): Boolean {
        if (nameA.isNullOrBlank() || nameB.isNullOrBlank()) return false
        if (nameA.equals(nameB, ignoreCase = true)) return true
        val a = nameA.lowercase().trim()
        val b = nameB.lowercase().trim()
        if (a == b) return true
        if (a.contains("4k") && b.contains("4k")) return true
        if (a.contains("movieboxin") && b.contains("movieboxin")) return true
        if ((a == "moviebox" || a.startsWith("moviebox ")) && (b == "moviebox" || b.startsWith("moviebox "))) return true

        val cncKeywords = listOf("netflix", "prime", "hotstar", "disney", "marvel", "star wars", "pixar", "cncverse")
        val aIsCnc = cncKeywords.any { a.contains(it) }
        val bIsCnc = cncKeywords.any { b.contains(it) }
        if (aIsCnc && bIsCnc) {
            val specificKeywords = listOf("netflix", "prime", "hotstar", "disney", "marvel", "star wars", "pixar")
            val aSub = specificKeywords.firstOrNull { a.contains(it) }
            val bSub = specificKeywords.firstOrNull { b.contains(it) }
            if (aSub != null && bSub != null) {
                return aSub == bSub
            }
            return true
        }
        return false
    }

    fun findDiscoveredProvider(title: String, targetProvider: String, isMovie: Boolean = false): DiscoveredProvider? {
        if (title.isBlank() || targetProvider.isBlank()) return null
        val list = getCachedDiscovery(title, isMovie)
            ?: getCachedDiscovery(title, !isMovie)
            ?: emptyList()
        return list.firstOrNull { isProviderMatch(it.providerName, targetProvider) }
    }

    fun getBrandColor(name: String): Color {
        val n = name.lowercase()
        return when {
            n.contains("4k") || n.contains("hub") -> Color(0xFF00E5FF)
            n.contains("netflix") -> Color(0xFFE50914)
            n.contains("prime") -> Color(0xFF00A8E1)
            n.contains("hotstar") -> Color(0xFF133675)
            n.contains("disney") -> Color(0xFF113CCF)
            n.contains("movieboxin") || n.contains("moviebox in") -> Color(0xFFFF6D00)
            n.contains("moviebox") -> Color(0xFFFFB300)
            else -> Color(0xFF9E9E9E)
        }
    }

    fun getDisplayName(name: String): String {
        val n = name.lowercase()
        return when {
            n.contains("4k") -> "4K HDHUB"
            n.contains("netflix") -> "Netflix (CNCVerse)"
            n.contains("prime") -> "Prime Video (CNCVerse)"
            n.contains("hotstar") -> "Hotstar (CNCVerse)"
            n.contains("disney") -> "Disney+ (CNCVerse)"
            n.contains("movieboxin") || n.contains("moviebox in") -> "MovieBox IN"
            n.contains("moviebox") -> "MovieBox"
            else -> name
        }
    }

    fun getServerQualityBadge(name: String, candidateTitle: String = ""): String {
        val n = name.lowercase()
        val raw = candidateTitle.lowercase()
        val hasHindi = raw.contains("hindi") || raw.contains("dual") || raw.contains("multi")

        return when {
            n.contains("4k") || n.contains("hub") -> "4K HDR · 1080p Fast CDN"
            n.contains("netflix") -> if (hasHindi) "1080p · Netflix (Hindi/Eng)" else "1080p Web-DL · Netflix"
            n.contains("prime") -> if (hasHindi) "1080p · Prime (Hindi/Eng)" else "1080p Web-DL · Prime Video"
            n.contains("hotstar") -> if (hasHindi) "1080p · Hotstar (Hindi/Eng)" else "1080p Web-DL · Hotstar"
            n.contains("disney") -> "1080p Web-DL · Disney+"
            n.contains("movieboxin") || n.contains("moviebox in") -> if (hasHindi) "Hindi Audio · Fast CDN" else "Multi-Audio · Fast CDN"
            n.contains("moviebox") -> if (hasHindi) "Hindi Audio · Multi-Quality" else "Multi-Quality · Fast CDN"
            else -> "Available Server"
        }
    }

    fun cleanTitleForSearch(raw: String): String {
        return raw
            .substringBefore(" - ")
            .substringBefore(" – ")
            .substringBefore(" : ")
            .substringBefore(" | ")
            .replace(Regex("(?i)\\[.*?\\]|\\(.*?\\)"), " ")
            .replace(Regex("(?i)\\b(s\\d+\\s*-\\s*s\\d+|s\\d+e\\d+|s\\d+|season\\s*\\d+(?:\\s*-\\s*\\d+)?|episode\\s*\\d+|ep\\s*\\d+|ep\\.\\d+).*"), " ")
            .replace(Regex("(?i)\\b(hindi|english|tamil|telugu|korean|japanese|dual\\s*audio|multi\\s*audio|dubbed|subbed|complete)\\b"), " ")
            .replace(Regex("[^a-zA-Z0-9\\s]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    fun isTitleMatch(query: String, candidate: String): Boolean {
        val q = cleanTitleForSearch(query).lowercase()
        val c = cleanTitleForSearch(candidate).lowercase()
        if (q.isBlank() || c.isBlank()) return false
        if (q == c) return true

        // Reject podcasts, trailers, teasers unless query explicitly asked
        val cRawLower = candidate.lowercase()
        val qRawLower = query.lowercase()
        val bonusTags = listOf("podcast", "trailer", "teaser", "recap", "backstage", "extra")
        if (bonusTags.any { cRawLower.contains(it) } && !bonusTags.any { qRawLower.contains(it) }) {
            return false
        }

        // Check digit sets to avoid sequel mismatches (e.g. Deadpool vs Deadpool 2)
        val qDigits = q.filter { it.isDigit() }
        val cDigits = c.filter { it.isDigit() }
        if (qDigits != cDigits) return false

        val qWords = q.split(" ").filter { it.isNotBlank() }
        val cWords = c.split(" ").filter { it.isNotBlank() }
        val qWordSet = qWords.toSet()
        val cWordSet = cWords.toSet()

        // Single-word queries (e.g. "Reacher", "Lanterns") must match an exact whole token
        if (qWords.size == 1) {
            val singleWord = qWords.first()
            if (cWords.size == 1 && cWords.first() == singleWord) return true
            val nonFiller = cWords.filter { it !in setOf("the", "a", "an", "season", "series", "hindi", "dubbed", "part", "complete") }
            if (nonFiller.size == 1 && nonFiller.first() == singleWord) return true
            return false
        }

        // Exact phrase boundary containment
        val boundedRegex = Regex("(?i)(^|\\s)${Regex.escape(q)}(\\s|$)")
        if (boundedRegex.containsMatchIn(c)) return true

        // Word set overlap: at least 70% of significant words
        val sigQ = qWords.filter { it.length > 2 }.toSet()
        val sigC = cWords.filter { it.length > 2 }.toSet()
        if (sigQ.isNotEmpty() && sigC.isNotEmpty()) {
            val intersection = sigQ.intersect(sigC)
            val overlapRatio = intersection.size.toFloat() / sigQ.size.toFloat()
            if (overlapRatio >= 0.70f) return true
        }

        return false
    }

    /**
     * Finds candidate providers to search, querying 4K HDHUB, CNCVerse sub-providers (Hotstar, Prime, Netflix, Disney), and MovieBox.
     */
    fun getCandidateProviders(currentProvider: String): List<MainAPI> {
        val loaded = (PluginLoader.loadedProviders.toList() + APIHolder.allProviders).distinctBy { it.name }
        val curr = currentProvider.lowercase()

        val candidates = mutableListOf<MainAPI>()

        // 1. 4K HDHUB
        if (!curr.contains("4k") && !curr.contains("hub")) {
            loaded.firstOrNull { it.name.contains("4K", ignoreCase = true) || it.name.contains("HDHub", ignoreCase = true) }?.let { candidates.add(it) }
        }

        // 2. CNCVerse sub-providers: Hotstar, Netflix, Prime Video, Disney+
        val cncNames = listOf("Hotstar", "Netflix", "Prime Video", "Disney")
        for (cncName in cncNames) {
            if (!curr.contains(cncName.lowercase())) {
                loaded.firstOrNull { it.name.contains(cncName, ignoreCase = true) }?.let { candidates.add(it) }
            }
        }

        // 3. MovieBox
        if (curr != "moviebox") {
            loaded.firstOrNull { it.name.equals("MovieBox", ignoreCase = true) }?.let { candidates.add(it) }
        }

        // 4. MovieBoxIN
        if (!curr.contains("movieboxin") && !curr.contains("moviebox in")) {
            loaded.firstOrNull { it.name.equals("MovieBoxIN", ignoreCase = true) }?.let { candidates.add(it) }
        }

        return candidates.distinctBy { it.name }
    }

    /**
     * Checks availability of the given title across candidate providers.
     * Returns a list of verified DiscoveredProvider items containing detailsUrl, movieData, and episode lists.
     * Runs lightweight search + load metadata without heavy stream scraping.
     */
    suspend fun discoverAlternativeProviders(
        title: String,
        currentProvider: String,
        isMovie: Boolean = false
    ): List<DiscoveredProvider> = withContext(Dispatchers.IO) {
        val cleanQuery = cleanTitleForSearch(title)
        if (cleanQuery.isBlank()) return@withContext emptyList()

        getCachedDiscovery(cleanQuery, isMovie)?.let { cached ->
            Log.i(TAG, "Returning cached alternative providers for '$cleanQuery': ${cached.map { it.providerName }}")
            return@withContext cached
        }

        val candidates = getCandidateProviders(currentProvider)
        if (candidates.isEmpty()) return@withContext emptyList()

        Log.i(TAG, "Discovering alternative providers for '$cleanQuery' across ${candidates.map { it.name }}")

        val results = coroutineScope {
            candidates.map { provider ->
                async {
                    checkAndResolveProvider(provider, cleanQuery, isMovie)
                }
            }
        }.mapNotNull { it.await() }

        cacheDiscovery(cleanQuery, isMovie, results)
        Log.i(TAG, "Discovery complete for '$cleanQuery'. Available alternative providers: ${results.map { it.providerName }}")
        results
    }

    private suspend fun checkAndResolveProvider(
        provider: MainAPI,
        cleanQuery: String,
        isMovie: Boolean
    ): DiscoveredProvider? {
        try {
            // 1. Search provider for query with 3.5s timeout
            val searchResults = withTimeoutOrNull(3500L) {
                try {
                    provider.search(cleanQuery)
                } catch (e: Throwable) {
                    Log.d(TAG, "${provider.name}: Search caught expected exception: ${e.message}")
                    emptyList()
                }
            } ?: emptyList()

            if (searchResults.isEmpty()) {
                Log.d(TAG, "${provider.name}: No search results for '$cleanQuery'")
                return null
            }

            // 2. Match search result
            val matchedResult = searchResults.firstOrNull { res ->
                isTitleMatch(cleanQuery, res.name)
            } ?: return null

            Log.i(TAG, "${provider.name}: Matched '${matchedResult.name}' for query '$cleanQuery' -> ${matchedResult.url}")

            // 3. Load media details with 7.5s timeout
            val loadResp = withTimeoutOrNull(7500L) {
                try {
                    provider.load(matchedResult.url)
                } catch (e: Throwable) {
                    Log.w(TAG, "${provider.name}: Error in load(): ${e.message}")
                    null
                }
            } ?: return null

            if (!com.v1b3.hrsl.core.filter.ContentFilter.isLegitLoadResponse(loadResp, provider.name)) {
                Log.d(TAG, "${provider.name}: Rejected by ContentFilter for '${matchedResult.name}'")
                return null
            }

            val rawEpisodes = if (loadResp is TvSeriesLoadResponse) loadResp.episodes else emptyList()

            val isCandidateMovie = when {
                loadResp is MovieLoadResponse -> true
                loadResp is TvSeriesLoadResponse -> false
                loadResp.type == com.lagradost.cloudstream3.TvType.Movie -> true
                loadResp.type == com.lagradost.cloudstream3.TvType.TvSeries -> false
                matchedResult.type == com.lagradost.cloudstream3.TvType.Movie -> true
                matchedResult.type == com.lagradost.cloudstream3.TvType.TvSeries -> false
                else -> isMovie
            }

            // Media type verification: don't match movie when TV series is requested (and vice versa)
            if (!isMovie && isCandidateMovie) {
                Log.d(TAG, "${provider.name}: Skipping movie '${matchedResult.name}' because target is TV series")
                return null
            }
            if (isMovie && !isCandidateMovie && rawEpisodes.size > 2) {
                Log.d(TAG, "${provider.name}: Skipping TV series '${matchedResult.name}' because target is movie")
                return null
            }

            // For TV series, require at least 1 playable episode
            if (!isMovie && rawEpisodes.isEmpty()) {
                Log.d(TAG, "${provider.name}: TV series '${matchedResult.name}' has no episodes")
                return null
            }

            val candidateMovieData = when (loadResp) {
                is MovieLoadResponse -> loadResp.dataUrl
                is TvSeriesLoadResponse -> loadResp.episodes.firstOrNull()?.data ?: loadResp.url
                else -> matchedResult.url
            }

            return DiscoveredProvider(
                providerName = provider.name,
                displayName = getDisplayName(provider.name),
                brandColor = getBrandColor(provider.name),
                detailsUrl = matchedResult.url,
                movieData = candidateMovieData,
                episodes = rawEpisodes,
                isMovie = isCandidateMovie,
                serverBadge = getServerQualityBadge(provider.name, matchedResult.name),
                loadResponse = loadResp
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Error checking availability for ${provider.name}: ${e.message}")
        }
        return null
    }

    /**
     * Resolves playable streams for an alternative discovered provider with automated Google CDN header sanitization.
     */
    suspend fun resolveStreamsForDiscoveredProvider(
        discovered: DiscoveredProvider,
        title: String,
        season: Int = 0,
        episode: Int = 0
    ): List<StreamItem> = withContext(Dispatchers.IO) {
        val targetData = discovered.getEpisodeData(season, episode) ?: return@withContext emptyList()
        val provider = PluginLoader.getProvider(discovered.providerName) ?: return@withContext emptyList()

        // 1. Fast path: Check Cloudflare KV Edge cache
        val cached = com.v1b3.hrsl.core.cache.EdgeCacheClient.resolveFromEdge(
            discovered.providerName,
            targetData,
            season,
            episode
        )
        if (!cached.isNullOrEmpty()) {
            return@withContext cached
        }

        // 2. Fallback: Query provider loadLinks
        val resolved = mutableListOf<StreamItem>()
        val sanitizedData = try {
            if (targetData.startsWith("{") && !targetData.contains("\"title\"")) {
                val root = org.json.JSONObject(targetData)
                root.put("title", title)
                root.toString()
            } else {
                targetData
            }
        } catch (_: Throwable) {
            targetData
        }

        try {
            withTimeoutOrNull(12000L) {
                provider.loadLinks(
                    data = sanitizedData,
                    isCasting = false,
                    subtitleCallback = {}
                ) { link ->
                    if (link.url.isNotBlank()) {
                        val isGoogle = link.url.contains("googleusercontent", ignoreCase = true) ||
                                       link.url.contains("drive.google.com", ignoreCase = true)
                        val mergedHeaders = link.headers.toMutableMap()
                        if (!isGoogle && link.referer.isNotBlank()) {
                            mergedHeaders["Referer"] = link.referer
                            mergedHeaders["referer"] = link.referer
                        }
                        if (isGoogle) {
                            mergedHeaders.remove("Referer")
                            mergedHeaders.remove("referer")
                            mergedHeaders.remove("Cookie")
                            mergedHeaders.remove("cookie")
                            mergedHeaders["Accept-Encoding"] = "identity"
                        }
                        if (!mergedHeaders.containsKey("User-Agent") && !mergedHeaders.containsKey("user-agent")) {
                            mergedHeaders["User-Agent"] = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                        }
                        val stream = StreamItem(
                            name = link.name,
                            url = link.url,
                            quality = link.quality.toString(),
                            format = link.type.name,
                            headers = mergedHeaders,
                            provider = discovered.providerName
                        )
                        if (resolved.none { it.url == stream.url }) {
                            resolved.add(stream)
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Error resolving streams for ${discovered.providerName}: ${e.message}")
        }

        prioritizeStreamList(resolved)
    }

    fun prioritizeStreamList(list: List<StreamItem>): List<StreamItem> {
        return list.sortedWith(
            compareByDescending<StreamItem> { item ->
                val q = item.quality?.filter { it.isDigit() }?.toIntOrNull()
                    ?: Regex("(\\d{3,4})p?").find(item.name ?: "")?.groupValues?.get(1)?.toIntOrNull()
                    ?: 0
                val is4k = (item.name ?: "").contains("4k", ignoreCase = true) || q > 1080
                when {
                    q == 1080 && !is4k -> 1000 // 1080p is always standard top choice
                    q == 720 -> 900           // 720p next
                    q in 480..719 -> 800      // 540p/480p next
                    is4k -> 750               // 4K (manual option for high-end devices)
                    else -> 600
                }
            }.thenByDescending { item ->
                when {
                    item.url.contains("cloudflarestorage.com", ignoreCase = true) -> 100
                    item.url.contains(".m3u8", ignoreCase = true) -> 90
                    item.url.contains("googleusercontent", ignoreCase = true) -> 88
                    item.url.contains("hakunaymatata.com", ignoreCase = true) -> 85
                    item.url.contains(".mpd", ignoreCase = true) -> 82
                    item.url.contains("fast", ignoreCase = true) -> 80
                    item.url.contains("fsl", ignoreCase = true) -> 78
                    item.url.contains("hubcloud", ignoreCase = true) -> 75
                    item.url.contains("workers.dev", ignoreCase = true) -> 70
                    item.url.contains("googleusercontent", ignoreCase = true) -> 45
                    item.url.contains("pixeldrain", ignoreCase = true) -> 20
                    else -> 50
                }
            }
        )
    }
}
