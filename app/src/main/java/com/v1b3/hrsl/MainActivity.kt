package com.v1b3.hrsl

import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import androidx.lifecycle.lifecycleScope
import com.v1b3.hrsl.ui.player.Media3PlayerSurface
import com.v1b3.hrsl.core.security.AuthManager
import com.v1b3.hrsl.ui.screens.*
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

        // Enforce runtime security integrity inside MainActivity
        if (!com.v1b3.hrsl.core.security.AppIntegrityGuard.isAppSecure(this)) {
            Log.e(TAG, "SECURITY VIOLATION: Tampered environment detected in MainActivity")
            android.os.Process.killProcess(android.os.Process.myPid())
            kotlin.system.exitProcess(1)
        }

        // Initialize Edge Authentication Manager
        AuthManager.init(this)
        handleAuthDeepLink(intent)

        setContent {
            HRSLTheme {
                val authState by AuthManager.authState.collectAsState()

                when (val state = authState) {
                    is AuthManager.AuthState.Loading -> {
                        AuthLoadingScreen()
                    }
                    is AuthManager.AuthState.Unauthenticated -> {
                        ActivationScreen(
                            onActivated = {
                                lifecycleScope.launch(Dispatchers.IO) {
                                    PluginLoader.loadAll(this@MainActivity)
                                }
                            }
                        )
                    }
                    is AuthManager.AuthState.Banned -> {
                        BannedScreen(reason = state.reason)
                    }
                    is AuthManager.AuthState.Error -> {
                        AuthErrorScreen(
                            message = state.message,
                            onRetry = {
                                lifecycleScope.launch {
                                    AuthManager.checkAuth(this@MainActivity)
                                }
                            }
                        )
                    }
                    is AuthManager.AuthState.Authenticated -> {
                        LaunchedEffect(Unit) {
                            withContext(Dispatchers.IO) {
                                PluginLoader.loadAll(this@MainActivity)
                            }
                        }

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
                            savedStateHandle = backStackEntry.savedStateHandle,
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

                        var lastPlayedProvider by remember { mutableStateOf(providerName) }
                        var lastPlayedSeason by remember { mutableIntStateOf(season) }
                        var lastPlayedEpisode by remember { mutableIntStateOf(episode) }

                        DisposableEffect(Unit) {
                            val origOrientation = requestedOrientation
                            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                            onDispose {
                                requestedOrientation = origOrientation
                                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                                navController.previousBackStackEntry?.savedStateHandle?.let { handle ->
                                    handle["last_played_provider"] = lastPlayedProvider
                                    if (lastPlayedSeason > 0) handle["last_played_season"] = lastPlayedSeason
                                    if (lastPlayedEpisode > 0) handle["last_played_episode"] = lastPlayedEpisode
                                }
                            }
                        }
                        var streamList by remember { mutableStateOf<List<StreamItem>>(emptyList()) }
                        var subtitleList by remember { mutableStateOf<List<com.v1b3.hrsl.core.model.SubtitleTrackItem>>(emptyList()) }
                        var isLoading by remember { mutableStateOf(true) }
                        LaunchedEffect(providerName, data, season, episode) {
                            isLoading = true
                            withContext(Dispatchers.IO) {
                                try {
                    // 1. Fast-Path: Check Cloudflare Edge Cache
                    val cached = EdgeCacheClient.resolveFromEdge(providerName, data, season, episode, title = title)
                    if (!cached.isNullOrEmpty()) {
                                        streamList = cached
                                        isLoading = false
                                        return@withContext
                                    }

                                    // 2. Dynamic Edge Recipe (Encrypted edge recipe executed on client residential IP)
                                    val recipeStream = com.v1b3.hrsl.core.pipeline.RecipeExecutor.resolveViaRecipe(providerName, data, season, episode)
                                    if (recipeStream != null) {
                                        streamList = listOf(recipeStream)
                                        isLoading = false
                                        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                                            EdgeCacheClient.seedToEdge(
                                                provider = providerName,
                                                id = data,
                                                season = season,
                                                episode = episode,
                                                streamUrl = recipeStream.url,
                                                headers = recipeStream.headers
                                            )
                                        }
                                        return@withContext
                                    }

                                    // 3. Fallback: Execute verified in-memory provider extraction
                                    PluginLoader.ensureDecrypted(this@MainActivity)
                                    val provider = PluginLoader.getProvider(providerName)
                                    if (provider != null) {
                                        val resolved = mutableListOf<StreamItem>()
                                        var seeded = false
                                        val sanitizedData = try {
                                            var d = data
                                            val isAuraCinema = providerName.contains("Aura", ignoreCase = true)
                                            if (isAuraCinema && !d.contains("|")) {
                                                val sNum = if (season > 0) season else 1
                                                val eNum = if (episode > 0) episode else 1
                                                d = "$d|$sNum|$eNum"
                                            }
                                            if (d.startsWith("{") && !d.contains("\"title\"")) {
                                                val root = org.json.JSONObject(d)
                                                root.put("title", title)
                                                root.toString()
                                            } else {
                                                d
                                            }
                                        } catch (_: Throwable) {
                                            data
                                        }

                                        Log.i(TAG, "Resolving stream via provider: $providerName with data: $sanitizedData")
                                        val prioritizeStreams: (List<StreamItem>) -> List<StreamItem> = { list ->
                                            com.v1b3.hrsl.core.player.CrossProviderResolver.prioritizeStreamList(list)
                                        }

                                        val capturedSubs = mutableListOf<com.v1b3.hrsl.core.model.SubtitleTrackItem>()
                                        provider.loadLinks(
                                            data = sanitizedData,
                                            isCasting = false,
                                            subtitleCallback = { sub ->
                                                try {
                                                    val sUrl = sub.url
                                                    if (!sUrl.isNullOrBlank()) {
                                                        val sLang = sub.lang ?: "Subtitle"
                                                        val sHeaders = sub.headers ?: emptyMap()
                                                        val trackItem = com.v1b3.hrsl.core.model.SubtitleTrackItem(sLang, sUrl, sHeaders)
                                                        if (capturedSubs.none { it.url == sUrl }) {
                                                            capturedSubs.add(trackItem)
                                                            subtitleList = capturedSubs.toList()
                                                            Log.i(TAG, "Captured provider subtitle: $sLang -> $sUrl")
                                                        }
                                                    }
                                                } catch (e: Throwable) {
                                                    Log.w(TAG, "Error handling subtitle: ${e.message}")
                                                }
                                            }
                                        ) { link ->
                                            val streamUrl = link.url ?: ""
                                            if (streamUrl.isNotBlank()) {
                                                val isGoogle = streamUrl.contains("googleusercontent", ignoreCase = true) ||
                                                               streamUrl.contains("drive.google.com", ignoreCase = true)
                                                val mergedHeaders = (link.headers ?: emptyMap()).toMutableMap()
                                                val ref = link.referer
                                                if (!isGoogle && !ref.isNullOrBlank()) {
                                                    mergedHeaders["Referer"] = ref
                                                    mergedHeaders["referer"] = ref
                                                }
                                                if (isGoogle) {
                                                    mergedHeaders.remove("Referer")
                                                    mergedHeaders.remove("referer")
                                                    mergedHeaders.remove("Cookie")
                                                    mergedHeaders.remove("cookie")
                                                    mergedHeaders["Accept-Encoding"] = "identity"
                                                }
                                                if (!mergedHeaders.containsKey("User-Agent") && !mergedHeaders.containsKey("user-agent")) {
                                                    mergedHeaders["User-Agent"] = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                                                }
                        val rawName = link.name ?: "Server"
                        val cleanName = if (season == 0 && episode == 0) {
                            rawName.replace(Regex("(?i)\\bS0+E0+\\b"), "")
                                   .replace(Regex("(?i)\\bS0+\\b"), "")
                                   .replace(Regex("(?i)\\bE0+\\b"), "")
                                   .replace(Regex("\\s{2,}"), " ")
                                   .trim()
                        } else rawName

                        val stream = StreamItem(
                            name = cleanName.ifBlank { "Server" },
                            url = streamUrl,
                            quality = link.quality.toString(),
                            format = link.type?.name ?: "M3U8",
                            headers = mergedHeaders,
                            provider = providerName
                        )
                                                if (resolved.none { it.url == stream.url }) {
                                                    resolved.add(stream)
                                                    // Instant Start: the millisecond the first reliable CDN stream resolves, start playback immediately
                                                    val isReliableCdn = stream.url.contains("cloudflarestorage.com", ignoreCase = true) ||
                                                                        stream.url.contains("workers.dev", ignoreCase = true) ||
                                                        stream.url.contains("hprime.xyz", ignoreCase = true) ||
                                                                        stream.url.contains(".m3u8", ignoreCase = true) ||
                                                                        stream.url.contains("hakunaymatata.com", ignoreCase = true) ||
                                                                        stream.url.contains(".mpd", ignoreCase = true) ||
                                                                        stream.url.contains("fast", ignoreCase = true) ||
                                                                        stream.url.contains("fsl", ignoreCase = true) ||
                                                                        stream.url.contains("hubcloud", ignoreCase = true) ||
                                                                        stream.url.contains("googleusercontent", ignoreCase = true)
                                                    val q = stream.quality?.filter { it.isDigit() }?.toIntOrNull()
                                                        ?: Regex("(\\d{3,4})p?").find(stream.name ?: "")?.groupValues?.get(1)?.toIntOrNull()
                                                        ?: 0
                                                    val is4k = (stream.name ?: "").contains("4k", ignoreCase = true) || q > 1080
                                                    val isStandardPlayable = !is4k || resolved.size >= 3
                                                    if (isLoading && isReliableCdn && isStandardPlayable) {
                                                        val sorted = prioritizeStreams(resolved)
                                                        streamList = sorted
                                                        isLoading = false
                                                    }
                                                }
                                            }
                                        }
                                        Log.i(TAG, "Finished provider.loadLinks for $providerName. Total links resolved: ${resolved.size}")
                                        if (resolved.isNotEmpty()) {
                                            val sorted = prioritizeStreams(resolved)
                                            streamList = sorted
                                            isLoading = false
                                            val primary = sorted.first()
                        if (!seeded) {
                            seeded = true
                            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                                EdgeCacheClient.seedToEdge(
                                    provider = providerName,
                                    id = data,
                                    season = season,
                                    episode = episode,
                                    streamUrl = primary.url,
                                    headers = primary.headers
                                )
                            }
                        }
                    } else {
                        Log.i(TAG, "Provider '$providerName' yielded 0 streams for '$title'. Initiating failover...")
                        val alternatives = com.v1b3.hrsl.core.player.CrossProviderResolver.discoverAlternativeProviders(
                            title = title,
                            currentProvider = providerName,
                            isMovie = (season == 0 && episode == 0)
                        )
                        for (alt in alternatives) {
                            if (com.v1b3.hrsl.core.providers.ProviderRegistry.isProviderMatch(alt.providerName, providerName)) continue
                            val altStreams = com.v1b3.hrsl.core.player.CrossProviderResolver.resolveStreamsForDiscoveredProvider(
                                discovered = alt,
                                title = title,
                                season = season,
                                episode = episode
                            )
                            if (altStreams.isNotEmpty()) {
                                streamList = prioritizeStreams(altStreams)
                                lastPlayedProvider = alt.providerName
                                Log.i(TAG, "Seamlessly hot-swapped to fallback server: ${alt.displayName}")
                                break
                            }
                        }
                    }
                } else {
                    Log.e(TAG, "Provider '$providerName' not found!")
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
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = "No streams uploaded on ${com.v1b3.hrsl.core.providers.ProviderRegistry.getDisplayName(providerName)}",
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = "This title is upcoming or unreleased on this server.\nPlease try another server from the details page.",
                                        color = Color.LightGray,
                                        fontSize = 12.sp,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 32.dp)
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                            Button(
                                onClick = {
                                    lifecycleScope.launch(Dispatchers.IO) {
                                        val alt = com.v1b3.hrsl.core.player.CrossProviderResolver.discoverAlternativeProviders(
                                            title = title,
                                            currentProvider = providerName,
                                            isMovie = (season == 0 && episode == 0)
                                        ).firstOrNull()
                                        withContext(Dispatchers.Main) {
                                            if (alt != null) {
                                                navController.previousBackStackEntry?.savedStateHandle?.set("last_played_provider", alt.providerName)
                                            }
                                            navController.popBackStack()
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Switch to Alternate Server")
                            }
                        }
                    }
                        } else {
                            Media3PlayerSurface(
                                streams = streamList,
                                title = title,
                                season = season,
                                episode = episode,
                                currentProvider = providerName,
                                providerSubtitles = subtitleList,
                                onProviderChanged = { newProvider ->
                                    lastPlayedProvider = newProvider
                                },
                                onBack = { playedProvider, playedSeason, playedEpisode ->
                                    lastPlayedProvider = playedProvider
                                    lastPlayedSeason = playedSeason
                                    lastPlayedEpisode = playedEpisode
                                    navController.previousBackStackEntry?.savedStateHandle?.let { handle ->
                                        handle["last_played_provider"] = playedProvider
                                        if (playedSeason > 0) handle["last_played_season"] = playedSeason
                                        if (playedEpisode > 0) handle["last_played_episode"] = playedEpisode
                                    }
                                    navController.popBackStack()
                                }
                            )
                        }
                    }
                    }
                }
            }
        }
    }
}

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAuthDeepLink(intent)
    }

    private fun handleAuthDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "hrsl" && uri.host == "auth-callback" && (uri.path.isNullOrEmpty() || uri.path == "/")) {
            if (AuthManager.isAuthenticated()) {
                intent.data = null
                return
            }

            val token = uri.getQueryParameter("__clerk_token")
                ?: uri.getQueryParameter("__clerk_ticket")
                ?: uri.getQueryParameter("token")
                ?: uri.getQueryParameter("session_token")
                ?: uri.getQueryParameter("ticket")
            val rawRef = uri.getQueryParameter("ref")
            val referral = if (!rawRef.isNullOrBlank() && rawRef.length <= 64 && rawRef.all { it.isLetterOrDigit() || it == '-' || it == '_' }) rawRef else null

            val isValidTokenFormat = !token.isNullOrBlank() && token.length in 16..2048
            if (isValidTokenFormat) {
                intent.data = null
                setIntent(Intent(this, MainActivity::class.java))

                lifecycleScope.launch {
                    val res = AuthManager.exchangeClerk(this@MainActivity, token!!, referral)
                    if (res is AuthManager.ActivationResult.Success) {
                        withContext(Dispatchers.IO) {
                            PluginLoader.loadAll(this@MainActivity)
                        }
                    }
                }
            }
        }
    }
}
