package com.v1b3.hrsl.core.subtitles

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

data class OnlineSubtitle(
    val id: Int,
    val language: String,
    val releaseInfo: String,
    val link: String,
    val isHearingImpaired: Boolean,
    val previewText: String = ""
)

object OnlineSubtitleManager {
    private const val TAG = "HRSL-OnlineSubtitles"
    private val API_URL = "https://${com.v1b3.hrsl.core.security.EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/subtitles"

    private val client = com.v1b3.hrsl.core.security.EdgeSecurityConfig.createPinnedClient(connectTimeoutSec = 8, readTimeoutSec = 15)




    /**
     * Search available subtitles for a title, supporting TV series formats (e.g. "The Night Agent S01E02")
     */
    suspend fun searchSubtitles(query: String, targetLanguage: String? = null): List<OnlineSubtitle> = withContext(Dispatchers.IO) {
        try {
            // Recognize all query styles: s01e05, s01.e05, s01.e6, s01e6, 1x06, 1x6, etc.
            val sePattern = Regex("(?i)\\b(?:s(\\d{1,2})[._ -]?e(\\d{1,2})|(\\d{1,2})x(\\d{1,2})|season\\s*(\\d{1,2})[._ -]*episode\\s*(\\d{1,2}))\\b")
            val match = sePattern.find(query)

            val seasonNum = match?.let { m ->
                m.groupValues[1].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[5] } }.toIntOrNull()
            }
            val episodeNum = match?.let { m ->
                m.groupValues[2].ifEmpty { m.groupValues[4].ifEmpty { m.groupValues[6] } }.toIntOrNull()
            }

            // Clean show name for movie/series search
            val cleanShowName = query
                .replace(sePattern, "")
                .replace(Regex("(?i)\\b(season\\s*\\d+|episode\\s*\\d+).*"), "")
                .replace(".", " ")
                .trim()

            // Parallel query variants to discover show IDs across naming conventions
            val searchVariants = listOfNotNull(
                cleanShowName.ifBlank { null },
                if (cleanShowName.contains(" ")) cleanShowName.replace(" ", "") else null,
                query.replace(".", " ").trim().ifBlank { null }
            ).distinct()

