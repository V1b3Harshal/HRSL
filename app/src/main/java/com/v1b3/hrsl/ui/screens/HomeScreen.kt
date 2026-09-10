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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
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
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.v1b3.hrsl.core.plugins.PluginLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

@Composable
fun HomeScreen(
    onNavigateToDetails: (provider: String, url: String) -> Unit,
    onNavigateToSearch: () -> Unit,
    onPlayFeatured: (provider: String, data: String, title: String) -> Unit
) {
    val providers = PluginLoader.loadedProviders
    var selectedProvider = PluginLoader.selectedProvider
    var showDropdown by remember { mutableStateOf(false) }

    var homeSections by remember { mutableStateOf<List<HomePageList>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(selectedProvider) {
        val p = selectedProvider ?: return@LaunchedEffect
        isLoading = true
        withContext(Dispatchers.IO) {
            try {
                val pages = p.mainPage
                if (pages.isEmpty()) {
                    val req = MainPageRequest("Home", "", false)
                    val resp = p.getMainPage(1, req)
                    homeSections = resp?.items ?: emptyList()
                } else if (pages.size == 1) {
                    val req = MainPageRequest(pages[0].name, pages[0].data, pages[0].horizontalImages)
                    val resp = p.getMainPage(1, req)
                    homeSections = resp?.items ?: emptyList()
                } else {
                    // Fetch ALL catalog sections defined by this provider in parallel!
                    val allSections = coroutineScope {
                        pages.map { mData ->
                            async {
                                try {
                                    val req = MainPageRequest(mData.name, mData.data, mData.horizontalImages)
                                    val resp = p.getMainPage(1, req)
                                    resp?.items ?: emptyList()
                                } catch (e: Throwable) {
                                    Log.w("HRSL-HomeScreen", "Failed loading section ${mData.name} for ${p.name}: ${e.message}")
                                    emptyList()
                                }
                            }
                        }.awaitAll().flatten()
                    }
                    homeSections = allSections
                }
            } catch (e: Throwable) {
                Log.e("HRSL-HomeScreen", "Error loading main page for ${p.name}", e)
                homeSections = emptyList()
            }
            isLoading = false
        }
    }

    Scaffold(
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Provider Selector Dropdown
                Box {
                    Button(
                        onClick = { showDropdown = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = selectedProvider?.name ?: "Select Provider",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            ),
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = null,
                            tint = Color.White
                        )
                    }

                    DropdownMenu(
                        expanded = showDropdown,
                        onDismissRequest = { showDropdown = false },
                        modifier = Modifier.background(MaterialTheme.colorScheme.surface)
                    ) {
                        providers.forEach { p ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = p.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (p.name == selectedProvider?.name) MaterialTheme.colorScheme.primary else Color.White
                                    )
                                },
                                onClick = {
                                    PluginLoader.selectedProvider = p
                                    showDropdown = false
                                }
                            )
                        }
                    }
                }

                // Search Icon Button
                IconButton(
                    onClick = onNavigateToSearch,
                    modifier = Modifier
                        .size(44.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp))
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search",
                        tint = Color.White
                    )
                }
            }
        },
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
        } else {
            val featuredItem = homeSections.firstOrNull()?.list?.firstOrNull()
            val providerName = selectedProvider?.name ?: ""

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(bottom = 32.dp)
            ) {
                // Featured Hero Banner
                if (featuredItem != null) {
                    item {
                        FeaturedHeroBanner(
                            item = featuredItem,
                            onPlay = { onNavigateToDetails(providerName, featuredItem.url) },
                            onClick = { onNavigateToDetails(providerName, featuredItem.url) }
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                    }
                }

                // Dynamic Categories / Carousels
                items(homeSections) { section ->
                    if (section.list.isNotEmpty()) {
                        SectionMediaRail(
                            title = section.name,
                            items = section.list,
                            onItemClick = { item ->
                                onNavigateToDetails(providerName, item.url)
                            }
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun FeaturedHeroBanner(
    item: SearchResponse,
    onPlay: () -> Unit,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(360.dp)
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable { onClick() }
    ) {
        AsyncImage(
            model = item.posterUrl,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        // Gradient Fade
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.95f)),
                        startY = 140f
                    )
                )
        )

        // Title & Play Action
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(20.dp)
        ) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(10.dp))

            Button(
                onClick = onPlay,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Play Now",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
            }
        }
    }
}

@Composable
fun SectionMediaRail(
    title: String,
    items: List<SearchResponse>,
    onItemClick: (SearchResponse) -> Unit
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(items) { item ->
                SearchMediaCard(item = item, onClick = { onItemClick(item) })
            }
        }
    }
}

@Composable
fun SearchMediaCard(
    item: SearchResponse,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(125.dp)
            .clickable { onClick() }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            AsyncImage(
                model = item.posterUrl,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = item.name,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
