package com.v1b3.hrsl.core.plugins

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.v1b3.hrsl.core.native.HrslNative
import com.v1b3.hrsl.core.security.AuthManager
import com.v1b3.hrsl.core.security.EdgeSecurityConfig
import dalvik.system.InMemoryDexClassLoader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Pure Shell Dynamic Plugin Loader:
 * The shipped APK contains ZERO plugins, ZERO provider scrapers, and ZERO bytecode.
 * On authenticated launch:
 * 1. Downloads encrypted plugin bytecode OTA from Cloudflare Worker (/api/v1/plugins/sync).
 * 2. Caches encrypted payloads in isolated app vault (context.noBackupFilesDir).
 * 3. Decrypts purely in RAM via native Rust core (HrslNative.decryptAssetPlugin).
 * 4. Loads DEX into runtime via InMemoryDexClassLoader.
 * 5. Zero unencrypted bytes ever touch disk.
 */
object PluginLoader {
    private const val TAG = "HRSL-PluginLoader"
    private const val VAULT_DIR = "hrsl_vault"

    private val json = Json { ignoreUnknownKeys = true }
    val loadedProviders = mutableStateListOf<MainAPI>()
    var selectedProvider by mutableStateOf<MainAPI?>(null)
    @Volatile
    private var isLoading = false
    private val lock = Any()

    private val httpClient = EdgeSecurityConfig.createPinnedClient(
        connectTimeoutSec = 10,
        readTimeoutSec = 20
    )

