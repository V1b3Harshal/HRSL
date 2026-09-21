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

object EdgeCacheClient {
    private const val TAG = "EdgeCacheClient"
    private val EDGE_BASE = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}"

    private val httpClient = EdgeSecurityConfig.createPinnedClient(8, 25)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Attempts to resolve stream directly from Cloudflare KV Edge Cache.
     * Returns in ~5-15ms on cache hit.
     */
    suspend fun resolveFromEdge(
        provider: String,
        id: String,
        season: Int = 0,
        episode: Int = 0
    ): List<StreamItem>? = withContext(Dispatchers.IO) {
        try {
            val payload = buildJsonObject {
                put("provider", provider.lowercase().trim())
                put("id", id)
                put("season", season)
                put("episode", episode)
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
                    Log.i(TAG, "Edge stream cache $cacheStatus for $id: ${streams.size} streams found")
                    return@withContext streams
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Edge cache lookup failed: ${e.message}")
        }
        null
    }

    /**
     * Seeds resolved stream URL and headers to Cloudflare KV Edge Cache with native HMAC signature.
     */
    suspend fun seedToEdge(
        provider: String,
        id: String,
        season: Int = 0,
        episode: Int = 0,
        streamUrl: String,
        headers: Map<String, String> = emptyMap()
    ) = withContext(Dispatchers.IO) {
        try {
            val headersObj = buildJsonObject {
                headers.forEach { (k, v) -> put(k, v) }
            }

            val payload = buildJsonObject {
                put("provider", provider.lowercase().trim())
                put("id", id)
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
                Log.w(TAG, "Edge seed rejected: HTTP ${resp.code}")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Edge seed failed: ${e.message}")
        }
    }
}
