package com.v1b3.hrsl.core.pipeline

import android.content.Context
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.v1b3.hrsl.core.model.StreamItem
import com.v1b3.hrsl.core.native.HrslNative
import com.v1b3.hrsl.core.security.AuthManager
import com.v1b3.hrsl.core.security.CloudflareTurnstileSolver
import com.v1b3.hrsl.core.security.EdgeSecurityConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class DynamicScraper(
    val id: String,
    val version: Int,
    val name: String,
    val domains: List<String>,
    val requiresTurnstile: Boolean,
    val turnstileUrl: String?,
    val cookieKeys: List<String>,
    val engineScript: String
)

/**
 * Sandboxed, Client-Side JavaScript Scraper Engine.
 * 1. Synchronizes dynamic scraper scripts from Cloudflare Worker (/api/v1/scrapers/sync).
 * 2. If scraper requires Turnstile/Cloudflare, solves it on-device via CloudflareTurnstileSolver.
 * 3. Executes the sandboxed JS recipe on the device, injecting solved clearance cookies into OkHttp.
 * 4. Extracts real streaming links directly over the device's unblocked residential IP.
 */
object DynamicScraperEngine {
    private const val TAG = "HRSL-DynamicScraperEngine"
    private val scrapers = ConcurrentHashMap<String, DynamicScraper>()
    private val httpClient = EdgeSecurityConfig.createPinnedClient(
        connectTimeoutSec = 8,
        readTimeoutSec = 15
    )

    /**
     * Synchronizes latest encrypted scraper definitions from Cloudflare Worker.
     */
    suspend fun syncScrapers(context: Context): Boolean = withContext(Dispatchers.IO) {
        val token = AuthManager.getSessionToken(context) ?: return@withContext false
        val now = System.currentTimeMillis()
        val emptyBody = "{}"
        val signature = HrslNative.signWorkerRequest(emptyBody, now)

        val req = Request.Builder()
            .url("https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/scrapers/sync")
            .post(emptyBody.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .header("X-App-Timestamp", now.toString())
            .header("X-App-Signature", signature)
            .build()

        try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val bodyStr = resp.body.string()
                val json = JSONObject(bodyStr)
                val iv = json.getString("iv")
                val payload = json.getString("payload")

                val decrypted = HrslNative.decryptRecipePayload(iv, payload)
                if (decrypted.isBlank()) return@withContext false
                val decryptedJson = JSONObject(decrypted)
                val list = decryptedJson.optJSONArray("scrapers") ?: return@withContext false

                for (i in 0 until list.length()) {
                    val s = list.getJSONObject(i)
                    val id = s.getString("id")
                    val scraper = DynamicScraper(
                        id = id,
                        version = s.getInt("version"),
                        name = s.getString("name"),
                        domains = jsonArrayToList(s.optJSONArray("domains")),
                        requiresTurnstile = s.optBoolean("requiresTurnstile", false),
                        turnstileUrl = if (s.has("turnstileUrl") && !s.isNull("turnstileUrl")) s.getString("turnstileUrl") else null,
                        cookieKeys = jsonArrayToList(s.optJSONArray("cookieKeys")),
                        engineScript = s.getString("engineScript")
                    )
                    scrapers[id] = scraper
                }
                Log.i(TAG, "Successfully synced ${scrapers.size} dynamic scrapers from edge")
                return@withContext true
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed syncing scrapers from edge: ${e.message}")
            return@withContext false
        }
    }

    /**
     * Executes dynamic scraper on device to resolve stream items.
     */
    suspend fun resolveStream(
        context: Context,
        scraperId: String,
        mediaId: String,
        season: Int = 0,
        episode: Int = 0
    ): List<StreamItem> = withContext(Dispatchers.IO) {
        if (scrapers.isEmpty()) {
            syncScrapers(context)
        }
        val scraper = scrapers[scraperId] ?: return@withContext emptyList()

        // 1. Solve Turnstile / Cloudflare clearance if required
        val clearanceCookies = if (scraper.requiresTurnstile && !scraper.turnstileUrl.isNullOrBlank()) {
            CloudflareTurnstileSolver.resolveClearance(
                context = context,
                targetUrl = scraper.turnstileUrl,
                targetCookieNames = if (scraper.cookieKeys.isNotEmpty()) scraper.cookieKeys else listOf("cf_clearance", "user_token")
            )
        } else {
            emptyMap()
        }

        // 2. Execute scraper in sandboxed off-screen environment
        val resultJson = withTimeoutOrNull(12000L) {
            withContext(Dispatchers.Main) {
                executeJsScraper(context, scraper, mediaId, season, episode, clearanceCookies)
            }
        } ?: return@withContext emptyList()

        // 3. Parse resolved stream
        parseStreamResult(resultJson)
    }

