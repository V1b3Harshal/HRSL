package com.v1b3.hrsl.core.providers

import android.util.Log
import com.v1b3.hrsl.core.cache.EdgeCacheClient
import com.v1b3.hrsl.core.model.Episode
import com.v1b3.hrsl.core.model.MediaDetails
import com.v1b3.hrsl.core.model.MediaItem
import com.v1b3.hrsl.core.model.MediaType
import com.v1b3.hrsl.core.model.Season
import com.v1b3.hrsl.core.model.StreamItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

object NetmirrorProvider {
    private const val TAG = "NetmirrorProvider"
    private const val BASE_URL = "https://net52.cc"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UD1A.231105.004) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    var activeSessionCookie: String = ""

    suspend fun getTrending(): List<MediaItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<MediaItem>()
        try {
            val req = Request.Builder()
                .url("$BASE_URL/home")
                .header("User-Agent", USER_AGENT)
                .header("Referer", BASE_URL)
                .apply {
                    if (activeSessionCookie.isNotBlank()) {
                        header("Cookie", activeSessionCookie)
                    }
                }
                .build()

            val resp = httpClient.newCall(req).execute()
            if (resp.isSuccessful) {
                val html = resp.body?.string() ?: return@withContext emptyList()
                val doc = Jsoup.parse(html)
                val cards = doc.select(".card, .poster, .item, .flm-item, a[href*='/view/']")

                for (card in cards) {
                    val href = card.attr("href")
                    val title = card.select(".title, h3, h4, .name").text().ifBlank { card.attr("title") }
                    val img = card.select("img").attr("src").ifBlank { card.select("img").attr("data-src") }
                    val id = href.substringAfterLast("/").substringBefore("?")

                    if (id.isNotBlank() && title.isNotBlank()) {
                        items.add(
                            MediaItem(
                                id = id,
                                title = title,
                                poster = if (img.startsWith("http")) img else "$BASE_URL$img",
                                type = if (href.contains("series") || href.contains("tv")) MediaType.TV else MediaType.MOVIE,
                                provider = "cncverse"
                            )
                        )
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Netmirror trending failed: ${e.message}")
        }
        items
    }

    suspend fun resolveStreams(
        id: String,
        season: Int = 0,
        episode: Int = 0
    ): List<StreamItem> = withContext(Dispatchers.IO) {
        // 1. Fast-Path: Check Cloudflare KV Edge Cache first
        val cached = EdgeCacheClient.resolveFromEdge("netflix", id, season, episode)
            ?: EdgeCacheClient.resolveFromEdge("cncverse", id, season, episode)

        if (!cached.isNullOrEmpty()) {
            return@withContext cached
        }

        // 2. Cache Miss: Resolve live
        val results = mutableListOf<StreamItem>()
        try {
            val playUrl = "$BASE_URL/playlist/$id.m3u8"
            val headers = mapOf(
                "Referer" to BASE_URL,
                "User-Agent" to USER_AGENT
            )

            // 3. Seed to Cloudflare KV Edge Cache
            EdgeCacheClient.seedToEdge(
                provider = "cncverse",
                id = id,
                season = season,
                episode = episode,
                streamUrl = playUrl,
                headers = headers
            )

            results.add(
                StreamItem(
                    url = playUrl,
                    quality = "1080",
                    format = "M3U8",
                    headers = headers
                )
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Netmirror resolution failed: ${e.message}")
        }
        results
    }
}
