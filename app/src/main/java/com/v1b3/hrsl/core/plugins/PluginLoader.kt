package com.v1b3.hrsl.core.plugins

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.Plugin
import com.v1b3.hrsl.core.native.HrslNative
import dalvik.system.PathClassLoader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

object PluginLoader {
    private const val TAG = "HRSL-PluginLoader"
    private const val ASSET_DIR = "hrsl_plugins"

    private val json = Json { ignoreUnknownKeys = true }
    val loadedProviders = mutableStateListOf<MainAPI>()
    var selectedProvider by mutableStateOf<MainAPI?>(null)

    fun loadAll(context: Context) {
        val dest = File(context.filesDir, "plugins")
        if (!dest.exists()) dest.mkdirs()

        val am = context.assets
        val names = am.list(ASSET_DIR) ?: return

        for (name in names) {
            if (!name.endsWith(".enc")) continue
            val targetName = name.removeSuffix(".enc") + ".cs3"
            val targetFile = File(dest, targetName)

            try {
                am.open("$ASSET_DIR/$name").use { input ->
                    val encBytes = input.readBytes()
                    val decrypted = HrslNative.decryptAssetPlugin(encBytes)
                    if (decrypted.isEmpty()) {
                        Log.e(TAG, "Failed to decrypt plugin: $name")
                        return@use
                    }

                    if (!targetFile.exists() || targetFile.length() != decrypted.size.toLong()) {
                        targetFile.setWritable(true, true)
                        targetFile.writeBytes(decrypted)
                        targetFile.setReadOnly()
                        Log.i(TAG, "Extracted decrypted plugin: $targetName")
                    } else {
                        targetFile.setReadOnly()
                    }
                }

                // Load plugin bytecode via PathClassLoader
                val loader = PathClassLoader(targetFile.absolutePath, context.classLoader)
                val manifestStream = loader.getResourceAsStream("manifest.json")
                if (manifestStream != null) {
                    val manifestText = manifestStream.bufferedReader().use { it.readText() }
                    val root = json.parseToJsonElement(manifestText).jsonObject
                    val className = root["pluginClassName"]?.jsonPrimitive?.content

                    if (!className.isNullOrBlank()) {
                        val pluginClass = loader.loadClass(className)
                        val plugin = pluginClass.getDeclaredConstructor().newInstance() as? Plugin
                        if (plugin != null) {
                            plugin.load(context)
                            Log.i(TAG, "Successfully initialized plugin: $className")
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Error loading plugin $name", e)
            }
        }

        // Gather all providers registered into APIHolder
        loadedProviders.clear()
        val distinct = APIHolder.allProviders.distinctBy { it.name }
        loadedProviders.addAll(distinct)

        if (selectedProvider == null && loadedProviders.isNotEmpty()) {
            selectedProvider = loadedProviders.firstOrNull { it.name.contains("Netflix", ignoreCase = true) }
                ?: loadedProviders.first()
        }
        Log.i(TAG, "All plugins loaded. Active providers: ${loadedProviders.map { it.name }}")
    }

    fun getProvider(name: String): MainAPI? {
        return loadedProviders.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: APIHolder.allProviders.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    fun wipeDecrypted(context: Context) {
        val dest = File(context.filesDir, "plugins")
        if (!dest.exists()) return
        dest.listFiles()?.forEach { file ->
            if (file.name.endsWith(".cs3")) {
                file.setWritable(true, true)
                file.delete()
                Log.i(TAG, "Purged decrypted plugin from disk: ${file.name}")
            }
        }
    }
}
