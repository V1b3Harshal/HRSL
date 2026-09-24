package com.v1b3.hrsl.core.cache

import android.util.Log
import com.v1b3.hrsl.core.model.StreamItem
import com.v1b3.hrsl.core.native.HrslNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import com.v1b3.hrsl.core.security.EdgeSecurityConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class EdgeDiscoveredItem(
    val id: String,
    val title: String,
    val provider: String,
    val type: String = "movie",
    val poster: String? = null
)

object EdgeCacheClient {
    private const val TAG = "EdgeCacheClient"
    private val EDGE_BASE = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}"

    private val httpClient = EdgeSecurityConfig.createPinnedClient(8, 25)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Resolves streams directly through the Edge API.
     * Hits Cloudflare Edge Worker /api/v1/stream/resolve.
     */
    suspend fun resolveFromEdge(
        provider: String,
        id: String,
        season: Int = 0,
        episode: Int = 0,
        title: String? = null,
        ott: String? = null
    ): List<StreamItem>? = withContext(Dispatchers.IO) {
        try {
            var cleanId = id.trim()
            var extractedTitle = title
            if (cleanId.startsWith("{")) {
                try {
                    val root = org.json.JSONObject(cleanId)
                    cleanId = root.optString("id", cleanId)
                if (extractedTitle.isNullOrBlank()) {
                    extractedTitle = if (root.has("title")) root.getString("title") else if (root.has("t")) root.getString("t") else null
                }
                } catch (_: Throwable) {}
            }
            if (cleanId.contains("|")) {
                cleanId = cleanId.substringBefore("|").trim()
            }

            val payload = buildJsonObject {
                put("provider", provider.lowercase().trim())
                put("id", cleanId)
                put("season", season)
                put("episode", episode)
                if (!extractedTitle.isNullOrBlank()) {
                    put("title", extractedTitle)
                }
                if (!ott.isNullOrBlank()) {
                    put("ott", ott)
                }
            }.toString()

            val token = com.v1b3.hrsl.core.security.AuthManager.getSessionToken()
            val deviceId = com.v1b3.hrsl.core.security.AuthManager.getDeviceId()

            val reqBuilder = Request.Builder()
                .url("$EDGE_BASE/api/v1/stream/resolve")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .header("User-Agent", "HRSL/1.0")

            if (!token.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            if (!deviceId.isNullOrBlank()) {
                reqBuilder.header("X-Device-Id", deviceId)
            }

            val req = reqBuilder.build()
            val resp = httpClient.newCall(req).execute()
            if (resp.isSuccessful) {
                val bodyStr = resp.body.string()
                val root = json.parseToJsonElement(bodyStr).jsonObject
                val data = root["data"]?.jsonArray ?: return@withContext null

                val streams = mutableListOf<StreamItem>()
                for (el in data) {
                    val obj = el.jsonObject
                    val url = obj["url"]?.jsonPrimitive?.content ?: continue
                    val isM3u8 = obj["isM3u8"]?.jsonPrimitive?.content?.toBoolean() ?: true
                    val quality = obj["quality"]?.jsonPrimitive?.content

                    val headers = mutableMapOf<String, String>()
                    obj["headers"]?.jsonObject?.forEach { (k, v) ->
                        headers[k] = v.jsonPrimitive.content
                    }

                    streams.add(
                        StreamItem(
                            url = url,
                            quality = quality,
                            format = if (isM3u8) "M3U8" else "DASH",
                            headers = headers
                        )
                    )
                }

                if (streams.isNotEmpty()) {
                    val cacheStatus = resp.header("X-Cache-Status") ?: "UNKNOWN"
                    Log.i(TAG, "Edge stream cache [$cacheStatus] for $id: ${streams.size} streams found")
                    return@withContext streams
                }
            } else {
                Log.w(TAG, "Edge stream resolve returned HTTP ${resp.code}: ${resp.body.string()}")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Edge cache lookup failed: ${e.message}")
        }
        null
    }

    /**
     * Cross-Provider Edge Discovery: queries the Edge API for title matches
     * across all active providers (AuraCinema, NetMirror/CNCVerse, Piratexplay, 4KHDHub).
     */
    suspend fun discoverFromEdge(
        title: String
    ): Map<String, List<EdgeDiscoveredItem>> = withContext(Dispatchers.IO) {
        val result = mutableMapOf<String, List<EdgeDiscoveredItem>>()
        try {
            val token = com.v1b3.hrsl.core.security.AuthManager.getSessionToken()
            val deviceId = com.v1b3.hrsl.core.security.AuthManager.getDeviceId()

            val url = "$EDGE_BASE/api/v1/feed/discover?title=${java.net.URLEncoder.encode(title, "UTF-8")}"
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "HRSL/1.0")

            if (!token.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            if (!deviceId.isNullOrBlank()) {
                reqBuilder.header("X-Device-Id", deviceId)
            }

            val resp = httpClient.newCall(reqBuilder.build()).execute()
            if (resp.isSuccessful) {
                val root = json.parseToJsonElement(resp.body.string()).jsonObject
                val data = root["data"]?.jsonObject
                data?.forEach { (providerKey, itemsElement) ->
                    val items = mutableListOf<EdgeDiscoveredItem>()
                    itemsElement.jsonArray.forEach { itemEl ->
                        val itemObj = itemEl.jsonObject
                        val id = itemObj["id"]?.jsonPrimitive?.content ?: return@forEach
                        val t = itemObj["title"]?.jsonPrimitive?.content ?: return@forEach
                        val p = itemObj["provider"]?.jsonPrimitive?.content ?: providerKey
                        val type = itemObj["type"]?.jsonPrimitive?.content ?: "movie"
                        val poster = itemObj["poster"]?.jsonPrimitive?.content
                        items.add(EdgeDiscoveredItem(id, t, p, type, poster))
                    }
                    result[providerKey] = items
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Edge discovery error: ${e.message}")
        }
        result
    }

    /**
     * Seeds resolved stream URL and headers to Cloudflare Edge Cache using native HMAC signature.
     */
    suspend fun seedToEdge(
        provider: String,
        id: String,
        season: Int = 0,
        episode: Int = 0,
        streamUrl: String,
        headers: Map<String, String> = emptyMap()
    ): Unit = withContext(Dispatchers.IO) {
        try {
            val headersObj = buildJsonObject {
                headers.forEach { (k, v) -> put(k, v) }
            }

            var cleanId = id.trim()
            if (cleanId.startsWith("{")) {
                try {
                    val root = org.json.JSONObject(cleanId)
                    cleanId = root.optString("id", cleanId)
                } catch (_: Throwable) {}
            }
            if (cleanId.contains("|")) {
                cleanId = cleanId.substringBefore("|").trim()
            }

            val payload = buildJsonObject {
                put("provider", provider.lowercase().trim())
                put("id", cleanId)
                put("season", season)
                put("episode", episode)
                put("streamUrl", streamUrl)
                put("headers", headersObj)
            }.toString()

            val now = System.currentTimeMillis()
            val signature = HrslNative.signWorkerRequest(payload, now)

            val token = com.v1b3.hrsl.core.security.AuthManager.getSessionToken()
            val deviceId = com.v1b3.hrsl.core.security.AuthManager.getDeviceId()

            val reqBuilder = Request.Builder()
                .url("$EDGE_BASE/api/v1/stream/seed")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .header("Content-Type", "application/json")
                .header("User-Agent", "HRSL/1.0")
                .header("X-App-Timestamp", now.toString())
                .header("X-App-Signature", signature)

            if (!token.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            if (!deviceId.isNullOrBlank()) {
                reqBuilder.header("X-Device-Id", deviceId)
            }

            val req = reqBuilder.build()
            val resp = httpClient.newCall(req).execute()
            if (resp.isSuccessful) {
                Log.i(TAG, "Seeded stream to Cloudflare D1: HTTP ${resp.code}")
            } else {
                Log.w(TAG, "Failed to seed stream: HTTP ${resp.code} ${resp.body.string()}")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Seed stream error: ${e.message}")
        }
    }
}
