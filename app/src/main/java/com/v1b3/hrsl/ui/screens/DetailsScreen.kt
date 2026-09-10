package com.v1b3.hrsl.ui.screens

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.v1b3.hrsl.core.plugins.PluginLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DetailsScreen(
    providerName: String,
    url: String,
    onPlay: (provider: String, data: String, title: String, season: Int, episode: Int) -> Unit,
    onBack: () -> Unit
) {
    var loadResponse by remember { mutableStateOf<LoadResponse?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isBlocked by remember { mutableStateOf(false) }
    var selectedSeason by remember { mutableIntStateOf(1) }
    LaunchedEffect(providerName, url) {
        val p = PluginLoader.getProvider(providerName)
        if (p == null) {
            isLoading = false
            return@LaunchedEffect
        }

        isLoading = true
        withContext(Dispatchers.IO) {
            try {
                val raw = p.load(url)
                val isLegit = raw != null &&
                        com.v1b3.hrsl.core.filter.ContentFilter.isLegitLoadResponse(raw, providerName) &&
                        (!providerName.contains("MovieBox", ignoreCase = true) || com.v1b3.hrsl.core.filter.ImdbVerifier.verifyTitle(raw.name))

                if (raw != null && !isLegit) {
                    loadResponse = null
                    isBlocked = true
                    com.v1b3.hrsl.core.filter.ImdbVerifier.reportBlocked(raw.name, "adult_tags_or_unverified", providerName)
                } else {
                    loadResponse = raw
                    isBlocked = false
                }
            } catch (e: Throwable) {
                Log.e("HRSL-DetailsScreen", "Error loading details for $url", e)
            }
            isLoading = false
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
            val rawEpisodes = if (resp is TvSeriesLoadResponse) resp.episodes else emptyList()
            val rawSeasons = remember(rawEpisodes) {
                rawEpisodes.mapNotNull { it.season }.distinct().sorted()
            }

            // Accurate Movie vs TV classification (CNCVerse wraps movies in TvSeriesLoadResponse with 1 episode)
            val isMovie = resp.type == com.lagradost.cloudstream3.TvType.Movie
                    || resp is MovieLoadResponse
                    || (rawEpisodes.size <= 1 && rawSeasons.size <= 1)
            val isTv = !isMovie

            val episodes = if (isTv) rawEpisodes else emptyList()
            val seasons = if (isTv) rawSeasons else emptyList()
            val filteredEpisodes = remember(episodes, selectedSeason) {
                if (seasons.isEmpty()) episodes else episodes.filter { it.season == selectedSeason }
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

                        // Primary Play Button
                        Button(
                            onClick = {
                                if (isMovie) {
                                    val movieData = when (resp) {
                                        is MovieLoadResponse -> resp.dataUrl
                                        is TvSeriesLoadResponse -> resp.episodes.firstOrNull()?.data ?: resp.url
                                        else -> resp.url
                                    }
                                    onPlay(providerName, movieData, resp.name, 0, 0)
                                } else if (episodes.isNotEmpty()) {
                                    val firstEp = episodes.first()
                                    onPlay(
                                        providerName,
                                        firstEp.data,
                                        "${resp.name} - ${firstEp.name ?: "Ep 1"}",
                                        firstEp.season ?: 1,
                                        firstEp.episode ?: 1
                                    )
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                        ) {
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
                if (isTv && episodes.isNotEmpty()) {
                    if (seasons.size > 1) {
                        item {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(seasons) { seasonNum ->
                                    FilterChip(
                                        selected = seasonNum == selectedSeason,
                                        onClick = { selectedSeason = seasonNum },
                                        label = { Text(text = "Season $seasonNum") },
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
                            Spacer(modifier = Modifier.height(16.dp))
                        }
                    }

                    items(filteredEpisodes) { ep ->
                        PluginEpisodeRow(
                            episode = ep,
                            onClick = {
                                onPlay(providerName, ep.data, "${resp.name} - ${ep.name ?: "Ep ${ep.episode}"}", ep.season ?: 1, ep.episode ?: 1)
                            }
                        )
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
                text = "${episode.episode ?: ""}. ${episode.name ?: "Episode ${episode.episode}"}",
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

@Composable
fun ActorCard(actorData: com.lagradost.cloudstream3.ActorData) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(80.dp)
    ) {
        Box(
            modifier = Modifier
                .size(70.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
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