    fun loadAll(context: Context) {
        synchronized(lock) {
            if (isLoading || loadedProviders.isNotEmpty()) return
            isLoading = true
        }

        try {
            wipeDecrypted(context)

            // 1. Fetch encrypted plugins OTA or read from encrypted private vault
            val encryptedPlugins = loadEncryptedPluginPayloads(context)

            for ((name, encBytes) in encryptedPlugins) {
                try {
                    val decrypted = HrslNative.decryptAssetPlugin(encBytes)
                    if (decrypted.isEmpty()) {
                        Log.e(TAG, "Failed to decrypt plugin: $name")
                        continue
                    }

                    // In-Memory extraction: Zero bytes written to disk
                    var manifestJson: String? = null
                    val dexBuffers = mutableListOf<ByteBuffer>()

                    ZipInputStream(ByteArrayInputStream(decrypted)).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                if (entry.name == "manifest.json" || entry.name.endsWith("/manifest.json")) {
                                    manifestJson = zis.bufferedReader(Charsets.UTF_8).readText()
                                } else if (entry.name.endsWith(".dex")) {
                                    val bos = ByteArrayOutputStream()
                                    val buf = ByteArray(8192)
                                    var len: Int
                                    while (zis.read(buf).also { len = it } > 0) {
                                        bos.write(buf, 0, len)
                                    }
                                    dexBuffers.add(ByteBuffer.wrap(bos.toByteArray()))
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }

                    if (manifestJson == null) {
                        continue
                    }
                    if (dexBuffers.isEmpty()) {
                        continue
                    }

                    // Direct execution via InMemoryDexClassLoader
                    val loader = InMemoryDexClassLoader(
                        dexBuffers.toTypedArray(),
                        context.classLoader
                    )

                    val root = json.parseToJsonElement(manifestJson).jsonObject
                    val className = root["pluginClassName"]?.jsonPrimitive?.content
                    if (!className.isNullOrBlank()) {
                        val pluginClass = loader.loadClass(className)
                        val instance = pluginClass.getDeclaredConstructor().newInstance()
                        when (instance) {
                            is Plugin -> {
                                instance.load(context)
                                if (com.v1b3.hrsl.BuildConfig.ENABLE_DEV_LOGGING) Log.d(TAG, "Loaded plugin")
                            }
                            is BasePlugin -> {
                                instance.load()
                                if (com.v1b3.hrsl.BuildConfig.ENABLE_DEV_LOGGING) Log.d(TAG, "Loaded base plugin")
                            }
                        }
                    }

                    // Mute any embedded donation popups from third-party extensions
                    try {
                        val dmClass = loader.loadClass("com.phisher98.donation.DonationManager")
                        val isDialogShowingField = dmClass.getDeclaredField("isDialogShowing")
                        isDialogShowingField.isAccessible = true
                        isDialogShowingField.setBoolean(null, true)
                    } catch (_: Throwable) {}
                    try {
                        val dmClass2 = loader.loadClass("com.cncverse.donation.DonationManager")
                        val cooldownField = dmClass2.getDeclaredField("cooldownHours")
                        cooldownField.isAccessible = true
                        cooldownField.setInt(null, Int.MAX_VALUE)
                    } catch (_: Throwable) {}

                    // Anti-frida-dexdump: Erase entire DEX header prefix and clear byte arrays
                    for (dexBuf in dexBuffers) {
                        try {
                            if (dexBuf.hasArray()) {
                                val arr = dexBuf.array()
                                arr.fill(0.toByte(), 0, minOf(112, arr.size))
                            }
                            if (dexBuf.isDirect) {
                                dexBuf.position(0)
                                dexBuf.put(ByteArray(112))
                            }
                        } catch (_: Throwable) {}
                    }
                    dexBuffers.clear()
                    decrypted.fill(0.toByte())
                } catch (e: Throwable) {
                    Log.e(TAG, "Failed in-memory initialization of $name: ${e.message}", e)
                }
            }

            // Gather all providers registered in APIHolder
            val distinct = APIHolder.allProviders.distinctBy { it.name }
            val updateBlock = Runnable {
                loadedProviders.clear()
                loadedProviders.addAll(distinct)

                if (selectedProvider == null && loadedProviders.isNotEmpty()) {
                    selectedProvider = loadedProviders.firstOrNull { it.name.contains("Netflix", ignoreCase = true) }
                        ?: loadedProviders.first()
                }
            }

            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                updateBlock.run()
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post(updateBlock)
            }
            if (com.v1b3.hrsl.BuildConfig.ENABLE_DEV_LOGGING) {
                Log.d(TAG, "All in-memory providers initialized successfully (${distinct.size} active)")
            }
        } finally {
            synchronized(lock) {
                isLoading = false
            }
        }
    }

    private fun loadEncryptedPluginPayloads(context: Context): Map<String, ByteArray> {
        val vaultDir = File(context.noBackupFilesDir, VAULT_DIR)
        if (!vaultDir.exists()) {
            vaultDir.mkdirs()
        }

        // 1. Try sync from Cloudflare Edge OTA
        val otaMap = fetchFromEdge(context)
        if (otaMap.isNotEmpty()) {
            // Save encrypted payloads to vault for offline resilience
            for ((k, bytes) in otaMap) {
                try {
                    File(vaultDir, k).writeBytes(bytes)
                } catch (_: Throwable) {}
            }
            return otaMap
        }

        // 2. Read existing encrypted vault files if network is offline
        val cachedFiles = vaultDir.listFiles { f -> f.name.endsWith(".enc") }.orEmpty()
        if (cachedFiles.isNotEmpty()) {
            val map = mutableMapOf<String, ByteArray>()
            for (f in cachedFiles) {
                try {
                    map[f.name] = f.readBytes()
                } catch (_: Throwable) {}
            }
            if (map.isNotEmpty()) return map
        }

        // 3. Fallback to asset directory if present during transition
        try {
            val am = context.assets
            val assetNames = am.list("hrsl_plugins").orEmpty()
            if (assetNames.isNotEmpty()) {
                val map = mutableMapOf<String, ByteArray>()
                for (n in assetNames) {
                    if (n.endsWith(".enc")) {
                        map[n] = am.open("hrsl_plugins/$n").use { it.readBytes() }
                    }
                }
                return map
            }
        } catch (_: Throwable) {}

        return emptyMap()
    }

    private fun fetchFromEdge(context: Context): Map<String, ByteArray> {
        return try {
            val token = AuthManager.getSessionToken(context) ?: return emptyMap()
            val now = System.currentTimeMillis()
            val bodyText = "{}"
            val signature = HrslNative.signWorkerRequest(bodyText, now)

            val req = Request.Builder()
                .url("https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/plugins/sync")
                .post(bodyText.toRequestBody("application/json".toMediaType()))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .header("X-App-Timestamp", now.toString())
                .header("X-App-Signature", signature)
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyMap()
                val bodyStr = resp.body.string()
                val root = JSONObject(bodyStr)
                val pluginsObj = root.optJSONObject("plugins") ?: return emptyMap()
                val result = mutableMapOf<String, ByteArray>()

                val keys = pluginsObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val b64 = pluginsObj.getString(k)
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    result[k] = bytes
                }
                result
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Edge plugin sync error: ${e.message}")
            emptyMap()
        }
    }

    fun getProvider(name: String): MainAPI? {
        return loadedProviders.firstOrNull { com.v1b3.hrsl.core.providers.ProviderRegistry.isProviderMatch(it.name, name) }
            ?: APIHolder.allProviders.firstOrNull { com.v1b3.hrsl.core.providers.ProviderRegistry.isProviderMatch(it.name, name) }
            ?: loadedProviders.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: APIHolder.allProviders.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    fun ensureDecrypted(context: Context) {
        if (loadedProviders.isEmpty() && !isLoading) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                loadAll(context)
            }
        }
    }

    fun wipeDecrypted(context: Context) {
        try {
            val cache = context.cacheDir
            cache.listFiles()?.forEach { file ->
                if (file.isDirectory && (file.name == "plugins" || file.name.contains("decrypted"))) {
                    file.deleteRecursively()
                }
            }
        } catch (_: Throwable) {}
    }
}
