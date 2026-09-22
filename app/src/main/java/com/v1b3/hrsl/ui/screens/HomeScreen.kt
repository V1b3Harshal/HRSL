package com.v1b3.hrsl.ui.screens

import android.util.Log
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

data class UnifiedHomeRail(
    val id: String,
    val title: String,
    val badge: String,
    val badgeColor: Color,
    val items: List<SearchResponse>,
    val providerName: String,
    val filterCategory: String = "All"
)

data class ProviderCatalogBlock(
    val providerName: String,
    val brandColor: Color,
    val sections: List<HomePageList> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null
)

fun getProviderBrandColor(name: String): Color {
    return com.v1b3.hrsl.core.providers.ProviderRegistry.getBrandColor(name)
}

@Composable
fun HomeScreen(
    onNavigateToDetails: (provider: String, url: String) -> Unit,
    onNavigateToSearch: () -> Unit,
    onPlayFeatured: (provider: String, data: String, title: String) -> Unit
) {
    val allLoadedProviders = PluginLoader.loadedProviders

    // Include all active loaded providers (both mobile & desktop mirrors, scrapers & anime)
    val primaryProviders = remember(allLoadedProviders.toList()) {
        com.v1b3.hrsl.core.providers.ProviderRegistry.sortProvidersByRank(allLoadedProviders)
    }

    val providerBlocks = remember { mutableStateListOf<ProviderCatalogBlock>() }
    var selectedCategoryFilter by remember { mutableStateOf("All") }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    // Independent progressive hydration: Each provider loads its own async job
    LaunchedEffect(primaryProviders) {
        if (primaryProviders.isEmpty()) return@LaunchedEffect

        // Initialize block placeholders in priority order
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
                    Log.i("HRSL-Home", "Start loading ${p.name}: rawPages=${rawPages.size}, curated=${pages.size}")
                    val loadedSections: List<HomePageList> = if (pages.isEmpty()) {
                        val req = MainPageRequest("Home", "", false)
                        val res = p.getMainPage(1, req)
                        Log.i("HRSL-Home", "${p.name} empty pages branch: res=${res != null}, items=${res?.items?.size}")
                        res?.items ?: emptyList()
                    } else if (pages.size == 1) {
                        val req = MainPageRequest(pages[0].name, pages[0].data, pages[0].horizontalImages)
                        val res = p.getMainPage(1, req)
                        Log.i("HRSL-Home", "${p.name} single page branch: res=${res != null}, items=${res?.items?.size}")
                        res?.items ?: emptyList()
                    } else {
                        // Query curated mainPage categories concurrently in parallel with 5s timeout
                        coroutineScope {
                            pages.map { mData ->
                                async {
                                    try {
                                        kotlinx.coroutines.withTimeoutOrNull(5000L) {
                                            val req = MainPageRequest(mData.name, mData.data, mData.horizontalImages)
                                            p.getMainPage(1, req)?.items ?: emptyList()
                                        } ?: emptyList()
                                    } catch (e: Throwable) {
                                        Log.w("HRSL-Home", "Error in section ${mData.name} on ${p.name}: ${e.message}")
                                        emptyList()
                                    }
                                }
                            }.awaitAll().flatten()
                        }
                    }

                    val localFiltered = com.v1b3.hrsl.core.filter.ContentFilter.filterSections(loadedSections, p.name)
                    val verifiedSections = if (com.v1b3.hrsl.core.filter.ContentFilter.isScraperProvider(p.name)) {
                        val allTitles = localFiltered.flatMap { it.list }.map { it.name }.distinct()
                        if (allTitles.isNotEmpty()) {
                            val legitSet = try {
                                kotlinx.coroutines.withTimeoutOrNull(4000L) {
                                    com.v1b3.hrsl.core.filter.ImdbVerifier.batchVerify(allTitles)
                                } ?: emptySet()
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
                        } else {
                            localFiltered
                        }
                    } else {
                        localFiltered
                    }

                    // Apply cross-section deduplication and prune thin rails (< 2 items) exclusively for Aura Cinema
                    val cleanSections = if (p.name.contains("Aura", ignoreCase = true)) {
                        com.v1b3.hrsl.core.filter.ContentFilter.deduplicateAndPruneSections(
                            verifiedSections,
                            p.name,
                            minItemsPerSection = 2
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
                                error = e.message ?: "Failed loading catalog"
                            )
                        }
                    }
                }
            }
        }
    }

    // Top spotlight hero items cycling from active blocks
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

    // Build Unified Global Rails: interleaves rails across all providers and eliminates cross-rail duplicates
    val unifiedRails = remember(providerBlocks.toList(), selectedCategoryFilter) {
        val result = mutableListOf<UnifiedHomeRail>()

        // Helper to add clean rail with intra-rail deduplication (so no duplicate items within the same rail)
        fun addRailIfValid(
            id: String,
            title: String,
            badge: String,
            badgeColor: Color,
            rawItems: List<SearchResponse>,
            providerName: String,
            category: String
        ) {
            val seenInThisRail = mutableSetOf<String>()
            val uniqueList = mutableListOf<SearchResponse>()
            for (item in rawItems) {
                val canonKey = com.v1b3.hrsl.core.filter.ImdbVerifier.cleanTitleForCheck(item.name).lowercase()
                val urlKey = item.url.trim().lowercase()
                val dedupeKey = if (canonKey.isNotBlank()) canonKey else urlKey
                if (dedupeKey.isNotBlank() && seenInThisRail.add(dedupeKey)) {
                    uniqueList.add(item)
                }
            }
            if (uniqueList.isNotEmpty()) {
                result.add(
                    UnifiedHomeRail(
                        id = id,
                        title = title,
                        badge = badge,
                        badgeColor = badgeColor,
                        items = uniqueList,
                        providerName = providerName,
                        filterCategory = category
                    )
                )
            }
        }

        // Iterate through provider blocks and assemble unified thematic rails
        providerBlocks.forEach { block ->
            val pName = block.providerName
            val color = block.brandColor
            block.sections.forEachIndexed { sIdx, sec ->
                val secName = sec.name.trim()
                val friendlyTitle = com.v1b3.hrsl.core.filter.ContentFilter.formatSectionTitle(secName)
                val badgeName = com.v1b3.hrsl.core.providers.ProviderRegistry.getDisplayName(pName)

                // Categorize for chip filters
                val cat = when {
                    friendlyTitle.contains("trending", ignoreCase = true) || friendlyTitle.contains("top", ignoreCase = true) -> "Trending"
                    friendlyTitle.contains("bollywood", ignoreCase = true) || friendlyTitle.contains("south", ignoreCase = true) || friendlyTitle.contains("hindi", ignoreCase = true) -> "Bollywood & Indian"
                    friendlyTitle.contains("series", ignoreCase = true) || friendlyTitle.contains("tv", ignoreCase = true) -> "Series"
                    friendlyTitle.contains("anime", ignoreCase = true) -> "Anime"
                    friendlyTitle.contains("4k", ignoreCase = true) || friendlyTitle.contains("hollywood", ignoreCase = true) -> "Hollywood & 4K"
                    else -> "Movies"
                }

                addRailIfValid(
                    id = "${pName}_${secName}_$sIdx",
                    title = friendlyTitle,
                    badge = badgeName,
                    badgeColor = color,
                    rawItems = sec.list,
                    providerName = pName,
                    category = cat
                )
            }
        }

        // Apply category filter if not "All"
        if (selectedCategoryFilter == "All") {
            result
        } else {
            result.filter { rail ->
                when (selectedCategoryFilter) {
                    "Trending" -> rail.filterCategory == "Trending" || rail.title.contains("trending", ignoreCase = true) || rail.title.contains("top", ignoreCase = true)
                    "Bollywood" -> rail.filterCategory == "Bollywood & Indian" || rail.title.contains("bollywood", ignoreCase = true) || rail.title.contains("south", ignoreCase = true)
                    "Hollywood & 4K" -> rail.filterCategory == "Hollywood & 4K" || rail.providerName.contains("onyx", ignoreCase = true) || rail.title.contains("4k", ignoreCase = true)
                    "Series" -> rail.filterCategory == "Series" || rail.title.contains("series", ignoreCase = true) || rail.title.contains("show", ignoreCase = true)
                    "Anime" -> rail.filterCategory == "Anime" || rail.providerName.contains("kitsune", ignoreCase = true)
                    "Disney & Marvel" -> rail.providerName.contains("fable", ignoreCase = true) || rail.providerName.contains("apex", ignoreCase = true) || rail.providerName.contains("toon", ignoreCase = true)
                    else -> true
                }
            }
        }
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0D0D12))
                    .statusBarsPadding()
            ) {
                // Header Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "HRSL",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Black,
                            letterSpacing = 2.sp
                        ),
                        color = Color(0xFF00E5FF)
                    )

                    IconButton(
                        onClick = onNavigateToSearch,
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color.White.copy(alpha = 0.08f), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Category Filter Chips
                val categoryFilters = listOf("All", "Trending", "Bollywood", "Hollywood & 4K", "Series", "Anime", "Disney & Marvel")

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(categoryFilters) { cat ->
                        val isSelected = selectedCategoryFilter == cat

                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedCategoryFilter = cat },
                            label = {
                                Text(
                                    text = cat,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) Color.Black else Color.White
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = Color(0xFF1E1E2A),
                                selectedContainerColor = Color(0xFF00E5FF)
                            ),
                            border = null,
                            modifier = Modifier.height(30.dp)
                        )
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        if (primaryProviders.isEmpty() || (unifiedRails.isEmpty() && providerBlocks.all { it.isLoading })) {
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
                if (heroSpotlights.isNotEmpty() && selectedCategoryFilter == "All") {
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

                // 2. Unified Content Rails
                items(unifiedRails, key = { it.id }) { rail ->
                    UnifiedMediaRail(
                        rail = rail,
                        onItemClick = { item ->
                            onNavigateToDetails(rail.providerName, item.url)
                        }
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                }
            }
        }
    }
}

