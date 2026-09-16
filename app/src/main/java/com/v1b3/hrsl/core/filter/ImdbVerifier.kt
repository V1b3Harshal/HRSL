package com.v1b3.hrsl.core.filter

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import com.v1b3.hrsl.core.security.EdgeSecurityConfig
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
    private const val PREFS_NAME = "hrsl_verified_titles_cache_v1"
    private const val CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000L // 30-day cache resilience

    private val httpClient = EdgeSecurityConfig.createPinnedClient(5, 12)

    // 0ms in-memory cache backed by persistent local storage
    private val memoryCache = ConcurrentHashMap<String, Boolean>()
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        try {
            val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            val all = p.all
            val now = System.currentTimeMillis()
            val editor = p.edit()
            var prunedCount = 0

            for ((k, v) in all) {
                when (v) {
                    is Boolean -> {
                        // Legacy boolean cache entry: migrate to timestamped format
                        memoryCache[k] = v
                        editor.putString(k, "$v:$now")
                    }
                    is String -> {
                        val parts = v.split(":")
                        if (parts.size == 2) {
                            val isLegit = parts[0].toBoolean()
                            val ts = parts[1].toLongOrNull() ?: 0L
                            if (now - ts < CACHE_TTL_MS) {
                                memoryCache[k] = isLegit
                            } else {
                                editor.remove(k)
                                prunedCount++
                            }
                        }
                    }
                }
            }
            if (prunedCount > 0) {
                editor.apply()
                Log.i(TAG, "Pruned $prunedCount expired entries (>30 days) from local verification cache")
            }
            Log.i(TAG, "Initialized persistent IMDb verification cache: ${memoryCache.size} active titles pre-loaded")
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to load persistent verification cache: ${e.message}")
        }
    }

    private fun persistVerdict(key: String, isLegit: Boolean) {
        memoryCache[key] = isLegit
        try {
            val now = System.currentTimeMillis()
            prefs?.edit()?.putString(key, "$isLegit:$now")?.apply()
        } catch (_: Throwable) {}
    }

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
                val body = resp.body.string()
                val json = JSONObject(body)
                val isLegit = json.optBoolean("legit", false)
                persistVerdict(key, isLegit)
                return@withContext isLegit
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Worker verification error for \"$title\": ${e.message}")
            // Resilient fallback: If offline or DNS blocked, do not falsely restrict content or report falsely
            return@withContext !ContentFilter.isAdultOrBlockedTitle(clean)
        }

        // Strict verification: Reject unverified scraper content
        false
    }

    /**
     * Batch verifies multiple titles in chunks of 25 to prevent GraphQL/Cloudflare subrequest limits.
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

        // Process in manageable chunks of 25 to stay well below Cloudflare limits
        val chunks = needed.chunked(25)
        for (chunk in chunks) {
            try {
                val jsonBody = JSONObject().apply {
                    val arr = JSONArray()
                    chunk.map { cleanTitleForCheck(it) }.distinct().forEach { arr.put(it) }
                    put("titles", arr)
                }.toString()

                val req = Request.Builder()
                    .url("$WORKER_BASE/batch-verify")
                    .post(jsonBody.toRequestBody("application/json".toMediaType()))
                    .build()

                val resp = httpClient.newCall(req).execute()
                if (resp.isSuccessful) {
                    val body = resp.body.string()
                    val root = JSONObject(body)
                    val verifiedMap = root.optJSONObject("verified")
                    if (verifiedMap != null) {
                        for (origTitle in chunk) {
                            val clean = cleanTitleForCheck(origTitle)
                            val itemObj = verifiedMap.optJSONObject(clean)
                            val isLegit = itemObj?.optBoolean("legit", false) ?: false
                            persistVerdict(clean.lowercase(), isLegit)
                            if (isLegit) {
                                result.add(origTitle)
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Batch verify chunk error: ${e.message}")
            }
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
            persistVerdict(clean.lowercase(), false)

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
