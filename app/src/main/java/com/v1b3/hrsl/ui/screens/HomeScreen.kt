package com.v1b3.hrsl.ui.screens

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.v1b3.hrsl.core.plugins.PluginLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ProviderHero(
    val providerName: String,
    val item: SearchResponse,
    val brandColor: Color
)

data class ProviderCatalogBlock(
    val providerName: String,
    val brandColor: Color,
    val sections: List<HomePageList> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null
)

fun getProviderBrandColor(name: String): Color {
    return when {
        name.contains("4K HDHUB", ignoreCase = true) || name.contains("FourKHDHub", ignoreCase = true) -> Color(0xFF00E5FF) // Electric Cyan
        name.contains("Netflix", ignoreCase = true) -> Color(0xFFE50914) // Netflix Red
        name.contains("Prime", ignoreCase = true) -> Color(0xFF00A8E1) // Prime Blue
        name.contains("Hotstar", ignoreCase = true) -> Color(0xFF0084FF) // Hotstar Cyan
        name.contains("Disney", ignoreCase = true) -> Color(0xFF113CCF) // Disney Royal Blue
        name.contains("Marvel", ignoreCase = true) -> Color(0xFFE23636) // Marvel Red
        name.contains("Star Wars", ignoreCase = true) -> Color(0xFFFFE81F) // Star Wars Yellow
        name.contains("Pixar", ignoreCase = true) -> Color(0xFF4FC3F7) // Pixar Sky Blue
        name.contains("MovieBoxIN", ignoreCase = true) -> Color(0xFFFF5722) // Deep Orange
        name.contains("MovieBox", ignoreCase = true) -> Color(0xFFFFB800) // Gold / Amber
        else -> Color(0xFF9C27B0) // Purple
    }
}

