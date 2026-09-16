package com.v1b3.hrsl.core.providers

import android.util.Log
import com.v1b3.hrsl.core.cache.EdgeCacheClient
import com.v1b3.hrsl.core.model.Episode
import com.v1b3.hrsl.core.model.MediaDetails
import com.v1b3.hrsl.core.model.MediaItem
import com.v1b3.hrsl.core.model.MediaType
import com.v1b3.hrsl.core.model.Season
import com.v1b3.hrsl.core.model.StreamItem
import com.v1b3.hrsl.core.native.HrslNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

object MovieBoxProvider {
    private const val TAG = "MovieBoxProvider"
    private const val API_BASE = "https://apig.inmoviebox.com"
    private const val USER_AGENT =
        "com.community.mbox.in/50020042 (Linux; U; Android 16; en_IN; sdk_gphone64_x86_64; Build/BP22.250325.006; Cronet/133.0.6876.3)"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private var guestToken: String? = null
    private var tokenExpiryMs = 0L

    private fun getClientInfo(): String =
        """{"package_name":"com.community.mbox.in","version_name":"3.0.03.0529.03","version_code":50020042,"os":"android","os_version":"16","device_id":"8a9f5d6c2e1b4a30","install_store":"ps","gaid":"d7578036d13336cc","brand":"google","model":"SM-S918B","system_language":"en","net":"NETWORK_WIFI","region":"IN","timezone":"Asia/Calcutta"}"""

    private suspend fun ensureGuestToken(): String = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (guestToken != null && now < tokenExpiryMs) {
            return@withContext guestToken!!
        }

        val url = "$API_BASE/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=4516404531735022304&page=1&perPage=1"
        val clientToken = HrslNative.getClientToken(now)
        val signature = HrslNative.signMovieBox("GET", url, null, now)

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("x-client-token", clientToken)
            .header("x-tr-signature", signature)
            .header("x-client-info", getClientInfo())
            .build()

