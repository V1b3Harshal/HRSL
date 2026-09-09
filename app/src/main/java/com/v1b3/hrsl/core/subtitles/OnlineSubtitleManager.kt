package com.v1b3.hrsl.core.subtitles

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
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
    val isHearingImpaired: Boolean
)

object OnlineSubtitleManager {
    private const val TAG = "HRSL-OnlineSubtitles"
    private const val API_URL = "https://api.subsource.net/v1"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    /**
     * Search available subtitles for a title (e.g. "Deadpool" or "The Gentlemen")
     */
    suspend fun searchSubtitles(title: String, targetLanguage: String? = null): List<OnlineSubtitle> = withContext(Dispatchers.IO) {
        try {
            val cleanTitle = title.replace(Regex("(?i)\\b(s\\d+e\\d+|season \\d+|episode \\d+).*"), "").trim()
            val jsonBody = JSONObject().apply {
                put("query", cleanTitle)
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
            for (i in 0 until subtitlesArray.length()) {
                val subObj = subtitlesArray.getJSONObject(i)
                val lang = subObj.optString("language", "Unknown").replaceFirstChar { it.uppercase() }
                
                if (targetLanguage != null && !lang.equals(targetLanguage, ignoreCase = true)) {
                    continue
                }

                parsedList.add(
                    OnlineSubtitle(
                        id = subObj.optInt("id"),
                        language = lang,
                        releaseInfo = subObj.optString("release_info", "Subtitle"),
                        link = subObj.optString("link", ""),
                        isHearingImpaired = subObj.optInt("hearing_impaired", 0) == 1
                    )
                )
            }

            Log.i(TAG, "Found ${parsedList.size} subtitles for \"$cleanTitle\"")
            return@withContext parsedList
        } catch (e: Throwable) {
            Log.e(TAG, "Error searching online subtitles: ${e.message}", e)
            emptyList()
        }
    }

    /**
     * Downloads and extracts the .srt or .vtt subtitle file into app cache
     */
    suspend fun downloadSubtitle(context: Context, subtitle: OnlineSubtitle): File? = withContext(Dispatchers.IO) {
        try {
            if (subtitle.link.isBlank()) return@withContext null

            // 1. Get download token
            val metaReq = Request.Builder()
                .url("$API_URL/subtitle/${subtitle.link}")
                .get()
                .build()

            val metaResp = client.newCall(metaReq).execute()
            if (!metaResp.isSuccessful) return@withContext null

            val metaJson = JSONObject(metaResp.body?.string() ?: return@withContext null)
            val subObj = metaJson.optJSONObject("subtitle") ?: return@withContext null
            val token = subObj.optString("download_token", "")
            if (token.isBlank()) return@withContext null

            // 2. Download zip payload
            val dlReq = Request.Builder()
                .url("$API_URL/subtitle/download/$token")
                .get()
                .build()

            val dlResp = client.newCall(dlReq).execute()
            if (!dlResp.isSuccessful) return@withContext null

            val zipBytes = dlResp.body?.bytes() ?: return@withContext null

            // 3. Extract .srt or .vtt file
            val subDir = File(context.cacheDir, "subtitles").apply { mkdirs() }
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val entryName = entry.name
                    if (entryName.endsWith(".srt", ignoreCase = true) || entryName.endsWith(".vtt", ignoreCase = true)) {
                        val ext = if (entryName.endsWith(".vtt", ignoreCase = true)) "vtt" else "srt"
                        val safeLang = subtitle.language.lowercase().replace(" ", "_")
                        val outFile = File(subDir, "sub_${safeLang}_${System.currentTimeMillis()}.$ext")
                        outFile.outputStream().use { fos ->
                            zis.copyTo(fos)
                        }
                        Log.i(TAG, "Successfully downloaded & extracted subtitle: ${outFile.absolutePath} (${outFile.length()} bytes)")
                        return@withContext outFile
                    }
                    entry = zis.nextEntry
                }
            }

            null
        } catch (e: Throwable) {
            Log.e(TAG, "Error downloading online subtitle: ${e.message}", e)
            null
        }
    }
}
