package com.v1b3.hrsl.core.search

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

@Serializable
data class TmdbSearchResult(
    @SerialName("results") val results: List<TmdbSearchItem>? = null
)

@Serializable
data class TmdbSearchItem(
    @SerialName("media_type") val mediaType: String? = null,
    @SerialName("title") val title: String? = null,
    @SerialName("name") val name: String? = null
)

object SearchSuggestionApi {
    private const val TAG = "SearchSuggestionApi"
    private const val TMDB_API_URL = "https://api.themoviedb.org/3/search/multi"
    private const val TMDB_API_KEY = "e6333b32409e02a4a6eba6fb7ff866bb"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun getSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()

        try {
            val url = "$TMDB_API_URL?api_key=$TMDB_API_KEY&query=${java.net.URLEncoder.encode(trimmed, "UTF-8")}&language=en-US"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "HRSL-Next/1.0")
                .build()

            val resp = httpClient.newCall(req).execute()
            if (resp.isSuccessful) {
                val bodyStr = resp.body?.string() ?: return@withContext emptyList()
                val parsed = json.decodeFromString<TmdbSearchResult>(bodyStr)
                return@withContext parsed.results
                    ?.filter { it.mediaType == "movie" || it.mediaType == "tv" }
                    ?.mapNotNull { it.title ?: it.name }
                    ?.distinct()
                    ?.take(8)
                    ?: emptyList()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to fetch suggestions: ${e.message}")
        }
        emptyList()
    }
}
