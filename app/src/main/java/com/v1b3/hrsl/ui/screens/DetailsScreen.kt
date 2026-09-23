package com.v1b3.hrsl.ui.screens

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.SavedStateHandle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.v1b3.hrsl.core.player.CrossProviderResolver
import com.v1b3.hrsl.core.player.DiscoveredProvider
import com.v1b3.hrsl.core.plugins.PluginLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsScreen(
    providerName: String,
    url: String,
    savedStateHandle: SavedStateHandle? = null,
    onPlay: (provider: String, data: String, title: String, season: Int, episode: Int) -> Unit,
    onBack: () -> Unit
) {
    // Current Active Provider & Details URL - persisted across recomposition & back navigation
    var activeProviderName by rememberSaveable(url) { mutableStateOf(providerName) }
    var activeUrl by rememberSaveable(url) { mutableStateOf(url) }
    var selectedSeason by rememberSaveable(url) { mutableStateOf(1) }

    // In-memory cache of LoadResponse per provider for instantaneous server switching scoped to this media
    val providerDetailsCache = remember(url) { mutableMapOf<String, LoadResponse>() }

    var loadResponse by remember(url) {
        mutableStateOf(CrossProviderResolver.getCachedLoadResponse(activeProviderName, activeUrl))
    }
    var isLoading by remember(url) { mutableStateOf(loadResponse == null) }
    var isSwitchingServer by remember(url) { mutableStateOf(false) }
    var isBlocked by remember(url) { mutableStateOf(false) }

    // Alternative Providers discovery state (lifted to top level so it survives screen transitions)
    var isDiscoveringAlternatives by remember(url) { mutableStateOf(false) }
    var alternativeProviders by remember(url) {
        mutableStateOf<List<DiscoveredProvider>>(
            CrossProviderResolver.getCachedDiscovery(loadResponse?.name ?: "") ?: emptyList()
        )
    }

    val resolvedOriginProviderItem = remember(providerName, url, providerDetailsCache[providerName], loadResponse) {
        val originResp = providerDetailsCache[providerName]
            ?: (if (CrossProviderResolver.isProviderMatch(activeProviderName, providerName)) loadResponse else null)
        val originEpisodes = if (originResp is TvSeriesLoadResponse) originResp.episodes else emptyList()
        DiscoveredProvider(
            providerName = providerName,
            displayName = CrossProviderResolver.getDisplayName(providerName),
            brandColor = CrossProviderResolver.getBrandColor(providerName),
            detailsUrl = url,
            movieData = null,
            episodes = originEpisodes,
            isMovie = originResp is MovieLoadResponse,
            serverBadge = "ORIGIN SERVER · " + CrossProviderResolver.getServerQualityBadge(providerName),
            loadResponse = originResp
        )
    }

    val allAvailableProviders = remember(resolvedOriginProviderItem, alternativeProviders) {
        val list = mutableListOf(resolvedOriginProviderItem)
        alternativeProviders.forEach { alt ->
            if (!list.any { CrossProviderResolver.isProviderMatch(it.providerName, alt.providerName) }) {
                list.add(alt)
            }
        }
        list
    }

    // Observe played provider returned from Media3PlayerSurface
    LaunchedEffect(savedStateHandle) {
        savedStateHandle?.getStateFlow<String?>("last_played_provider", null)?.collect { lastPlayed ->
            if (!lastPlayed.isNullOrBlank()) {
                val lastSeason = savedStateHandle.get<Int>("last_played_season") ?: 0
                val lastEpisode = savedStateHandle.get<Int>("last_played_episode") ?: 0
                savedStateHandle.remove<String>("last_played_provider")
                savedStateHandle.remove<Int>("last_played_season")
                savedStateHandle.remove<Int>("last_played_episode")

                if (lastSeason > 0) {
                    selectedSeason = lastSeason
                }

                if (!CrossProviderResolver.isProviderMatch(activeProviderName, lastPlayed)) {
                    val currentTitle = loadResponse?.name ?: ""
                    val matchedProvider = allAvailableProviders.firstOrNull {
                        CrossProviderResolver.isProviderMatch(it.providerName, lastPlayed)
                    } ?: CrossProviderResolver.findDiscoveredProvider(currentTitle, lastPlayed)

                    if (matchedProvider != null) {
                        activeProviderName = matchedProvider.providerName
                        activeUrl = matchedProvider.detailsUrl
                        matchedProvider.loadResponse?.let { lr ->
                            providerDetailsCache[matchedProvider.providerName] = lr
                            CrossProviderResolver.cacheLoadResponse(matchedProvider.providerName, matchedProvider.detailsUrl, lr)
                            loadResponse = lr
                            isLoading = false
                            isSwitchingServer = false
                        }
                    } else {
                        activeProviderName = lastPlayed
                    }
                }
            }
        }
    }

    // Discover alternative providers in background for this title
    LaunchedEffect(loadResponse?.name) {
        val mediaTitle = loadResponse?.name
        if (!mediaTitle.isNullOrBlank()) {
            val isMovie = loadResponse is MovieLoadResponse || loadResponse?.type == com.lagradost.cloudstream3.TvType.Movie
            val cached = CrossProviderResolver.getCachedDiscovery(mediaTitle, isMovie)
            if (cached != null) {
                cached.forEach { dp ->
                    dp.loadResponse?.let { lr ->
                        providerDetailsCache[dp.providerName] = lr
                    }
                }
                alternativeProviders = cached
            } else if (alternativeProviders.isEmpty() && !isDiscoveringAlternatives) {
                isDiscoveringAlternatives = true
                try {
                    val results = CrossProviderResolver.discoverAlternativeProviders(
                        title = mediaTitle,
                        currentProvider = providerName,
                        isMovie = isMovie
                    )
                    results.forEach { dp ->
                        dp.loadResponse?.let { lr ->
                            providerDetailsCache[dp.providerName] = lr
                        }
                    }
                    alternativeProviders = results
                // Predictive Edge Pre-warm: pre-resolves both active and top alternative streams in background
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    try {
                        val sNum = if (isMovie) 0 else 1
                        val eNum = if (isMovie) 0 else 1

                        // 1. Pre-warm active provider for instant primary Play button playback
                        val originData = when (val resp = loadResponse) {
                            is TvSeriesLoadResponse -> resp.episodes.firstOrNull()?.data ?: activeUrl
                            else -> activeUrl
                        }
                        com.v1b3.hrsl.core.cache.EdgeCacheClient.resolveFromEdge(
                            provider = activeProviderName,
                            id = originData,
                            season = sNum,
                            episode = eNum,
                            title = mediaTitle
                        )

                        // 2. Pre-warm top alternative provider for zero-latency server switching
                        val bestAlt = results.firstOrNull {
                            !com.v1b3.hrsl.core.providers.ProviderRegistry.isProviderMatch(it.providerName, activeProviderName)
                        }
                        if (bestAlt != null) {
                            val targetData = bestAlt.getEpisodeData(1, 1) ?: bestAlt.detailsUrl
                            com.v1b3.hrsl.core.cache.EdgeCacheClient.resolveFromEdge(
                                provider = bestAlt.providerName,
                                id = targetData,
                                season = sNum,
                                episode = eNum,
                                title = mediaTitle
                            )
                        }
                    } catch (_: Throwable) {}
                }
                } catch (e: Throwable) {
                    Log.e("HRSL-DetailsScreen", "Failed discovering alternatives", e)
                } finally {
                    isDiscoveringAlternatives = false
                }
            }
        }
    }

    LaunchedEffect(activeProviderName, activeUrl) {
        if (providerDetailsCache.containsKey(activeProviderName)) {
            val cached = providerDetailsCache[activeProviderName]
            if (cached != null) {
                loadResponse = cached
                isLoading = false
                isSwitchingServer = false
                return@LaunchedEffect
            }
        }

        val globalCached = CrossProviderResolver.getCachedLoadResponse(activeProviderName, activeUrl)
        if (globalCached != null) {
            providerDetailsCache[activeProviderName] = globalCached
            loadResponse = globalCached
            isLoading = false
            isSwitchingServer = false
            return@LaunchedEffect
        }

        val p = PluginLoader.getProvider(activeProviderName)
        if (p == null) {
            isLoading = false
            isSwitchingServer = false
            return@LaunchedEffect
        }

        if (loadResponse == null) {
            isLoading = true
        } else {
            isSwitchingServer = true
        }

        withContext(Dispatchers.IO) {
            try {
                val fullUrl = if (!activeUrl.startsWith("http://") && !activeUrl.startsWith("https://") && !activeUrl.startsWith("{") && !activeUrl.startsWith("[")) {
                    val main = p.mainUrl.removeSuffix("/")
                    if (activeUrl.startsWith("/")) "$main$activeUrl" else "$main/$activeUrl"
                } else {
                    activeUrl
                }
                val raw = p.load(fullUrl)
                val isLegit = raw != null &&
                        com.v1b3.hrsl.core.filter.ContentFilter.isLegitLoadResponse(raw, activeProviderName)

                if (raw != null && !isLegit) {
                    if (activeProviderName == providerName) {
                        loadResponse = null
                        isBlocked = true
                    }
                } else if (raw != null) {
                    providerDetailsCache[activeProviderName] = raw
                    CrossProviderResolver.cacheLoadResponse(activeProviderName, activeUrl, raw)
                    loadResponse = raw
                    isBlocked = false
                } else {
                    Log.w("HRSL-DetailsScreen", "Failed to load from $activeProviderName for $fullUrl")
                    if (activeProviderName != providerName && providerDetailsCache.containsKey(providerName)) {
                        activeProviderName = providerName
                        activeUrl = url
                        loadResponse = providerDetailsCache[providerName]
                    } else if (activeProviderName == providerName) {
                        loadResponse = null
                    }
                }
            } catch (e: Throwable) {
                Log.e("HRSL-DetailsScreen", "Error loading details for $activeUrl", e)
                if (activeProviderName != providerName && providerDetailsCache.containsKey(providerName)) {
                    activeProviderName = providerName
                    activeUrl = url
                    loadResponse = providerDetailsCache[providerName]
                } else if (activeProviderName == providerName) {
                    loadResponse = null
                }
            }
            isLoading = false
            isSwitchingServer = false
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        } else if (isBlocked) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(text = "Content Restricted", style = MaterialTheme.typography.titleLarge, color = Color.White, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(text = "This title was blocked by content filters.", color = Color.Gray)
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = onBack) {
                        Text("Go Back")
                    }
                }
            }
        } else if (loadResponse == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "Failed to load media details", color = Color.White)
            }
        } else {
            val resp = loadResponse!!
            val allEpisodes = if (resp is TvSeriesLoadResponse) resp.episodes else emptyList()
            // Filter out non-streamable batch archives (.zip, .7z, .rar) so they never reach the video player
            val rawEpisodes = remember(resp, allEpisodes) {
                allEpisodes.filterNot { ep ->
                    val n = ep.name ?: ""
                    val d = ep.data
                    n.contains(".zip", ignoreCase = true) ||
                    n.contains(".7z", ignoreCase = true) ||
                    n.contains(".rar", ignoreCase = true) ||
                    n.contains(".tar", ignoreCase = true) ||
                    d.contains(".zip", ignoreCase = true) ||
                    d.contains(".7z", ignoreCase = true)
                }
            }
            val rawSeasons = remember(resp, rawEpisodes) {
                rawEpisodes.mapNotNull { it.season }.filter { it > 0 }.distinct().sorted()
            }

            // Accurate Movie vs TV classification (CNCVerse wraps movies in TvSeriesLoadResponse with 1 episode)
            val isMovie = resp.type == com.lagradost.cloudstream3.TvType.Movie
                    || resp.type == com.lagradost.cloudstream3.TvType.AnimeMovie
                    || resp is MovieLoadResponse
                    || (resp.type != com.lagradost.cloudstream3.TvType.TvSeries && resp.type != com.lagradost.cloudstream3.TvType.Anime && rawEpisodes.size <= 1 && rawSeasons.size <= 1)
            val isTv = !isMovie

            // Auto-adjust selectedSeason when seasons list updates
            LaunchedEffect(resp, rawSeasons) {
                if (rawSeasons.isNotEmpty() && !rawSeasons.contains(selectedSeason)) {
                    selectedSeason = rawSeasons.first()
                }
            }

            val episodes = if (isTv) rawEpisodes else emptyList()
            val seasons = if (isTv) rawSeasons else emptyList()
            val filteredEpisodes = remember(episodes, selectedSeason, seasons) {
                if (seasons.size <= 1) episodes else episodes.filter { (it.season ?: 1) == selectedSeason }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(bottom = 40.dp)
            ) {
                // Header Backdrop + Gradient
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp)
                    ) {
                        AsyncImage(
                            model = resp.posterUrl,
                            contentDescription = resp.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, MaterialTheme.colorScheme.background),
                                        startY = 120f
                                    )
                                )
                        )

                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .statusBarsPadding()
                                .padding(12.dp)
                                .size(40.dp)
                                .background(Color.Black.copy(alpha = 0.5f), shape = RoundedCornerShape(12.dp))
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White
                            )
                        }
                    }
                }

                // Metadata Details
                item {
                    Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                        Text(
                            text = resp.name,
                            style = MaterialTheme.typography.headlineLarge,
                            color = Color.White
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (resp.year != null) {
                                Text(
                                    text = resp.year.toString(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                            }

                            SuggestionChip(
                                onClick = {},
                                label = {
                                    Text(
                                        text = if (isTv) "TV SERIES" else "MOVIE",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    labelColor = MaterialTheme.colorScheme.primary
                                ),
                                border = null,
                                modifier = Modifier.height(26.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Streaming Servers Row
                        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "STREAMING SERVERS",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (alternativeProviders.isNotEmpty()) {
                                        Surface(
                                            color = Color(0xFF1B5E20).copy(alpha = 0.35f),
                                            shape = RoundedCornerShape(4.dp),
                                            border = BorderStroke(0.5.dp, Color(0xFF00E676).copy(alpha = 0.6f))
                                        ) {
                                            Text(
                                                text = "${allAvailableProviders.size} READY",
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFF00E676),
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }

                                if (isDiscoveringAlternatives) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(12.dp),
                                            strokeWidth = 1.6.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "Checking other servers...",
                                            fontSize = 11.sp,
                                            color = Color.LightGray
                                        )
                                    }
                                }
                            }

                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(allAvailableProviders) { pItem ->
                                    val isSelected = CrossProviderResolver.isProviderMatch(pItem.providerName, activeProviderName)
                                    val isOrigin = CrossProviderResolver.isProviderMatch(pItem.providerName, providerName)

                                    Surface(
                                        onClick = {
                                            if (!CrossProviderResolver.isProviderMatch(activeProviderName, pItem.providerName)) {
                                                activeProviderName = pItem.providerName
                                                activeUrl = pItem.detailsUrl
                                                pItem.loadResponse?.let { lr ->
                                                    providerDetailsCache[pItem.providerName] = lr
                                                    loadResponse = lr
                                                }
                                            }
                                        },
                                        shape = RoundedCornerShape(20.dp),
                                        color = if (isSelected) pItem.brandColor.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                        border = BorderStroke(
                                            width = if (isSelected) 1.5.dp else 0.5.dp,
                                            color = if (isSelected) pItem.brandColor else Color.White.copy(alpha = 0.12f)
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(pItem.brandColor)
                                            )
                                            val pSeasons = remember(pItem.episodes) {
                                                pItem.episodes.mapNotNull { it.season }.filter { it > 0 }.distinct().sorted()
                                            }
                                            val seasonBadge = when {
                                                pSeasons.size == 1 -> " · S${pSeasons.first()}"
                                                pSeasons.size > 1 -> " · S${pSeasons.first()}-S${pSeasons.last()}"
                                                else -> ""
                                            }
                                            Text(
                                                text = "${if (isOrigin) "${pItem.displayName} (Origin)" else pItem.displayName}$seasonBadge",
                                                fontSize = 12.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) Color.White else Color.LightGray
                                            )
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = pItem.brandColor,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Primary Play Button
                        Button(
                            onClick = {
                                if (isMovie) {
                                    val movieData = when (resp) {
                                        is MovieLoadResponse -> resp.dataUrl
                                        is TvSeriesLoadResponse -> resp.episodes.firstOrNull()?.data ?: resp.url
                                        else -> resp.url
                                    }
                                    onPlay(activeProviderName, movieData, resp.name, 0, 0)
                                } else if (episodes.isNotEmpty()) {
                                    val firstEp = episodes.first()
                                    onPlay(
                                        activeProviderName,
                                        firstEp.data,
                                        "${resp.name} - ${firstEp.name ?: "Ep ${firstEp.episode ?: 1}"}",
                                        firstEp.season ?: selectedSeason,
                                        firstEp.episode ?: 1
                                    )
                                }
                            },
                            enabled = !isSwitchingServer && (isMovie || episodes.isNotEmpty()),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                        ) {
                            if (isSwitchingServer) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Connecting to ${CrossProviderResolver.getDisplayName(activeProviderName)}...",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isMovie) "Play Movie" else "Play First Episode",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White
                                )
                                if (!activeProviderName.equals(providerName, ignoreCase = true)) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "(${CrossProviderResolver.getDisplayName(activeProviderName)})",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Normal,
                                        color = Color.White.copy(alpha = 0.85f)
                                    )
                                }
                            }
                        }

                        if (!resp.plot.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = resp.plot!!,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 22.sp
                            )
                        }

                        val cleanTags = remember(resp.tags) {
                            com.v1b3.hrsl.core.filter.ContentFilter.filterTags(resp.tags, providerName)
                        }
                        if (cleanTags.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(cleanTags) { tag ->
                                    SuggestionChip(
                                        onClick = {},
                                        label = { Text(text = tag, fontSize = 11.sp, color = Color.LightGray) },
                                        colors = SuggestionChipDefaults.suggestionChipColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                                        ),
                                        border = null,
                                        modifier = Modifier.height(26.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }

                // Cast & Actors Rail
                if (!resp.actors.isNullOrEmpty()) {
                    item {
                        Text(
                            text = "Cast & Crew",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                        )

                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(resp.actors!!) { actorData ->
                                ActorCard(actorData = actorData)
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))
                    }
                }

                // Season Selector & Episode List
                if (isTv) {
                    if (isSwitchingServer) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Loading ${CrossProviderResolver.getDisplayName(activeProviderName)} episodes...",
                                        color = Color.LightGray,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    } else if (episodes.isNotEmpty()) {
                        item {
                            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)) {
                                if (seasons.size > 1) {
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        items(seasons) { seasonNum ->
                                            val epCount = episodes.count { (it.season ?: 1) == seasonNum }
                                            FilterChip(
                                                selected = seasonNum == selectedSeason,
                                                onClick = { selectedSeason = seasonNum },
                                                label = { Text(text = "Season $seasonNum ($epCount eps)") },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                                    selectedLabelColor = Color.White,
                                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                                                ),
                                                border = null
                                            )
                                        }
                                    }
                                } else {
                                    val currentSeasonNum = seasons.firstOrNull() ?: selectedSeason
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                                                shape = RoundedCornerShape(4.dp)
                                            ) {
                                                Text(
                                                    text = "SEASON $currentSeasonNum",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                            Text(
                                                text = "${filteredEpisodes.size} episodes available on ${CrossProviderResolver.getDisplayName(activeProviderName)}",
                                                fontSize = 12.sp,
                                                color = Color.LightGray,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(14.dp))
                            }
                        }

                        items(filteredEpisodes) { ep ->
                            PluginEpisodeRow(
                                episode = ep,
                                onClick = {
                                    onPlay(
                                        activeProviderName,
                                        ep.data,
                                        "${resp.name} - ${ep.name ?: "Ep ${ep.episode}"}",
                                        ep.season ?: selectedSeason,
                                        ep.episode ?: 1
                                    )
                                }
                            )
                        }
                    } else {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No episodes listed on ${CrossProviderResolver.getDisplayName(activeProviderName)}",
                                    color = Color.Gray,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PluginEpisodeRow(
    episode: Episode,
    onClick: () -> Unit
) {
    val rawName = episode.name ?: "Episode ${episode.episode ?: 1}"
    val isZipArchive = rawName.contains(".zip", ignoreCase = true) || rawName.contains(".7z", ignoreCase = true) || rawName.contains(".rar", ignoreCase = true)
    val isFullSeasonBatch = isZipArchive ||
                            rawName.contains("complete", ignoreCase = true) ||
                            rawName.contains("full season", ignoreCase = true) ||
                            rawName.contains("all episode", ignoreCase = true) ||
                            rawName.contains("batch", ignoreCase = true) ||
                            rawName.contains("pack", ignoreCase = true) ||
                            rawName.contains("zip", ignoreCase = true) ||
                            rawName.contains("01-", ignoreCase = true) ||
                            (episode.description?.contains("complete season", ignoreCase = true) == true) ||
                            (episode.description?.contains("full season", ignoreCase = true) == true)

    if (isFullSeasonBatch) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .clickable { onClick() },
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFF1E1A11),
            border = BorderStroke(1.dp, Color(0xFFFFB300).copy(alpha = 0.55f))
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = Color(0xFFFFB300).copy(alpha = 0.22f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(0.5.dp, Color(0xFFFFB300))
                        ) {
                            Text(
                                text = if (isZipArchive) "📦 BATCH ARCHIVE (.ZIP)" else "✨ FULL SEASON STREAM",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFFB300),
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = "Entire Season in 1 Release",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFFFFD54F)
                        )
                    }
                    IconButton(
                        onClick = onClick,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Play Batch",
                            tint = Color(0xFFFFB300),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = rawName,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = if (isZipArchive)
                        "Single compressed pack containing all episodes (for streaming, tap individual weekly episodes below or in other seasons)."
                    else
                        "Continuous full season stream. Plays the complete season back-to-back without switching episodes.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = Color(0xFFBDBDBD),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onClick() }
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!episode.posterUrl.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .width(110.dp)
                        .height(65.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    AsyncImage(
                        model = episode.posterUrl,
                        contentDescription = episode.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${if (episode.episode != null && episode.episode!! > 0) "${episode.episode}. " else ""}$rawName",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (!episode.description.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = episode.description!!,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            IconButton(onClick = onClick) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Play",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

@Composable
fun ActorCard(actorData: com.lagradost.cloudstream3.ActorData) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(80.dp)
    ) {
        Box(
            modifier = Modifier
                .size(70.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            AsyncImage(
                model = actorData.actor.image,
                contentDescription = actorData.actor.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = actorData.actor.name,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val role = actorData.roleString ?: actorData.role?.name
        if (!role.isNullOrBlank()) {
            Text(
                text = role,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
