package com.v1b3.hrsl

import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lagradost.api.setContext
import com.v1b3.hrsl.core.cache.EdgeCacheClient
import com.v1b3.hrsl.core.model.StreamItem
import com.v1b3.hrsl.core.plugins.PluginLoader
import com.v1b3.hrsl.ui.navigation.Screen
import com.v1b3.hrsl.ui.player.Media3PlayerSurface
import com.v1b3.hrsl.ui.screens.DetailsScreen
import com.v1b3.hrsl.ui.screens.HomeScreen
import com.v1b3.hrsl.ui.screens.SearchScreen
import com.v1b3.hrsl.ui.theme.HRSLTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    companion object {
        private const val TAG = "HRSL-MainActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Set global context for CloudStream API and plugins
        setContext(this)
        com.lagradost.cloudstream3.CommonActivity.setActivity(this)

        // Load encrypted plugins in-memory via native Rust core
        PluginLoader.loadAll(this)

        setContent {
            HRSLTheme {
                val navController = rememberNavController()

                NavHost(
                    navController = navController,
                    startDestination = Screen.Home.route,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    composable(Screen.Home.route) {
                        HomeScreen(
                            onNavigateToDetails = { provider, url ->
                                val encodedUrl = Uri.encode(url)
                                navController.navigate("details/$provider/$encodedUrl")
                            },
                            onNavigateToSearch = {
                                navController.navigate(Screen.Search.route)
                            },
                            onPlayFeatured = { provider, data, title ->
                                val encodedTitle = Uri.encode(title)
                                val encodedData = Uri.encode(data)
                                navController.navigate("player/$provider/$encodedData/$encodedTitle/0/0")
                            }
                        )
                    }

                    composable(Screen.Search.route) {
                        SearchScreen(
                            onNavigateToDetails = { provider, url ->
                                val encodedUrl = Uri.encode(url)
                                navController.navigate("details/$provider/$encodedUrl")
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(
                        route = "details/{provider}/{url}",
                        arguments = listOf(
                            navArgument("provider") { type = NavType.StringType },
                            navArgument("url") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val provider = backStackEntry.arguments?.getString("provider") ?: ""
                        val encodedUrl = backStackEntry.arguments?.getString("url") ?: ""
                        val url = Uri.decode(encodedUrl)

                        DetailsScreen(
                            providerName = provider,
                            url = url,
                            onPlay = { p, data, title, season, episode ->
                                val encTitle = Uri.encode(title)
                                val encData = Uri.encode(data)
                                navController.navigate("player/$p/$encData/$encTitle/$season/$episode")
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(
                        route = "player/{provider}/{data}/{title}/{season}/{episode}",
                        arguments = listOf(
                            navArgument("provider") { type = NavType.StringType },
                            navArgument("data") { type = NavType.StringType },
                            navArgument("title") { type = NavType.StringType },
                            navArgument("season") { type = NavType.IntType; defaultValue = 0 },
                            navArgument("episode") { type = NavType.IntType; defaultValue = 0 }
                        )
                    ) { backStackEntry ->
                        val providerName = backStackEntry.arguments?.getString("provider") ?: ""
                        val encData = backStackEntry.arguments?.getString("data") ?: ""
                        val data = Uri.decode(encData)
                        val encTitle = backStackEntry.arguments?.getString("title") ?: "Video"
                        val title = Uri.decode(encTitle)
                        val season = backStackEntry.arguments?.getInt("season") ?: 0
                        val episode = backStackEntry.arguments?.getInt("episode") ?: 0

                        DisposableEffect(Unit) {
                            val origOrientation = requestedOrientation
                            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            onDispose {
                                requestedOrientation = origOrientation
                            }
                        }
                        var streamList by remember { mutableStateOf<List<StreamItem>>(emptyList()) }
                        var isLoading by remember { mutableStateOf(true) }

                        LaunchedEffect(providerName, data, season, episode) {
                            isLoading = true
                            withContext(Dispatchers.IO) {
                                try {
                                    // 1. Fast-Path: Check Cloudflare KV Edge Cache
                                    val cached = EdgeCacheClient.resolveFromEdge(providerName, data, season, episode)
                                    if (!cached.isNullOrEmpty()) {
                                        streamList = cached
                                        isLoading = false
                                        return@withContext
                                    }

                                    // 2. Cache Miss: Execute verified native provider extraction
                                    PluginLoader.ensureDecrypted(this@MainActivity)
                                    val provider = PluginLoader.getProvider(providerName)
                                    if (provider != null) {
                                        val resolved = mutableListOf<StreamItem>()
                                        var seeded = false
                                        val sanitizedData = try {
                                            if (data.startsWith("{") && !data.contains("\"title\"")) {
                                                val root = org.json.JSONObject(data)
                                                root.put("title", title)
                                                root.toString()
                                            } else {
                                                data
                                            }
                                        } catch (_: Throwable) {
                                            data
                                        }

                                        provider.loadLinks(
                                            data = sanitizedData,
                                            isCasting = false,
                                            subtitleCallback = {}
                                        ) { link ->
                                            if (link.url.isNotBlank()) {
                                                Log.i(TAG, "DEBUG LINK: url=${link.url} referer=${link.referer} headers=${link.headers}")
                                                val mergedHeaders = link.headers.toMutableMap()
                                                if (link.referer.isNotBlank()) {
                                                    mergedHeaders["Referer"] = link.referer
                                                    mergedHeaders["referer"] = link.referer
                                                }
                                                if (!mergedHeaders.containsKey("User-Agent") && !mergedHeaders.containsKey("user-agent")) {
                                                    mergedHeaders["User-Agent"] = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                                                }
                                                val stream = StreamItem(
                                                    name = link.name,
                                                    url = link.url,
                                                    quality = link.quality.toString(),
                                                    format = link.type.name,
                                                    headers = mergedHeaders
                                                )
                                                if (resolved.none { it.url == stream.url }) {
                                                    resolved.add(stream)
                                                    streamList = resolved.toList()
                                                    isLoading = false
                                                }

                                                // 3. Seed only the primary (first) link to Cloudflare KV Edge Cache
                                                if (!seeded) {
                                                    seeded = true
                                                    kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                                                        EdgeCacheClient.seedToEdge(
                                                            provider = providerName,
                                                            id = data,
                                                            season = season,
                                                            episode = episode,
                                                            streamUrl = link.url,
                                                            headers = mergedHeaders
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } catch (e: Throwable) {
                                    Log.e(TAG, "Failed to resolve stream for $data", e)
                                }
                                isLoading = false
                            }
                        }

                        if (isLoading) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            }
                        } else if (streamList.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No stream links resolved for this title",
                                    color = Color.White
                                )
                            }
                        } else {
                            Media3PlayerSurface(
                                streams = streamList,
                                title = title,
                                season = season,
                                episode = episode,
                                onBack = { navController.popBackStack() }
                            )
                        }
                    }
                }
            }
        }
    }
}
