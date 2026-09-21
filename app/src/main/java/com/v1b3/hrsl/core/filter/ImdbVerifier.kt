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
    private val WORKER_BASE = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/imdb"
    private const val PREFS_NAME = "hrsl_verified_titles_cache_v2"
    private const val CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000L // 30-day cache resilience

    private val httpClient = EdgeSecurityConfig.createPinnedClient(5, 12)

    // In-memory cache backed by persistent local storage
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
                if (v is String) {
                    val parts = v.split(":")
                    if (parts.size == 2) {
                        val isLegit = parts[0].toBoolean()
                        val ts = parts[1].toLongOrNull() ?: 0L
                        // Only load positive verdicts into memoryCache! Never pre-load negative blocks from disk.
                        if (isLegit && now - ts < CACHE_TTL_MS) {
                            memoryCache[k] = true
                        } else if (!isLegit) {
                            editor.remove(k)
                            prunedCount++
                        }
                    }
                }
            }
            if (prunedCount > 0) {
                editor.apply()
                Log.i(TAG, "Pruned $prunedCount expired/negative entries from local verification cache")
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
     * Verifies if a title exists on IMDb or edge verification.
     * Returns true for legitimate movies/shows, false for scraper junk.
     */
    suspend fun verifyTitle(title: String): Boolean = withContext(Dispatchers.IO) {
        val clean = cleanTitleForCheck(title)
        if (clean.isBlank()) return@withContext false

        // Local adult filter check: immediately reject if adult
        if (ContentFilter.isAdultOrBlockedTitle(clean) || ContentFilter.isAdultOrBlockedTitle(title)) {
            return@withContext false
        }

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
                val isBlocked = json.optBoolean("blocked", false)
                if (isBlocked) {
                    persistVerdict(key, false)
                    return@withContext false
                }
                val isLegit = json.optBoolean("legit", true)
                if (isLegit) {
                    persistVerdict(key, true)
                    return@withContext true
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Worker verification error for \"$title\": ${e.message}")
        }

        // Resilient fallback: If offline, 401, or DNS error, do not restrict legitimate content
        !ContentFilter.isAdultOrBlockedTitle(clean)
    }

    /**
     * Batch verifies multiple titles in chunks of 25.
     * Returns a set of verified legitimate title strings.
     */
    suspend fun batchVerify(titles: List<String>): Set<String> = withContext(Dispatchers.IO) {
        if (titles.isEmpty()) return@withContext emptySet()

        val needed = mutableListOf<String>()
        val result = mutableSetOf<String>()

        for (t in titles) {
            val clean = cleanTitleForCheck(t)
            if (ContentFilter.isAdultOrBlockedTitle(clean) || ContentFilter.isAdultOrBlockedTitle(t)) {
                continue
            }
            val cached = memoryCache[clean.lowercase()]
            if (cached == true) {
                result.add(t)
            } else {
                needed.add(t)
            }
        }

        if (needed.isEmpty()) return@withContext result

        // Process in manageable chunks of 25
        val chunks = needed.chunked(25)
        for (chunk in chunks) {
            var chunkHandled = false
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
                            val blocked = itemObj?.optBoolean("blocked", false) ?: false
                            if (blocked) {
                                persistVerdict(clean.lowercase(), false)
                            } else {
                                persistVerdict(clean.lowercase(), true)
                                result.add(origTitle)
                            }
                        }
                        chunkHandled = true
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Batch verify chunk error: ${e.message}")
            }

            // Fallback: If edge verification returned non-200 or failed, preserve all non-adult titles
            if (!chunkHandled) {
                for (origTitle in chunk) {
                    val clean = cleanTitleForCheck(origTitle)
                    if (!ContentFilter.isAdultOrBlockedTitle(clean) && !ContentFilter.isAdultOrBlockedTitle(origTitle)) {
                        result.add(origTitle)
                    }
                }
            }
        }

        result
    }

    /**
     * Reports an explicit adult title back to the Cloudflare Worker.
     * The Worker permanently adds this title to the KV blocklist so it is purged everywhere.
     */
    suspend fun reportBlocked(title: String, reason: String = "client_filtered", provider: String = "Aura Cinema") = withContext(Dispatchers.IO) {
        val clean = cleanTitleForCheck(title)
        // Safety guard: NEVER report legitimate mainstream movies as blocked!
        if (!ContentFilter.isAdultOrBlockedTitle(clean) && !ContentFilter.isAdultOrBlockedTitle(title)) {
            Log.d(TAG, "Skipping reportBlocked for non-adult title: $clean")
            return@withContext
        }

        try {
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
            Log.i(TAG, "Successfully reported blocked adult title to Worker: $clean")
        } catch (_: Throwable) {}
    }

    fun cleanTitleForCheck(title: String): String {
        return title
            .replace(Regex("\\[[^\\]]*\\]|\\([^\\)]*\\)"), " ")
            .replace(Regex("(?i)^(?:onyx\\s*4k|4khdhub|fourkhdhub|aura\\s*cinema)\\s*[-–:]*\\s*"), " ")
            .replace(Regex("(?i)\\b(?:s\\d+\\s*(?:to|-)\\s*s?\\d+|season\\s*\\d+\\s*(?:to|-)\\s*\\d+|complete\\s*(?:series|season)?|s\\d+e\\d+|s\\d+|season\\s*\\d+|episode\\s*\\d+|ep\\s*\\d+)\\b.*"), " ")
            .replace(Regex("(?i)\\b(?:hindi|tamil|telugu|kannada|malayalam|bengali|marathi|punjabi|english|dual\\s*audio|multi\\s*audio|dubbed|subbed|720p|1080p|4k|2160p|hdrip|web-dl|webrip|bluray|x264|x265|hevc|uncensored|extended|remastered)\\b.*"), " ")
            .replace(Regex("[-–:]+"), " ")
            .replace(Regex("[^a-zA-Z0-9 ]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
