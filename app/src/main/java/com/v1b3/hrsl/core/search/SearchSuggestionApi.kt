package com.v1b3.hrsl.core.search

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object SearchSuggestionApi {
    private const val TAG = "SearchSuggestionApi"
    private const val IMDB_SUGGESTION_URL = "https://v3.sg.media-imdb.com/suggestion/x"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    suspend fun getSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()

        try {
            val sanitized = trimmed.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
            if (sanitized.length < 2) return@withContext emptyList()

            val url = "$IMDB_SUGGESTION_URL/${URLEncoder.encode(sanitized, "UTF-8")}.json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Accept", "application/json")
                .build()

            val resp = httpClient.newCall(req).execute()
            if (resp.isSuccessful) {
            val bodyStr = resp.body.string()
                val root = JSONObject(bodyStr)
                val items = root.optJSONArray("d") ?: return@withContext emptyList()
                val list = mutableListOf<String>()
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val id = item.optString("id", "")
                    if (!id.startsWith("tt")) continue
                    val title = item.optString("l", "")
                    if (title.isNotBlank() && !list.contains(title)) {
                        list.add(title)
                    }
                    if (list.size >= 6) break
                }
                return@withContext list
            }
            emptyList()
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to fetch suggestions: ${e.message}")
            emptyList()
        }
    }
}
