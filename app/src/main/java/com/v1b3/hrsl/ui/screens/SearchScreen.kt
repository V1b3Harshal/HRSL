package com.v1b3.hrsl.ui.screens

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lagradost.cloudstream3.SearchResponse
import com.v1b3.hrsl.core.plugins.PluginLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class ProviderSearchResult(
    val item: SearchResponse,
    val providerName: String
)

@Composable
fun SearchScreen(
    onNavigateToDetails: (provider: String, url: String) -> Unit,
    onBack: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("hrsl_search", android.content.Context.MODE_PRIVATE) }
    var searchHistory by remember {
        mutableStateOf(prefs.getStringSet("history", emptySet())?.toList() ?: emptyList())
    }

    fun addHistory(term: String) {
        val t = term.trim()
        if (t.length < 2) return
        val current = prefs.getStringSet("history", emptySet())?.toMutableSet() ?: mutableSetOf()
        current.add(t)
        prefs.edit().putStringSet("history", current).apply()
        searchHistory = current.toList()
    }

    fun clearHistory() {
        prefs.edit().remove("history").apply()
        searchHistory = emptyList()
    }

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<ProviderSearchResult>>(emptyList()) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    // Voice Search Intent Launcher
    val speechLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                query = spoken
            }
        }
    }
        // Debounced search across ALL active providers concurrently (250ms)
        // Debounced search across ALL active providers concurrently (250ms)
        LaunchedEffect(query) {
            val trimmed = query.trim()
            if (trimmed.length >= 2) {
                isSearching = true
                delay(250)
                try {
                    // Fetch suggestions non-blocking
                    withContext(Dispatchers.IO) {
                        try {
                            suggestions = com.v1b3.hrsl.core.search.SearchSuggestionApi.getSuggestions(trimmed)
                        } catch (_: Throwable) {}
                    }

                    withContext(Dispatchers.IO) {
                        val activeProviders = PluginLoader.loadedProviders
                        val collected = java.util.Collections.synchronizedList(mutableListOf<ProviderSearchResult>())

            coroutineScope {
                // 1. Parallel Edge Multi-OTT Search (Netflix, Prime, Hotstar, Disney+, 4KHDHub, Piratexplay)
                launch {
                    try {
                        val edgeMap = com.v1b3.hrsl.core.cache.EdgeCacheClient.discoverFromEdge(trimmed)
                        edgeMap.forEach { (provKey, items) ->
                            val mappedEdge = items.map { item ->
                            @Suppress("DEPRECATION_ERROR")
                            val searchResp = com.lagradost.cloudstream3.MovieSearchResponse(
                                    name = item.title,
                                    url = item.id,
                                    apiName = provKey,
                                    type = if (item.type == "tv") com.lagradost.cloudstream3.TvType.TvSeries else com.lagradost.cloudstream3.TvType.Movie,
                                    posterUrl = item.poster
                                )
                                ProviderSearchResult(searchResp, provKey)
                            }
                            if (mappedEdge.isNotEmpty()) {
                                collected.addAll(mappedEdge)
                                withContext(Dispatchers.Main) {
                                    val distinct = collected.toList()
                                        .distinctBy { "${it.providerName}:${it.item.url}" }
                                        .sortedBy { com.v1b3.hrsl.core.providers.ProviderRegistry.getRank(it.providerName) }
                                    results = distinct
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                }

                // 2. In-memory local providers
                activeProviders.forEach { p ->
                    launch {
                                    try {
                                        withTimeoutOrNull(4000L) {
                                            val isScraper = com.v1b3.hrsl.core.filter.ContentFilter.isScraperProvider(p.name)
                                            val rawItems = p.search(trimmed)
                                                ?.filter { item ->
                                                    com.v1b3.hrsl.core.filter.ContentFilter.isLegit(item, p.name) &&
                                                    (!isScraper || com.v1b3.hrsl.core.player.CrossProviderResolver.isTitleMatch(trimmed, item.name))
                                                }
                                                ?: emptyList()

                                            // For scrapers (Aura Cinema, Onyx 4K): verify against IMDb
                                            val verifiedItems = if (isScraper && rawItems.isNotEmpty()) {
                                                val titles = rawItems.map { it.name }.distinct()
                                                val legitSet = try {
                                                    withTimeoutOrNull(3000L) {
                                                        com.v1b3.hrsl.core.filter.ImdbVerifier.batchVerify(titles)
                                                    } ?: emptySet()
                                                } catch (e: Throwable) {
                                                    Log.w("HRSL-SearchScreen", "IMDb verify failed for ${p.name}: ${e.message}")
                                                    emptySet()
                                                }
                                                if (legitSet.isNotEmpty()) {
                                                    rawItems.filter { legitSet.contains(it.name) }
                                                } else {
                                                    emptyList()
                                                }
                                            } else {
                                                rawItems
                                            }

                                            // Deduplicate multiple uploads of same media within this provider
                                            val seenMediaKeys = mutableSetOf<String>()
                                            val deduplicated = mutableListOf<com.lagradost.cloudstream3.SearchResponse>()
                                            for (item in verifiedItems) {
                                                val canonicalKey = com.v1b3.hrsl.core.filter.ImdbVerifier.cleanTitleForCheck(item.name).lowercase()
                                                if (canonicalKey.isNotBlank() && seenMediaKeys.add(canonicalKey)) {
                                                    deduplicated.add(item)
                                                }
                                            }

                                            val mapped = deduplicated.map { s -> ProviderSearchResult(s, p.name) }
                                            if (mapped.isNotEmpty()) {
                                                collected.addAll(mapped)
                                                withContext(Dispatchers.Main) {
                                                    val distinct = collected.toList()
                                                        .distinctBy { "${it.providerName}:${it.item.url}" }
                                                        .sortedBy { com.v1b3.hrsl.core.providers.ProviderRegistry.getRank(it.providerName) }
                                                    results = distinct
                                                    isSearching = false
                                                }
                                            }
                                        }
                                    } catch (e: Throwable) {
                                        Log.w("HRSL-SearchScreen", "Search error on ${p.name}: ${e.message}")
                                    }
                                }
                            }
                        }

                        withContext(Dispatchers.Main) {
                            val distinct = collected.toList()
                                .distinctBy { "${it.providerName}:${it.item.url}" }
                                .sortedBy { com.v1b3.hrsl.core.providers.ProviderRegistry.getRank(it.providerName) }
                            results = distinct
                        }
                    }
                } finally {
                    isSearching = false
                }
            } else if (trimmed.isEmpty()) {
                results = emptyList()
                suggestions = emptyList()
                isSearching = false
            }
        }
        Scaffold(
            topBar = {
                Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }

                TextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            text = "Search movies, series across all sources...",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Clear,
                                        contentDescription = "Clear",
                                        tint = Color.White
                                    )
                                }
                            }
                            IconButton(onClick = {
                                try {
                                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to search...")
                                    }
                                    speechLauncher.launch(intent)
                                } catch (_: Throwable) {}
                            }) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = "Voice Search",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 8.dp)
                )
            }
                if (suggestions.isNotEmpty()) {
                    androidx.compose.foundation.lazy.LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(suggestions) { s ->
                            SuggestionChip(
                                onClick = { query = s },
                                label = { Text(text = s, fontSize = 12.sp, color = Color.White) },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                border = null,
                                modifier = Modifier.height(28.dp)
                            )
                        }
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (isSearching) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else if (results.isEmpty() && query.trim().length >= 2) {
                Text(
                    text = "No titles found for \"$query\"",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else if (query.trim().isEmpty() && searchHistory.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recent Searches",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )
                        TextButton(onClick = { clearHistory() }) {
                            Text(text = "Clear", color = MaterialTheme.colorScheme.primary)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    androidx.compose.foundation.lazy.LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(searchHistory) { hist ->
                            SuggestionChip(
                                onClick = { query = hist },
                                label = { Text(text = hist, color = Color.White) },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                border = null
                            )
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(results, key = { "${it.providerName}:${it.item.url.ifBlank { it.item.name }}" }) { res ->
                        BadgedSearchCard(
                            result = res,
                            onClick = { onNavigateToDetails(res.providerName, res.item.url) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun BadgedSearchCard(
    result: ProviderSearchResult,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(175.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            AsyncImage(
                model = result.item.posterUrl,
                contentDescription = result.item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            // Provider Availability Badge
            val displayName = com.v1b3.hrsl.core.providers.ProviderRegistry.getDisplayName(result.providerName)
            val brandColor = com.v1b3.hrsl.core.providers.ProviderRegistry.getBrandColor(result.providerName)

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = displayName,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = brandColor
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = result.item.name,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
