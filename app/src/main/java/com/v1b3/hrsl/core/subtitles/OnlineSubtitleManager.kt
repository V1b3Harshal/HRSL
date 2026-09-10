package com.v1b3.hrsl.core.subtitles

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    private const val API_URL = "https://api.subsource.net/v1"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    /**
     * Search available subtitles for a title, supporting TV series formats (e.g. "The Night Agent S01E02")
     */
    suspend fun searchSubtitles(query: String, targetLanguage: String? = null): List<OnlineSubtitle> = withContext(Dispatchers.IO) {
        try {
            // Check for season & episode patterns like S01E02, 1x02, Season 1 Episode 2
            val sePattern = Regex("(?i)\\b(?:s(\\d{1,2})e(\\d{1,2})|(\\d{1,2})x(\\d{1,2})|season\\s*(\\d{1,2})\\s*episode\\s*(\\d{1,2}))")
            val match = sePattern.find(query)
            
            val seasonNum = match?.let { m ->
                m.groupValues[1].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[5] } }.toIntOrNull()
            }
            val episodeNum = match?.let { m ->
                m.groupValues[2].ifEmpty { m.groupValues[4].ifEmpty { m.groupValues[6] } }.toIntOrNull()
            }

            // Clean show name for the movie/series search endpoint
            val cleanShowName = query
                .replace(sePattern, "")
                .replace(Regex("(?i)\\b(season\\s*\\d+|episode\\s*\\d+).*"), "")
                .trim()

            val jsonBody = JSONObject().apply {
                put("query", if (cleanShowName.isNotBlank()) cleanShowName else query)
                put("limit", 10)
            }.toString()

            val searchReq = Request.Builder()
                .url("$API_URL/movie/search")
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .build()

            val searchResp = client.newCall(searchReq).execute()
            if (!searchResp.isSuccessful) {
                Log.w(TAG, "Search failed: ${searchResp.code}")
                return@withContext emptyList()
            }

            val searchJson = JSONObject(searchResp.body?.string() ?: return@withContext emptyList())
            val results = searchJson.optJSONArray("results") ?: return@withContext emptyList()
            if (results.length() == 0) return@withContext emptyList()

            // Pick the best match
            val firstItem = results.getJSONObject(0)
            val subLink = firstItem.optString("link", "").replace("series", "subtitles")
            if (subLink.isBlank()) return@withContext emptyList()

            // Fetch subtitles list for this movie/show
            val listReq = Request.Builder()
                .url("$API_URL$subLink")
                .get()
                .build()

            val listResp = client.newCall(listReq).execute()
            if (!listResp.isSuccessful) return@withContext emptyList()

            val listJson = JSONObject(listResp.body?.string() ?: return@withContext emptyList())
            val subtitlesArray = listJson.optJSONArray("subtitles") ?: return@withContext emptyList()

            val parsedList = mutableListOf<OnlineSubtitle>()
            val epPattern = if (seasonNum != null && episodeNum != null) {
                Regex("(?i)\\b(s0?${seasonNum}[._ -]?e0?${episodeNum}|${seasonNum}x0?${episodeNum}|e0?${episodeNum}|(?:episode|ep)[._ -]?0?${episodeNum})\\b")
            } else null

            for (i in 0 until subtitlesArray.length()) {
                val subObj = subtitlesArray.getJSONObject(i)
                val lang = subObj.optString("language", "Unknown").replaceFirstChar { it.uppercase() }
                
                if (targetLanguage != null && !lang.equals(targetLanguage, ignoreCase = true)) {
                    continue
                }

                val releaseInfo = subObj.optString("release_info", "Subtitle")

                parsedList.add(
                    OnlineSubtitle(
                        id = subObj.optInt("id"),
                        language = lang,
                        releaseInfo = releaseInfo,
                        link = subObj.optString("link", ""),
                        isHearingImpaired = subObj.optInt("hearing_impaired", 0) == 1
                    )
                )
            }

            // If episode was specified, strictly filter to matching episode subtitles (fallback to all if zero matches)
            val sortedList = if (epPattern != null) {
                val matched = parsedList.filter { epPattern.containsMatchIn(it.releaseInfo) }
                if (matched.isNotEmpty()) matched else parsedList.sortedByDescending { epPattern.containsMatchIn(it.releaseInfo) }
            } else {
                parsedList
            }

            Log.i(TAG, "Found ${sortedList.size} subtitles for \"$query\" (Season: $seasonNum, Ep: $episodeNum)")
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
