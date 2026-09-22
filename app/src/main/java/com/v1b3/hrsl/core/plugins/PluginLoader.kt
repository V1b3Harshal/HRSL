package com.v1b3.hrsl.core.plugins

import android.content.Context
import android.os.Build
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
import dalvik.system.InMemoryDexClassLoader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream

object PluginLoader {
    private const val TAG = "HRSL-PluginLoader"
    private const val ASSET_DIR = "hrsl_plugins"

    private val json = Json { ignoreUnknownKeys = true }
    val loadedProviders = mutableStateListOf<MainAPI>()
    var selectedProvider by mutableStateOf<MainAPI?>(null)
    @Volatile
    private var isLoading = false
    private val lock = Any()

    fun loadAll(context: Context) {
        synchronized(lock) {
            if (isLoading || loadedProviders.isNotEmpty()) return
            isLoading = true
        }
        try {
            // First wipe any legacy decrypted files from disk for zero-storage security
            wipeDecrypted(context)

        val am = context.assets
        val names = am.list(ASSET_DIR) ?: return

        for (name in names) {
            if (!name.endsWith(".enc")) continue

            try {
                val encBytes = am.open("$ASSET_DIR/$name").use { it.readBytes() }
                val decrypted = HrslNative.decryptAssetPlugin(encBytes)
                if (decrypted.isEmpty()) {
                    Log.e(TAG, "Failed to decrypt plugin: $name (Tampered or invalid key)")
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
                                while (zis.read(buf).also { len = it } != -1) {
                                    bos.write(buf, 0, len)
                                }
                                val dexBytes = bos.toByteArray()
                                val byteBuffer = ByteBuffer.allocateDirect(dexBytes.size)
                                byteBuffer.put(dexBytes)
                                byteBuffer.rewind()
                                dexBuffers.add(byteBuffer)
                                dexBytes.fill(0) // Wipe plaintext DEX bytes from Java heap immediately
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
                decrypted.fill(0) // Wipe decrypted ZIP payload from heap memory

                if (dexBuffers.isEmpty()) {
                    Log.e(TAG, "No DEX bytecode found in decrypted payload for $name")
                    continue
                }

                // Construct In-Memory ClassLoader directly from RAM buffer
                val loader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    InMemoryDexClassLoader(dexBuffers.toTypedArray(), context.classLoader)
                } else {
                    InMemoryDexClassLoader(dexBuffers.first(), context.classLoader)
                }

                var className: String? = null
                if (!manifestJson.isNullOrBlank()) {
                    val root = json.parseToJsonElement(manifestJson).jsonObject
                    className = root["pluginClassName"]?.jsonPrimitive?.content
                }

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
                        else -> {
                            Log.w(TAG, "Class $className is neither Plugin nor BasePlugin: ${instance?.javaClass?.name}")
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
                }

                // Anti-frida-dexdump: Erase the entire DEX header prefix (magic `dex\n035\0`, checksum, SHA-1 signature, size)
                // in the backing direct buffer. Now that ART has fully initialized class structures and plugin definitions,
                // zeroing the magic signature and checksum completely blinds memory dumpers (frida-dexdump, native memory scanners)
                // while leaving runtime method execution untouched.
                for (buf in dexBuffers) {
                    try {
                        for (i in 0 until minOf(40, buf.capacity())) {
                            buf.put(i, 0.toByte())
                        }
                    } catch (_: Throwable) {}
                }
                dexBuffers.clear()
            } catch (e: Throwable) {
                Log.e(TAG, "Error loading in-memory plugin $name", e)
            }
        }

        // Gather all providers registered into APIHolder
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
            if (com.v1b3.hrsl.BuildConfig.ENABLE_DEV_LOGGING) Log.d(TAG, "All in-memory providers initialized successfully (${distinct.size} active)")
        } finally {
            synchronized(lock) {
                isLoading = false
            }
        }
    }

    fun getProvider(name: String): MainAPI? {
        return loadedProviders.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: APIHolder.allProviders.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    fun ensureDecrypted(context: Context) {
        if (loadedProviders.isEmpty() && !isLoading) {
            Log.i(TAG, "Providers not initialized in memory — scheduling background load")
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                loadAll(context)
            }
        }
    }

    fun wipeDecrypted(context: Context) {
        try {
            val dest = File(context.filesDir, "plugins")
            if (dest.exists()) {
                dest.deleteRecursively()
                Log.i(TAG, "Purged legacy decrypted plugins from disk")
            }
        } catch (_: Throwable) {}
    }
}