/**
 * Unified OTT Rail with Title, Item Count & Origin Badge
 */
@Composable
fun UnifiedMediaRail(
    rail: UnifiedHomeRail,
    onItemClick: (SearchResponse) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        // Rail Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(4.dp, 16.dp)
                        .background(rail.badgeColor, RoundedCornerShape(2.dp))
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = rail.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    ),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Minimalist Provider Origin Chip
            Surface(
                color = rail.badgeColor.copy(alpha = 0.15f),
                shape = RoundedCornerShape(6.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, rail.badgeColor.copy(alpha = 0.3f))
            ) {
                Text(
                    text = rail.badge,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = rail.badgeColor,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Horizontal Carousel of Media Posters
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(rail.items, key = { it.url.ifBlank { it.name } }) { item ->
                SearchMediaCard(item = item, onClick = { onItemClick(item) })
            }
        }
    }
}

/**
 * Swipeable Hero Pager cycling through #1 spotlight item from each provider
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

                // Cinematic Gradient Overlay
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color(0x66000000),
                                    Color(0xDD0D0D12),
                                    Color(0xFF0D0D12)
                                ),
                                startY = 60f
                            )
                        )
                )

                // Provider Badge (Top Right)
                Surface(
                    color = hero.brandColor.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(14.dp)
                ) {
                val heroDisplayName = com.v1b3.hrsl.core.providers.ProviderRegistry.getDisplayName(hero.providerName)
                Text(
                    text = heroDisplayName,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
                }

                // Spotlight Title & Play Button (Bottom)
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(16.dp)
                ) {
                    Text(
                        text = hero.item.name,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Black,
                            fontSize = 22.sp
                        ),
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
                            .size(if (isCurrent) 18.dp else 6.dp, 6.dp)
                            .clip(CircleShape)
                            .background(
                                if (isCurrent) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.25f)
                            )
                    )
                }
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
