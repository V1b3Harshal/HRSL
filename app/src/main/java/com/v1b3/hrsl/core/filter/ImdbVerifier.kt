package com.v1b3.hrsl.core.filter

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object ImdbVerifier {
    private const val TAG = "HRSL-ImdbVerifier"
    private const val WORKER_BASE = "https://hrsl-edge-api.hraj1137.workers.dev/api/v1/imdb"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    // 0ms in-memory cache to prevent repeated network round-trips
    private val memoryCache = ConcurrentHashMap<String, Boolean>()

    /**
     * Verifies if a title exists on IMDb (with includeAdult: false).
     * Returns true for legitimate movies/shows, false for scraper junk.
     */
    suspend fun verifyTitle(title: String): Boolean = withContext(Dispatchers.IO) {
        val clean = cleanTitleForCheck(title)
        if (clean.isBlank()) return@withContext false

        val key = clean.lowercase()
        memoryCache[key]?.let { return@withContext it }

        try {
            val url = "$WORKER_BASE/verify?title=${Uri.encode(clean)}"
            val req = Request.Builder()
                .url(url)
                .get()
                .build()

            val resp = httpClient.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = JSONObject(resp.body?.string() ?: "")
                val isLegit = json.optBoolean("legit", false)
                memoryCache[key] = isLegit
                return@withContext isLegit
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Worker verification error for \"$title\": ${e.message}")
        }

        // Strict verification: Reject unverified scraper content
        false
    }

    /**
     * Batch verifies multiple titles in a single HTTP request to Cloudflare Worker.
     * Returns a set of verified legitimate title strings.
     */
    suspend fun batchVerify(titles: List<String>): Set<String> = withContext(Dispatchers.IO) {
        if (titles.isEmpty()) return@withContext emptySet()

        val needed = mutableListOf<String>()
        val result = mutableSetOf<String>()

        for (t in titles) {
            val clean = cleanTitleForCheck(t)
            val cached = memoryCache[clean.lowercase()]
            if (cached != null) {
                if (cached) result.add(t)
            } else {
                needed.add(t)
            }
        }

        if (needed.isEmpty()) return@withContext result

        try {
            val jsonBody = JSONObject().apply {
                val arr = JSONArray()
                needed.map { cleanTitleForCheck(it) }.distinct().forEach { arr.put(it) }
                put("titles", arr)
            }.toString()

            val req = Request.Builder()
                .url("$WORKER_BASE/batch-verify")
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .build()

            val resp = httpClient.newCall(req).execute()
            if (resp.isSuccessful) {
                val root = JSONObject(resp.body?.string() ?: "")
                val verifiedMap = root.optJSONObject("verified")
                if (verifiedMap != null) {
                    for (origTitle in needed) {
                        val clean = cleanTitleForCheck(origTitle)
                        val itemObj = verifiedMap.optJSONObject(clean)
                        val isLegit = itemObj?.optBoolean("legit", false) ?: false
                        memoryCache[clean.lowercase()] = isLegit
                        if (isLegit) {
                            result.add(origTitle)
                        } else {
                            // Automatically feed unverified crap into Worker's learning blocklist
                            reportBlocked(clean, "unverified_batch_drop")
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Batch verify error: ${e.message}")
            // Strict drop: Do NOT add unverified items
        }

        result
    }
    /**
     * Reports an unverified or adult title back to the Cloudflare Worker.
     * The Worker permanently adds this title to the KV blocklist so it is purged everywhere.
     */
    suspend fun reportBlocked(title: String, reason: String = "client_filtered", provider: String = "MovieBox") = withContext(Dispatchers.IO) {
        try {
            val clean = cleanTitleForCheck(title)
            memoryCache[clean.lowercase()] = false

            val jsonBody = JSONObject().apply {
                put("title", clean)
                put("reason", reason)
                put("provider", provider)
            }.toString()

            val req = Request.Builder()
                .url("$WORKER_BASE/report-blocked")
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(req).execute().close()
            Log.i(TAG, "Successfully reported blocked title to Worker: $clean")
        } catch (_: Throwable) {}
    }

    fun cleanTitleForCheck(title: String): String {
        return title
            .replace(Regex("\\[[^\\]]*\\]|\\([^\\)]*\\)"), " ")
            .replace(Regex("(?i)\\b(?:s\\d+\\s*(?:to|-)\\s*s?\\d+|season\\s*\\d+\\s*(?:to|-)\\s*\\d+|complete\\s*(?:series|season)?|s\\d+e\\d+|season\\s*\\d+|episode\\s*\\d+|ep\\s*\\d+).*"), " ")
            .replace(Regex("[-–:]+"), " ")
            .replace(Regex("[^a-zA-Z0-9 ]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