@Composable
fun HomeScreen(
    onNavigateToDetails: (provider: String, url: String) -> Unit,
    onNavigateToSearch: () -> Unit,
    onPlayFeatured: (provider: String, data: String, title: String) -> Unit
) {
    val allLoadedProviders = PluginLoader.loadedProviders

    // Ordered primary providers for clean catalog isolation:
    // 1. 4K HDHUB at the top
    // 2. CNCVerse (Netflix, Prime Video, Hotstar, Disney, Marvel, Star Wars, Pixar)
    // 3. MovieBox & MovieBoxIN
    val primaryProviders = remember(allLoadedProviders.toList()) {
        val priorityOrder = listOf(
            "4K HDHUB",
            "FourKHDHub",
            "Netflix",
            "Prime Video",
            "Hotstar",
            "Disney",
            "Marvel",
            "Star Wars",
            "Pixar",
            "MovieBox",
            "MovieBoxIN"
        )
        val ordered = mutableListOf<MainAPI>()
        for (name in priorityOrder) {
            val found = allLoadedProviders.firstOrNull {
                it.name.equals(name, ignoreCase = true) ||
                (name == "4K HDHUB" && it.name.contains("HDHUB", ignoreCase = true))
            }
            if (found != null && !ordered.any { it.name.equals(found.name, ignoreCase = true) }) {
                ordered.add(found)
            }
        }
        // Append any extra loaded providers
        for (p in allLoadedProviders) {
            if (!ordered.any { it.name.equals(p.name, ignoreCase = true) }) {
                ordered.add(p)
            }
        }
        ordered.toList()
    }

    // State list of provider blocks
    val providerBlocks = remember { mutableStateListOf<ProviderCatalogBlock>() }
    var selectedFilterProvider by remember { mutableStateOf("All") }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    // Independent progressive hydration: Each provider loads in its own async job
    LaunchedEffect(primaryProviders) {
        if (primaryProviders.isEmpty()) return@LaunchedEffect

        // Initialize block placeholders in order
        providerBlocks.clear()
        primaryProviders.forEach { p ->
            providerBlocks.add(
                ProviderCatalogBlock(
                    providerName = p.name,
                    brandColor = getProviderBrandColor(p.name),
                    sections = emptyList(),
                    isLoading = true
                )
            )
        }

        // Launch concurrent independent fetch for each provider
        primaryProviders.forEach { p ->
            launch(Dispatchers.IO) {
                try {
                    val rawPages = p.mainPage
                    val pages = com.v1b3.hrsl.core.filter.ContentFilter.curateCategories(rawPages, p.name)
                    val loadedSections: List<HomePageList> = if (pages.isEmpty()) {
                        val req = MainPageRequest("Home", "", false)
                        p.getMainPage(1, req)?.items ?: emptyList()
                    } else if (pages.size == 1) {
                        val req = MainPageRequest(pages[0].name, pages[0].data, pages[0].horizontalImages)
                        p.getMainPage(1, req)?.items ?: emptyList()
                    } else {
                        // Query curated mainPage categories concurrently in parallel
                        coroutineScope {
                            pages.map { mData ->
                                async {
                                    try {
                                        val req = MainPageRequest(mData.name, mData.data, mData.horizontalImages)
                                        p.getMainPage(1, req)?.items ?: emptyList()
                                    } catch (e: Throwable) {
                                        Log.w("HRSL-Home", "Error section ${mData.name} on ${p.name}: ${e.message}")
                                        emptyList()
                                    }
                                }
                            }.awaitAll().flatten()
                        }
                    }

                    val localFiltered = com.v1b3.hrsl.core.filter.ContentFilter.filterSections(loadedSections, p.name)
                    val verifiedSections = if (p.name.contains("MovieBox", ignoreCase = true)) {
                        val allTitles = localFiltered.flatMap { it.list }.map { it.name }.distinct()
                        if (allTitles.isNotEmpty()) {
                            val legitSet = try {
                                com.v1b3.hrsl.core.filter.ImdbVerifier.batchVerify(allTitles)
                            } catch (e: Throwable) {
                                Log.w("HRSL-Home", "IMDb batch verify failed for ${p.name}: ${e.message}")
                                emptySet()
                            }
                            if (legitSet.isNotEmpty()) {
                                localFiltered.mapNotNull { sec ->
                                    val verifiedList = sec.list.filter { legitSet.contains(it.name) }
                                    if (verifiedList.isNotEmpty()) {
                                        HomePageList(sec.name, verifiedList, sec.isHorizontalImages)
                                    } else null
                                }
                            } else {
                                localFiltered
                            }
                        } else localFiltered
                    } else {
                        localFiltered
                    }

                    // Apply cross-section deduplication and prune thin rails (< 4 items) exclusively for MovieBox & MovieBoxIN
                    val cleanSections = if (p.name.contains("MovieBox", ignoreCase = true)) {
                        com.v1b3.hrsl.core.filter.ContentFilter.deduplicateAndPruneSections(
                            verifiedSections,
                            p.name,
                            minItemsPerSection = 4
                        )
                    } else {
                        verifiedSections
                    }

                    withContext(Dispatchers.Main) {
                        val idx = providerBlocks.indexOfFirst { it.providerName.equals(p.name, ignoreCase = true) }
                        if (idx >= 0) {
                            providerBlocks[idx] = providerBlocks[idx].copy(
                                sections = cleanSections,
                                isLoading = false,
                                error = null
                            )
                        }
                    }
                } catch (e: Throwable) {
                    Log.e("HRSL-Home", "Failed loading catalog for ${p.name}: ${e.message}", e)
                    withContext(Dispatchers.Main) {
                        val idx = providerBlocks.indexOfFirst { it.providerName.equals(p.name, ignoreCase = true) }
                        if (idx >= 0) {
                            providerBlocks[idx] = providerBlocks[idx].copy(
                                sections = emptyList(),
                                isLoading = false,
                                error = e.message ?: "Failed loading"
                            )
                        }
                    }
                }
            }
        }
    }

    // Extract top spotlight hero items from each active provider block
    val heroSpotlights = remember(providerBlocks.toList()) {
        providerBlocks.mapNotNull { block ->
            val topItem = block.sections.firstOrNull()?.list?.firstOrNull()
            if (topItem != null) {
                ProviderHero(
                    providerName = block.providerName,
                    item = topItem,
                    brandColor = block.brandColor
                )
            } else null
        }
    }

    // Filter displayed blocks if user tapped a specific provider chip
    val displayedBlocks = remember(providerBlocks.toList(), selectedFilterProvider) {
        if (selectedFilterProvider == "All") {
            providerBlocks.toList()
        } else {
            providerBlocks.filter { it.providerName.equals(selectedFilterProvider, ignoreCase = true) }
        }
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                // Top Action Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "HRSL",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 2.sp
                        ),
                        color = Color.White
                    )

                    IconButton(
                        onClick = onNavigateToSearch,
                        modifier = Modifier
                            .size(42.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp))
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Provider Jump / Filter Chips Bar
                val chipOptions = remember(primaryProviders) {
                    listOf("All") + primaryProviders.map { it.name }
                }

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(chipOptions) { opt ->
                        val isSelected = selectedFilterProvider == opt
                        val brandCol = if (opt == "All") MaterialTheme.colorScheme.primary else getProviderBrandColor(opt)

                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedFilterProvider = opt },
                            label = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (opt != "All") {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .background(brandCol, CircleShape)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Text(
                                        text = opt,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) Color.White else Color.LightGray
                                    )
                                }
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = brandCol.copy(alpha = 0.35f),
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            border = if (isSelected) FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = true,
                                borderColor = brandCol
                            ) else null
                        )
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        if (primaryProviders.isEmpty() || (displayedBlocks.isEmpty() && providerBlocks.isEmpty())) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = Color(0xFF00E5FF),
                    modifier = Modifier.size(40.dp)
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(bottom = 40.dp)
            ) {
            // 1. Multi-Provider Hero Spotlight Section
            if (heroSpotlights.isNotEmpty()) {
                item(key = "multi_provider_hero_section") {
                    MultiProviderHeroSpotlight(
                        heroes = heroSpotlights,
                        onPlay = { hero ->
                            onPlayFeatured(hero.providerName, hero.item.url, hero.item.name)
                        },
                        onClick = { hero ->
                            onNavigateToDetails(hero.providerName, hero.item.url)
                        }
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                }
            }

            // 2. Dedicated Provider Catalog Blocks
            items(displayedBlocks, key = { it.providerName }) { block ->
                ProviderCatalogSectionBlock(
                    block = block,
                    onItemClick = { item ->
                        onNavigateToDetails(block.providerName, item.url)
                    }
                )
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}
}

/**
 * Swipeable Hero Pager cycling through the #1 spotlight item of each provider
 */
@Composable
fun MultiProviderHeroSpotlight(
    heroes: List<ProviderHero>,
    onPlay: (ProviderHero) -> Unit,
    onClick: (ProviderHero) -> Unit
) {
    val pagerState = rememberPagerState(pageCount = { heroes.size })

    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .height(370.dp)
        ) { page ->
            val hero = heroes.getOrNull(page) ?: return@HorizontalPager

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { onClick(hero) }
            ) {
                // Backdrop Image
                AsyncImage(
                    model = hero.item.posterUrl,
                    contentDescription = hero.item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                // Cinematic Bottom Gradient
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.95f)),
                                startY = 120f
                            )
                        )
                )

                // Provider Badge in Top Left
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = hero.brandColor,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp)
                ) {
                    Text(
                        text = hero.providerName.uppercase(),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.sp
                        ),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                // Title & Action Button
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(18.dp)
                ) {
                    Text(
                        text = hero.item.name,
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Button(
                        onClick = { onPlay(hero) },
                        colors = ButtonDefaults.buttonColors(containerColor = hero.brandColor),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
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

        // Dot Indicator
        if (heroes.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                repeat(heroes.size) { iteration ->
                    val isCurrent = pagerState.currentPage == iteration
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .size(if (isCurrent) 8.dp else 5.dp)
                            .background(
                                color = if (isCurrent) heroes[iteration].brandColor else Color.Gray.copy(alpha = 0.5f),
                                shape = CircleShape
                            )
                    )
                }
            }
        }
    }
}