            val movieResults = coroutineScope {
                searchVariants.map { term ->
                    async {
                        try {
                            val jsonBody = JSONObject().apply {
                                put("query", term)
                                put("limit", 6)
                            }.toString()

                            val req = Request.Builder()
                .url("$API_URL/search")
                                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                                .build()

                            val resp = client.newCall(req).execute()
                            if (resp.isSuccessful) {
                                val json = JSONObject(resp.body?.string() ?: "")
                                val arr = json.optJSONArray("results")
                                val list = mutableListOf<String>()
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val l = arr.getJSONObject(i).optString("link", "").replace("series", "subtitles")
                                        if (l.isNotBlank()) list.add(l)
                                    }
                                }
                                list
                            } else emptyList()
                        } catch (_: Throwable) {
                            emptyList<String>()
                        }
                    }
                }.awaitAll().flatten().distinct()
            }

            if (movieResults.isEmpty()) return@withContext emptyList()

            // Fetch subtitles across matched links concurrently
            val collectedSubtitles = coroutineScope {
                movieResults.take(3).map { subLink ->
                    async {
                        try {
                            val req = Request.Builder().url("$API_URL$subLink").get().build()
                            val resp = client.newCall(req).execute()
                            if (resp.isSuccessful) {
                                val json = JSONObject(resp.body?.string() ?: "")
                                val arr = json.optJSONArray("subtitles")
                                val list = mutableListOf<OnlineSubtitle>()
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val subObj = arr.getJSONObject(i)
                                        val lang = subObj.optString("language", "Unknown").replaceFirstChar { it.uppercase() }
                                        if (targetLanguage != null && !lang.equals(targetLanguage, ignoreCase = true)) {
                                            continue
                                        }
                                        val releaseInfo = subObj.optString("release_info", "Subtitle")
                                        list.add(
                                            OnlineSubtitle(
                                                id = subObj.optInt("id"),
                                                language = lang,
                                                releaseInfo = releaseInfo,
                                                link = subObj.optString("link", ""),
                                                isHearingImpaired = subObj.optInt("hearing_impaired", 0) == 1
                                            )
                                        )
                                    }
                                }
                                list
                            } else emptyList()
                        } catch (_: Throwable) {
                            emptyList<OnlineSubtitle>()
                        }
                    }
                }.awaitAll().flatten().distinctBy { it.link }
            }

            // Match BOTH:
            // Style 1 (padded): s01e05, s01.e05
            // Style 2 (unpadded single digit): s01.e6, s01e6, s1.e6, 1x06, 1x6, Ep.6, etc.
            val epPattern = if (seasonNum != null && episodeNum != null) {
                val s = seasonNum
                val e = episodeNum
                Regex(
                    "(?i)\\b(" +
                    "s0?${s}[._ -]?e0?${e}|" +
                    "${s}x0?${e}|" +
                    "(?:episode|ep)[._ -]?0?${e}|" +
                    "e0?${e}" +
                    ")\\b"
                )
            } else null

            val sortedList = if (epPattern != null) {
                val matched = collectedSubtitles.filter { epPattern.containsMatchIn(it.releaseInfo) }
                if (matched.isNotEmpty()) matched else collectedSubtitles.sortedByDescending { epPattern.containsMatchIn(it.releaseInfo) }
            } else {
                collectedSubtitles
            }

            Log.i(TAG, "Parallel search for \"$query\" found ${sortedList.size} subtitles (Season: $seasonNum, Ep: $episodeNum)")
            return@withContext sortedList
        } catch (e: Throwable) {
            Log.e(TAG, "Error searching online subtitles: ${e.message}", e)
            emptyList()
        }
    }

    /**
     * Downloads and extracts the .srt or .vtt subtitle file into app cache.
     * Supports zip archives, raw text responses, and preview fallback.
     */
    suspend fun downloadSubtitle(context: Context, subtitle: OnlineSubtitle): File? = withContext(Dispatchers.IO) {
        try {
            if (subtitle.link.isBlank()) return@withContext null
            val subDir = File(context.cacheDir, "subtitles").apply { mkdirs() }
            val safeLang = subtitle.language.lowercase().replace(" ", "_")

            // 1. Get download token and metadata
            val metaReq = Request.Builder()
                .url("$API_URL/subtitle/${subtitle.link}")
                .get()
                .build()

            val metaResp = client.newCall(metaReq).execute()
            var token = ""
            var previewText = ""
            if (metaResp.isSuccessful) {
                val metaJson = JSONObject(metaResp.body?.string() ?: "")
                val subObj = metaJson.optJSONObject("subtitle")
                token = subObj?.optString("download_token", "") ?: ""
                previewText = subObj?.optString("preview", "") ?: ""
            }

            // 2. Download from download token if available
            if (token.isNotBlank()) {
                val dlReq = Request.Builder()
                    .url("$API_URL/subtitle/download/$token")
                    .get()
                    .build()

                val dlResp = client.newCall(dlReq).execute()
                if (dlResp.isSuccessful) {
                    val bytes = dlResp.body?.bytes()
                    if (bytes != null && bytes.isNotEmpty()) {
                        // Check if direct raw text .srt or .vtt
                        val asString = try { String(bytes, Charsets.UTF_8) } catch (_: Throwable) { "" }
                        if (asString.contains("-->")) {
                            val outFile = File(subDir, "sub_${safeLang}_${System.currentTimeMillis()}.srt")
                            outFile.writeText(asString)
                            Log.i(TAG, "Saved raw text subtitle: ${outFile.absolutePath}")
                            return@withContext outFile
                        }

                        // Try extracting from zip
                        try {
                            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                                var entry = zis.nextEntry
                                while (entry != null) {
                                    val entryName = entry.name
                                    if (entryName.endsWith(".srt", ignoreCase = true) || entryName.endsWith(".vtt", ignoreCase = true)) {
                                        val ext = if (entryName.endsWith(".vtt", ignoreCase = true)) "vtt" else "srt"
                                        val outFile = File(subDir, "sub_${safeLang}_${System.currentTimeMillis()}.$ext")
                                        outFile.outputStream().use { fos -> zis.copyTo(fos) }
                                        Log.i(TAG, "Extracted zip subtitle: ${outFile.absolutePath}")
                                        return@withContext outFile
                                    }
                                    entry = zis.nextEntry
                                }
                            }
                        } catch (zipEx: Throwable) {
                            Log.w(TAG, "Zip extraction failed: ${zipEx.message}")
                        }
                    }
                }
            }

            // 3. Fallback: If preview has valid subtitle timestamps
            if (previewText.contains("-->")) {
                val outFile = File(subDir, "sub_${safeLang}_${System.currentTimeMillis()}.srt")
                outFile.writeText(previewText)
                Log.i(TAG, "Saved preview fallback subtitle: ${outFile.absolutePath}")
                return@withContext outFile
            }

            null
        } catch (e: Throwable) {
            Log.e(TAG, "Error downloading online subtitle: ${e.message}", e)
            null
        }
    }
}