    private suspend fun executeJsScraper(
        context: Context,
        scraper: DynamicScraper,
        mediaId: String,
        season: Int,
        episode: Int,
        cookies: Map<String, String>
    ): String? = suspendCancellableCoroutine { continuation ->
        val webView = WebView(context.applicationContext)
        webView.settings.javaScriptEnabled = true
        var isResumed = false

        fun cleanup() {
            try {
                webView.stopLoading()
                webView.destroy()
            } catch (_: Throwable) {}
        }

        continuation.invokeOnCancellation {
            cleanup()
        }

        class ScriptBridge {
            @JavascriptInterface
            fun httpGet(url: String, headersJson: String): String {
                // Security: Domain allowlist enforcement on sandboxed bridge
                val parsedUri = try { java.net.URI(url) } catch (_: Throwable) { null }
                val host = parsedUri?.host?.lowercase() ?: ""
                val isPermitted = scraper.domains.any { d -> host == d.lowercase() || host.endsWith(".${d.lowercase()}") }
                if (!isPermitted) {
                    Log.w(TAG, "Blocked unauthorized bridge SSRF attempt to $url")
                    return JSONObject().apply {
                        put("status", 403)
                        put("body", "Access to host '$host' is forbidden by scraper security policy.")
                    }.toString()
                }

                val reqBuilder = Request.Builder().url(url)
                val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
                if (cookieHeader.isNotBlank()) {
                    reqBuilder.header("Cookie", cookieHeader)
                }
                try {
                    val hObj = JSONObject(headersJson)
                    hObj.keys().forEach { k ->
                        reqBuilder.header(k, hObj.getString(k))
                    }
                } catch (_: Throwable) {}

                return try {
                    httpClient.newCall(reqBuilder.build()).execute().use { r ->
                        JSONObject().apply {
                            put("status", r.code)
                            put("body", r.body.string())
                        }.toString()
                    }
                } catch (e: Throwable) {
                    JSONObject().apply {
                        put("status", 500)
                        put("body", e.message.orEmpty())
                    }.toString()
                }
            }

            @JavascriptInterface
            fun onResult(jsonResult: String) {
                if (!isResumed) {
                    isResumed = true
                    cleanup()
                    continuation.resume(jsonResult)
                }
            }

            @JavascriptInterface
            fun onError(error: String) {
                if (!isResumed) {
                    isResumed = true
                    cleanup()
                    continuation.resume(null)
                }
            }
        }

        webView.addJavascriptInterface(ScriptBridge(), "_bridge")

        val runnerHtml = """
            <!DOCTYPE html>
            <html>
            <head>
            <script>
            const http = {
                get: async function(url, headers = {}) {
                    const raw = _bridge.httpGet(url, JSON.stringify(headers));
                    return JSON.parse(raw);
                }
            };

            ${scraper.engineScript}

            (async function() {
                try {
                    const res = await resolveStream(${JSONObject.quote(mediaId)}, $season, $episode);
                    if (res) {
                        _bridge.onResult(JSON.stringify(res));
                    } else {
                        _bridge.onError("No stream resolved");
                    }
                } catch (err) {
                    _bridge.onError(String(err));
                }
            })();
            </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        webView.loadDataWithBaseURL("https://${scraper.domains.firstOrNull() ?: "localhost"}/", runnerHtml, "text/html", "UTF-8", null)
    }

    private fun parseStreamResult(jsonStr: String?): List<StreamItem> {
        if (jsonStr.isNullOrBlank()) return emptyList()
        return try {
            val obj = JSONObject(jsonStr)
            val url = obj.getString("url")
            val quality = obj.optInt("quality", 1080)
            val isM3u8 = obj.optBoolean("isM3u8", url.contains(".m3u8"))
            val headers = mutableMapOf<String, String>()
            obj.optJSONObject("headers")?.let { h ->
                h.keys().forEach { k -> headers[k] = h.getString(k) }
            }

            listOf(
                StreamItem(
                    url = url,
                    quality = "${quality}p",
                    format = if (isM3u8) "M3U8" else "MP4",
                    headers = headers
                )
            )
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun jsonArrayToList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val list = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            list.add(arr.getString(i))
        }
        return list
    }
}