/**
 * Dedicated, unmixed catalog block for a single provider.
 * All sections belonging to this provider are rendered sequentially under its header.
 */
@Composable
fun ProviderCatalogSectionBlock(
    block: ProviderCatalogBlock,
    onItemClick: (SearchResponse) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        // Provider Block Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(block.brandColor, CircleShape)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = block.providerName.uppercase(),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.2.sp
                    ),
                    color = Color.White
                )
            }

            if (block.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = block.brandColor,
                    strokeWidth = 2.dp
                )
            } else if (block.error != null) {
                Text(
                    text = "Unavailable",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Red.copy(alpha = 0.7f)
                )
            } else {
                Text(
                    text = "${block.sections.size} categories",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Gray
                )
            }
        }

        // Content Rails
        if (block.sections.isNotEmpty()) {
            block.sections.forEach { section ->
                if (section.list.isNotEmpty()) {
                    SectionMediaRail(
                        title = section.name,
                        items = section.list,
                        accentColor = block.brandColor,
                        onItemClick = onItemClick
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                }
            }
        } else if (!block.isLoading && block.error == null) {
            Text(
                text = "No media found in catalog",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
fun SectionMediaRail(
    title: String,
    items: List<SearchResponse>,
    accentColor: Color,
    onItemClick: (SearchResponse) -> Unit
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(items, key = { it.url.ifBlank { it.name } }) { item ->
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
            .width(120.dp)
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
                model = item.posterUrl,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        Spacer(modifier = Modifier.height(5.dp))

        Text(
            text = item.name,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
