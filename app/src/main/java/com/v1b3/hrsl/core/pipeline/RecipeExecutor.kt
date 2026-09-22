package com.v1b3.hrsl.core.pipeline

import android.util.Log
import com.v1b3.hrsl.core.model.StreamItem
import com.v1b3.hrsl.core.native.HrslNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import com.v1b3.hrsl.core.security.EdgeSecurityConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

object RecipeExecutor {
    private const val TAG = "HRSL-RecipeExecutor"
    private val EDGE_BASE = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}"

    private val httpClient = EdgeSecurityConfig.createPinnedClient(8, 12)
    @Volatile private var cachedAuraGuestToken: String? = null
    @Volatile private var cachedAuraTokenTime: Long = 0L

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Resolves a stream using a server-delivered, encrypted dynamic edge recipe.
     * The recipe is fetched from Cloudflare, decrypted in memory, and executed using
     * the user's residential IP network connection.
     */
    suspend fun resolveViaRecipe(
        provider: String,
        id: String,
        season: Int = 0,
        episode: Int = 0
    ): StreamItem? = withContext(Dispatchers.IO) {
        try {
            // 1. Check client-side dynamic scraper engine first
            val context = com.v1b3.hrsl.HrslApplication.instance
            val dynamicItems = DynamicScraperEngine.resolveStream(context, provider.lowercase().trim(), id, season, episode)
            if (dynamicItems.isNotEmpty()) {
                Log.i(TAG, "Successfully resolved stream via client-side DynamicScraperEngine")
                return@withContext dynamicItems.first()
            }

            // 2. Fall back to standard edge recipe pipeline
            val recipe = fetchRecipe(provider, id, season, episode) ?: return@withContext null
            executeRecipe(recipe)
        } catch (e: Throwable) {
            Log.w(TAG, "Dynamic recipe execution failed for $provider:$id: ${e.message}")
            null
        }
    }

    /**
     * Fetches and decrypts the dynamic edge recipe from Cloudflare Worker.
     */
    suspend fun fetchRecipe(
        provider: String,
        id: String,
        season: Int = 0,
        episode: Int = 0
    ): PipelineRecipe? = withContext(Dispatchers.IO) {
        val targetProvider = provider.lowercase().trim()
        if (!com.v1b3.hrsl.core.providers.ProviderRegistry.isEdgeRecipeSupported(targetProvider)) {
            return@withContext null
        }
        val isMobileCnc = targetProvider.endsWith("m") || targetProvider.contains("mobile") || targetProvider.contains("velvetm") || targetProvider.contains("cobaltm") || targetProvider.contains("solarism") || targetProvider.contains("fablem")
        val isDesktopCnc = targetProvider.contains("cnc") || targetProvider.contains("netmirror") || targetProvider.contains("velvet") || targetProvider.contains("cobalt") || targetProvider.contains("solaris") || targetProvider.contains("fable")
        val edgeProvider = when {
            isMobileCnc -> "cncverse_mobile"
            isDesktopCnc -> "cncverse"
            targetProvider.contains("aura") -> "auracinema"
            else -> targetProvider
        }
        try {
            val payload = buildJsonObject {
                put("provider", edgeProvider)
                put("id", id)
                put("season", season)
                put("episode", episode)
            }.toString()

            val now = System.currentTimeMillis()
            val signature = HrslNative.signWorkerRequest(payload, now)

            val token = com.v1b3.hrsl.core.security.AuthManager.getSessionToken()
            val deviceId = com.v1b3.hrsl.core.security.AuthManager.getDeviceId()

            val reqBuilder = Request.Builder()
                .url("$EDGE_BASE/api/v1/pipeline/recipe")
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

            val (isSuccess, code, bodyStr) = httpClient.newCall(req).execute().use { resp ->
                Triple(resp.isSuccessful, resp.code, resp.body?.string())
            }
            if (!isSuccess || bodyStr.isNullOrBlank()) {
                Log.w(TAG, "Recipe fetch returned HTTP $code")
                return@withContext null
            }

            val root = json.parseToJsonElement(bodyStr).jsonObject
            val isEncrypted = root["encrypted"]?.jsonPrimitive?.booleanOrNull ?: false

            val decryptedJson = if (isEncrypted) {
                val iv = root["iv"]?.jsonPrimitive?.content ?: return@withContext null
                val encryptedPayload = root["payload"]?.jsonPrimitive?.content ?: return@withContext null
                RecipeCrypto.decryptPayload(iv, encryptedPayload)
            } else {
                root["data"]?.toString() ?: return@withContext null
            }

            Log.i(TAG, "Decrypted dynamic recipe for $provider ($id) in memory")
            json.decodeFromString<PipelineRecipe>(decryptedJson)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to fetch/decrypt edge recipe", e)
            null
        }
    }

    /**
     * Executes the recipe steps on the client's residential IP network connection.
     */
    suspend fun executeRecipe(recipe: PipelineRecipe): StreamItem? = withContext(Dispatchers.IO) {
        val extractedState = mutableMapOf<String, String>()
        var finalStreamUrl: String? = null

        if (recipe.provider == "auracinema") {
            val now = System.currentTimeMillis()
            val token = cachedAuraGuestToken
            if (token != null && now - cachedAuraTokenTime < 3600_000L) {
                extractedState["Authorization"] = token
            }
        }
        for (step in recipe.steps) {
            if (step.id == "step_auth" && extractedState.containsKey("Authorization")) {
                continue
            }
            try {
                var url = step.url
                extractedState.forEach { (k, v) ->
                    url = url.replace("{$k}", v)
                }

                val reqBuilder = Request.Builder().url(url)

                step.headers.forEach { (k, v) ->
                    var headerVal = v
                    extractedState.forEach { (stateKey, stateVal) ->
                        headerVal = headerVal.replace("{$stateKey}", stateVal)
                    }
                    reqBuilder.header(k, headerVal)
                }

                if (step.method.equals("POST", ignoreCase = true)) {
                    val bodyStr = step.body ?: ""
                    reqBuilder.post(bodyStr.toRequestBody("application/json".toMediaType()))
                } else {
                    reqBuilder.get()
                }

            var respBody = ""
            val respHeaders = mutableMapOf<String, String>()
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                respBody = resp.body?.string().orEmpty()
                resp.headers.names().forEach { name ->
                    respHeaders[name.lowercase()] = resp.headers[name].orEmpty()
                }
            }

            // Extract any tokens or stream URLs defined for this step
            val stepExtractions = recipe.extractions.filter { it.stepId == step.id }
            for (extraction in stepExtractions) {
                val extractedValue = if (extraction.target.startsWith("headers.")) {
                    val headerName = extraction.target.removePrefix("headers.").lowercase()
                    if (headerName.contains(".")) {
                        val rootHeader = headerName.substringBefore(".")
                        val subField = headerName.substringAfter(".")
                        val headerVal = respHeaders[rootHeader]
                        if (headerVal != null) {
                            extractJsonPath(headerVal, subField)
                        } else null
                    } else {
                        respHeaders[headerName]
                    }
                } else {
                    when (extraction.type) {
                        "json_path" -> extractJsonPath(respBody, extraction.target)
                        "regex" -> extractRegex(respBody, extraction.target)
                        else -> null
                    }
                }

                    if (!extractedValue.isNullOrBlank()) {
                        when (extraction.outputType) {
                            "STREAM_URL" -> {
                                finalStreamUrl = extractedValue
                                Log.i(TAG, "Extracted stream URL from step ${step.id}")
                            }
                            "AUTH_HEADER" -> {
                                val key = extraction.headerKey ?: "Authorization"
                                extractedState[key] = extractedValue
                            if (recipe.provider == "auracinema") {
                                cachedAuraGuestToken = extractedValue
                                cachedAuraTokenTime = System.currentTimeMillis()
                            }
                            }
                            "NEXT_URL" -> {
                                extractedState["next_url"] = extractedValue
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Error executing recipe step ${step.id}: ${e.message}")
            }
        }

        if (!finalStreamUrl.isNullOrBlank()) {
            val isM3u8 = finalStreamUrl.contains(".m3u8", ignoreCase = true)
            return@withContext StreamItem(
                url = finalStreamUrl,
                name = "${recipe.provider.uppercase()} Stream (Edge Recipe)",
                format = if (isM3u8) "M3U8" else "DASH",
                headers = recipe.playbackHeaders
            )
        }
        null
    }

    private fun extractJsonPath(jsonStr: String, path: String): String? {
        try {
            var current: JsonElement = json.parseToJsonElement(jsonStr)
            val parts = path.split(".")

            for (part in parts) {
                if (part.contains("[") && part.endsWith("]")) {
                    val field = part.substringBefore("[")
                    val idx = part.substringAfter("[").removeSuffix("]").toIntOrNull() ?: 0
                    if (field.isNotBlank()) {
                        current = current.jsonObject[field] ?: return null
                    }
                    current = current.jsonArray.getOrNull(idx) ?: return null
                } else {
                    current = current.jsonObject[part] ?: return null
                }
            }

            return current.jsonPrimitive.contentOrNull ?: current.toString().trim('"')
        } catch (_: Throwable) {
            return null
        }
    }

    private fun extractRegex(input: String, patternStr: String): String? {
        return try {
            val regex = Regex(patternStr)
            val match = regex.find(input)
            match?.groups?.get(1)?.value ?: match?.value
        } catch (_: Throwable) {
            null
        }
    }
}