        try {
            val resp = httpClient.newCall(req).execute()
            val xUser = resp.header("x-user")
            if (xUser != null) {
                val parsed = json.parseToJsonElement(xUser).jsonObject
                val token = parsed["token"]?.jsonPrimitive?.content
                if (token != null) {
                    guestToken = token
                    tokenExpiryMs = now + 3600 * 1000
                    return@withContext token
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Handshake failed: ${e.message}")
        }
        ""
    }

    private suspend fun apiRequest(
        method: String,
        path: String,
        bodyStr: String? = null,
        query: Map<String, String> = emptyMap()
    ): String? = withContext(Dispatchers.IO) {
        val token = ensureGuestToken()
        val now = System.currentTimeMillis()

        val urlBuilder = StringBuilder("$API_BASE$path")
        if (query.isNotEmpty()) {
            urlBuilder.append("?")
            urlBuilder.append(query.entries.joinToString("&") { "${it.key}=${it.value}" })
        }
        val fullUrl = urlBuilder.toString()

        val clientToken = HrslNative.getClientToken(now)
        val signature = HrslNative.signMovieBox(method, fullUrl, bodyStr, now)

        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Content-Type", if (method == "POST") "application/json; charset=utf-8" else "application/json")
            .header("x-client-token", clientToken)
            .header("x-tr-signature", signature)
            .header("x-client-info", getClientInfo())

        if (token.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $token")
        }

        if (method == "POST" && bodyStr != null) {
            reqBuilder.post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
        }

        try {
            val resp = httpClient.newCall(reqBuilder.build()).execute()
            if (resp.isSuccessful) {
                return@withContext resp.body?.string()
            } else {
                Log.w(TAG, "API call $path returned HTTP ${resp.code}")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "API call $path error: ${e.message}")
        }
        null
    }

    suspend fun getTrending(page: Int = 1): List<MediaItem> = withContext(Dispatchers.IO) {
        val path = "/wefeed-mobile-bff/tab/ranking-list"
        val query = mapOf(
            "tabId" to "0",
            "categoryType" to "4516404531735022304",
            "page" to page.toString(),
            "perPage" to "20"
        )
        val text = apiRequest("GET", path, null, query) ?: return@withContext emptyList()
        val items = mutableListOf<MediaItem>()

        try {
            val root = json.parseToJsonElement(text).jsonObject
            val data = root["data"]?.jsonObject
            val subjects = data?.get("subjects")?.jsonArray ?: emptyList()

            for (s in subjects) {
                val obj = s.jsonObject
                val id = obj["subjectId"]?.jsonPrimitive?.content ?: continue
                val title = obj["title"]?.jsonPrimitive?.content ?: "Unknown"
                val subjectType = obj["subjectType"]?.jsonPrimitive?.intOrNull ?: 1
                val posterUrl = obj["cover"]?.jsonObject?.get("url")?.jsonPrimitive?.content
                val releaseDate = obj["releaseDate"]?.jsonPrimitive?.content
                val year = releaseDate?.take(4)?.toIntOrNull()

                items.add(
                    MediaItem(
                        id = id,
                        title = title,
                        poster = posterUrl,
                        year = year,
                        type = if (subjectType == 1) MediaType.MOVIE else MediaType.TV,
                        provider = "moviebox"
                    )
                )
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to parse trending: ${e.message}")
        }
        items
    }

    suspend fun search(query: String, page: Int = 1): List<MediaItem> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("page", page)
            put("perPage", 20)
            put("keyword", query)
        }.toString()

        val text = apiRequest("POST", "/wefeed-mobile-bff/subject-api/search/v2", payload) ?: return@withContext emptyList()
        val items = mutableListOf<MediaItem>()

        try {
            val root = json.parseToJsonElement(text).jsonObject
            val results = root["data"]?.jsonObject?.get("results")?.jsonArray ?: emptyList()

            for (grp in results) {
                val subjects = grp.jsonObject["subjects"]?.jsonArray ?: continue
                for (s in subjects) {
                    val obj = s.jsonObject
                    val id = obj["subjectId"]?.jsonPrimitive?.content ?: continue
                    val title = obj["title"]?.jsonPrimitive?.content ?: "Unknown"
                    val subjectType = obj["subjectType"]?.jsonPrimitive?.intOrNull ?: 1
                    val posterUrl = obj["cover"]?.jsonObject?.get("url")?.jsonPrimitive?.content
                    val releaseDate = obj["releaseDate"]?.jsonPrimitive?.content
                    val year = releaseDate?.take(4)?.toIntOrNull()

                    items.add(
                        MediaItem(
                            id = id,
                            title = title,
                            poster = posterUrl,
                            year = year,
                            type = if (subjectType == 1) MediaType.MOVIE else MediaType.TV,
                            provider = "moviebox"
                        )
                    )
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to parse search results: ${e.message}")
        }
        items
    }

    suspend fun getDetails(subjectId: String): MediaDetails? = withContext(Dispatchers.IO) {
        val text = apiRequest("GET", "/wefeed-mobile-bff/subject-api/get", null, mapOf("subjectId" to subjectId))
            ?: return@withContext null

        try {
            val root = json.parseToJsonElement(text).jsonObject
            val s = root["data"]?.jsonObject?.get("subject")?.jsonObject ?: return@withContext null

            val title = s["title"]?.jsonPrimitive?.content ?: "Unknown"
            val desc = s["description"]?.jsonPrimitive?.content
            val poster = s["cover"]?.jsonObject?.get("url")?.jsonPrimitive?.content
            val releaseDate = s["releaseDate"]?.jsonPrimitive?.content
            val year = releaseDate?.take(4)?.toIntOrNull()
            val subjectType = s["subjectType"]?.jsonPrimitive?.intOrNull ?: 1
            val isTv = subjectType != 1

            val episodes = mutableListOf<Episode>()
            val seasons = mutableListOf<Season>()

            if (isTv) {
                val sText = apiRequest("GET", "/wefeed-mobile-bff/subject-api/season-info", null, mapOf("subjectId" to subjectId))
                if (sText != null) {
                    val sRoot = json.parseToJsonElement(sText).jsonObject
                    val sList = sRoot["data"]?.jsonObject?.get("seasons")?.jsonArray ?: emptyList()
                    for (seasonObj in sList) {
                        val sNum = seasonObj.jsonObject["seasonNumber"]?.jsonPrimitive?.intOrNull ?: 1
                        seasons.add(Season(seasonNumber = sNum, title = "Season $sNum"))
                        val epList = seasonObj.jsonObject["episodes"]?.jsonArray ?: continue
                        for (ep in epList) {
                            val epObj = ep.jsonObject
                            val epId = epObj["episodeId"]?.jsonPrimitive?.content ?: subjectId
                            val epNum = epObj["episodeNumber"]?.jsonPrimitive?.intOrNull ?: 1
                            val epTitle = epObj["title"]?.jsonPrimitive?.content ?: "Episode $epNum"
                            val epPoster = epObj["cover"]?.jsonObject?.get("url")?.jsonPrimitive?.content

                            episodes.add(
                                Episode(
                                    id = "$subjectId:$sNum:$epNum",
                                    episodeNumber = epNum,
                                    seasonNumber = sNum,
                                    title = epTitle,
                                    poster = epPoster,
                                    data = epId
                                )
                            )
                        }
                    }
                }
            }

            return@withContext MediaDetails(
                id = subjectId,
                title = title,
                description = desc,
                poster = poster,
                banner = poster,
                year = year,
                type = if (isTv) MediaType.TV else MediaType.MOVIE,
                provider = "moviebox",
                seasons = seasons,
                episodes = episodes
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to parse details: ${e.message}")
        }
        null
    }

    suspend fun resolveStreams(
        subjectId: String,
        season: Int = 0,
        episode: Int = 0
    ): List<StreamItem> = withContext(Dispatchers.IO) {
        // 1. Fast-Path: Check Cloudflare KV Edge Cache first
        val cached = EdgeCacheClient.resolveFromEdge("moviebox", subjectId, season, episode)
        if (!cached.isNullOrEmpty()) {
            return@withContext cached
        }

        // 2. Cache Miss: Execute live MovieBox resolution
        val text = apiRequest("GET", "/wefeed-mobile-bff/subject-api/play-info", null, mapOf("subjectId" to subjectId))
            ?: return@withContext emptyList()
        val results = mutableListOf<StreamItem>()

        try {
            val root = json.parseToJsonElement(text).jsonObject
            val streams = root["data"]?.jsonObject?.get("streams")?.jsonArray ?: emptyList()

            for (s in streams) {
                val obj = s.jsonObject
                val url = obj["url"]?.jsonPrimitive?.content ?: continue
                val quality = obj["quality"]?.jsonPrimitive?.content ?: "1080"
                val format = obj["format"]?.jsonPrimitive?.content ?: "DASH"
                val signCookie = obj["signCookie"]?.jsonPrimitive?.content

                val headers = mutableMapOf<String, String>()
                headers["Referer"] = API_BASE
                headers["User-Agent"] = USER_AGENT
                if (signCookie != null) {
                    headers["Cookie"] = signCookie
                }

                val item = StreamItem(
                    url = url,
                    quality = quality,
                    format = format,
                    headers = headers
                )
                results.add(item)
            }

            // 3. Background Seed primary resolved stream to Cloudflare D1 Edge Cache (1 write per title)
            val primary = results.firstOrNull()
            if (primary != null) {
                EdgeCacheClient.seedToEdge(
                    provider = "moviebox",
                    id = subjectId,
                    season = season,
                    episode = episode,
                    streamUrl = primary.url,
                    headers = primary.headers
                )
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to resolve streams: ${e.message}")
        }
        results
    }
}
