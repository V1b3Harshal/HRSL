package com.v1b3.hrsl.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import com.v1b3.hrsl.core.subtitles.OnlineSubtitle
import com.v1b3.hrsl.core.subtitles.OnlineSubtitleManager
import com.v1b3.hrsl.core.subtitles.SrtParser
import com.v1b3.hrsl.core.subtitles.SubtitleCue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import java.io.File
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.v1b3.hrsl.core.model.StreamItem
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

data class PlayerTrack(
    val id: String,
    val language: String?,
    val label: String,
    val isSelected: Boolean,
    val trackGroup: androidx.media3.common.TrackGroup? = null,
    val trackIndex: Int = 0
)

data class VideoQualityTrack(
    val width: Int,
    val height: Int,
    val bitrate: Int,
    val label: String,
    val isSelected: Boolean,
    val trackGroup: androidx.media3.common.TrackGroup? = null,
    val trackIndex: Int = 0
)
data class DownloadedWebSubtitle(
    val id: String,
    val language: String,
    val releaseInfo: String,
    val file: File
)

enum class AspectRatioMode(val label: String, val mode: Int) {
    FIT("Fit (16:9)", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ZOOM("Zoom (Fill)", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL)
}

@OptIn(UnstableApi::class)
private fun buildStreamMediaSource(
    context: Context,
    item: StreamItem
): MediaSource {
    val mergedHeaders = item.headers.toMutableMap()

    val isNetmirror = item.url.contains("net52.cc", ignoreCase = true) ||
            item.url.contains("netmirror", ignoreCase = true) ||
            item.headers.any { it.value.contains("net52.cc", ignoreCase = true) }

    // 1. Inject NetMirror cookies ONLY for net52.cc/NetMirror streams
    if (isNetmirror) {
        try {
            val netmirrorCookies = android.webkit.CookieManager.getInstance().getCookie("https://net52.cc")
            val streamCookies = android.webkit.CookieManager.getInstance().getCookie(item.url)
            val combined = listOfNotNull(netmirrorCookies, streamCookies)
                .filter { it.isNotBlank() }
                .joinToString("; ")
            if (combined.isNotBlank()) {
                val existing = mergedHeaders["Cookie"] ?: mergedHeaders["cookie"]
                mergedHeaders["Cookie"] = if (existing != null) "$existing; $combined" else combined
            }
        } catch (_: Throwable) {}
    } else {
        // For MovieBox and other third-party CDNs (CloudFront), preserve signed cookies untampered
        try {
            val streamCookies = android.webkit.CookieManager.getInstance().getCookie(item.url)
            if (!streamCookies.isNullOrBlank() && !mergedHeaders.containsKey("Cookie") && !mergedHeaders.containsKey("cookie")) {
                mergedHeaders["Cookie"] = streamCookies
            }
        } catch (_: Throwable) {}
    }

    // 2. Ensure User-Agent is set
    if (!mergedHeaders.containsKey("User-Agent") && !mergedHeaders.containsKey("user-agent")) {
        mergedHeaders["User-Agent"] =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }

    // 3. Use CloudStream's app.baseClient + CNCVerse hd=on m3u8 interceptor
    val okHttpClient = com.lagradost.cloudstream3.app.baseClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            val req = chain.request()
            val urlStr = req.url.toString()
            if (isNetmirror && urlStr.contains(".m3u8")) {
                val currentCookie = req.header("Cookie") ?: ""
                val newCookie = if (currentCookie.isBlank()) "hd=on" else if (!currentCookie.contains("hd=on")) "$currentCookie; hd=on" else currentCookie
                val newReq = req.newBuilder()
                    .header("Cookie", newCookie)
                    .build()
                chain.proceed(newReq)
            } else {
                chain.proceed(req)
            }
        }
        .build()

    val okHttpDataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
        .setDefaultRequestProperties(mergedHeaders)
    android.util.Log.i("PlayerDebug", "DEBUG PLAYER: item.url=${item.url} mergedHeaders=$mergedHeaders")

    val dataSourceFactory = DefaultDataSource.Factory(context, okHttpDataSourceFactory)

    return when {
        item.format.equals("DASH", ignoreCase = true) || item.url.contains(".mpd") -> {
            DashMediaSource.Factory(dataSourceFactory)
                .createMediaSource(
                    MediaItem.Builder()
                        .setUri(Uri.parse(item.url))
                        .setMimeType(MimeTypes.APPLICATION_MPD)
                        .build()
                )
        }
        item.format.equals("M3U8", ignoreCase = true) || item.url.contains(".m3u8") -> {
            HlsMediaSource.Factory(dataSourceFactory)
                .createMediaSource(
                    MediaItem.Builder()
                        .setUri(Uri.parse(item.url))
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()
                )
        }
        else -> {
            ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri(Uri.parse(item.url)))
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun Media3PlayerSurface(
    streams: List<StreamItem>,
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialIndex: Int = 0,
    season: Int = 0,
    episode: Int = 0
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current

    var currentStreamIndex by remember {
        mutableIntStateOf(initialIndex.coerceIn(0, (streams.size - 1).coerceAtLeast(0)))
    }
    var isPlaying by remember { mutableStateOf(true) }
    var currentPosition by remember { mutableLongStateOf(0L) }
    var totalDuration by remember { mutableLongStateOf(0L) }
    var showControls by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }

    // Dialog sheets
    var showSourceSheet by remember { mutableStateOf(false) }
    var showAudioDialog by remember { mutableStateOf(false) }
    var showSubtitleDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var videoTracks by remember { mutableStateOf<List<VideoQualityTrack>>(emptyList()) }
    var selectedQualityLabel by remember { mutableStateOf("Auto") }

    var audioTracks by remember { mutableStateOf<List<PlayerTrack>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<PlayerTrack>>(emptyList()) }
    val scope = rememberCoroutineScope()
    var downloadedSubtitles by remember { mutableStateOf<List<DownloadedWebSubtitle>>(emptyList()) }
    var selectedWebSubId by remember { mutableStateOf<String?>(null) }
    var activeSubCues by remember { mutableStateOf<List<SubtitleCue>>(emptyList()) }

    // Online Subtitles State
    val initialSubQuery = remember(title, season, episode) {
        val showName = title
            .substringBefore(" - ")
            .substringBefore(" – ")
            .substringBefore(" : ")
            .replace(Regex("(?i)\\b(s\\d+e\\d+|season \\d+|episode \\d+).*"), "")
            .trim()
            .replace(Regex("[^a-zA-Z0-9]+"), ".")
            .trim('.')
            .lowercase()

        if (season > 0 && episode > 0) {
            val seTag = String.format(java.util.Locale.US, "s%02de%02d", season, episode)
            if (showName.isNotBlank()) "$showName.$seTag" else "video.$seTag"
        } else {
            val epMatch = Regex("(?i)(?:season\\s*(\\d+))?\\s*(?:episode|ep)\\s*(\\d+)").find(title)
            if (epMatch != null) {
                val sNum = epMatch.groupValues[1].toIntOrNull() ?: 1
                val eNum = epMatch.groupValues[2].toIntOrNull() ?: 1
                val seTag = String.format(java.util.Locale.US, "s%02de%02d", sNum, eNum)
                "$showName.$seTag"
            } else {
                showName.ifBlank { title.lowercase().replace(" ", ".") }
            }
        }
    }
    var showOnlineSubDialog by remember { mutableStateOf(false) }
    var onlineSubQuery by remember(initialSubQuery) { mutableStateOf(initialSubQuery) }
    var onlineSubResults by remember { mutableStateOf<List<OnlineSubtitle>>(emptyList()) }
    var isSearchingOnlineSubs by remember { mutableStateOf(false) }
    var isDownloadingSub by remember { mutableStateOf(false) }
    var selectedOnlineSubLang by remember { mutableStateOf("All") }
    var onlineSubSearchTriggered by remember { mutableStateOf(false) }

    LaunchedEffect(showOnlineSubDialog) {
        if (showOnlineSubDialog && !onlineSubSearchTriggered) {
            onlineSubQuery = initialSubQuery
            onlineSubSearchTriggered = true
            isSearchingOnlineSubs = true

            // Both queries searched in parallel:
            // 1st style: snowpiercer.s01e05 (zero-padded)
            // 2nd style: snowpiercer.s01.e5 (dot separated, non-padded single digit)
            val q1 = initialSubQuery
            val q2 = if (season > 0 && episode > 0) {
                val cleanShow = initialSubQuery.substringBefore(".s").substringBefore("s0")
                val sTag = String.format(java.util.Locale.US, "s%02d", season)
                "$cleanShow.$sTag.e$episode"
            } else null

            val combined = withContext(Dispatchers.IO) {
                val job1 = async { OnlineSubtitleManager.searchSubtitles(q1) }
                val job2 = if (q2 != null && q2 != q1) async { OnlineSubtitleManager.searchSubtitles(q2) } else null

                val res1 = job1.await()
                val res2 = job2?.await() ?: emptyList()
                (res1 + res2).distinctBy { it.link }
            }

            onlineSubResults = combined
            isSearchingOnlineSubs = false
        }
    }
    var currentSpeed by remember { mutableFloatStateOf(1.0f) }
    var currentAspectMode by remember { mutableStateOf(AspectRatioMode.FIT) }

    // Gesture feedback indicators
    var gestureIndicatorText by remember { mutableStateOf<String?>(null) }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }

    // Clear gesture indicator after 1.5s
    LaunchedEffect(gestureIndicatorText) {
        if (gestureIndicatorText != null) {
            delay(1500)
            gestureIndicatorText = null
        }
    }

    // Auto-hide controls after 4.5s
    LaunchedEffect(showControls, isPlaying) {
        if (showControls && isPlaying) {
            delay(4500)
            showControls = false
        }
    }

    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    // Initialize ExoPlayer with NextLib FFmpeg decoders
    val exoPlayer = remember(streams) {
        val renderersFactory = FixedNextRenderersFactory(context)
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        ExoPlayer.Builder(context, renderersFactory)
            .build()
            .apply {
                setMediaSource(buildStreamMediaSource(context, streams[currentStreamIndex]))
                prepare()
                playWhenReady = true
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) {
                        isPlaying = playing
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        isBuffering = state == Player.STATE_BUFFERING
                        if (state == Player.STATE_READY) {
                            totalDuration = duration.coerceAtLeast(0L)
                        }
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        android.util.Log.e("HRSL-Player", "Playback error: ${error.errorCodeName} (${error.errorCode}): ${error.message}", error)
                        gestureIndicatorText = "Error: ${error.errorCodeName}"
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        val audios = mutableListOf<PlayerTrack>()
                        val subs = mutableListOf<PlayerTrack>()
                        val vids = mutableListOf<VideoQualityTrack>()

                        for (group in tracks.groups) {
                            val type = group.type
                            for (i in 0 until group.length) {
                                val format = group.getTrackFormat(i)
                                val trackId = format.id ?: "$i"
                                val lang = format.language
                                val label = format.label ?: lang ?: "Track ${i + 1}"
                                val isSelected = group.isTrackSelected(i)

                                if (type == C.TRACK_TYPE_AUDIO) {
                                    audios.add(PlayerTrack(trackId, lang, label, isSelected, group.mediaTrackGroup, i))
                                } else if (type == C.TRACK_TYPE_TEXT) {
                                    subs.add(PlayerTrack(trackId, lang, label, isSelected, group.mediaTrackGroup, i))
                                } else if (type == C.TRACK_TYPE_VIDEO) {
                                    val h = format.height
                                    val w = format.width
                                    val br = format.bitrate
                                    val vLabel = if (h > 0) "${h}p" else format.label ?: "Quality ${i + 1}"
                                    vids.add(VideoQualityTrack(w, h, br, vLabel, isSelected, group.mediaTrackGroup, i))
                                }
                            }
                        }

                        audioTracks = audios
                        subtitleTracks = subs
                        videoTracks = vids.distinctBy { it.label }.sortedByDescending { it.height }
                        // Auto-lock selected web subtitle track into trackSelectionParameters
                        val activeWebSub = downloadedSubtitles.firstOrNull { it.id == selectedWebSubId }
                        if (activeWebSub != null) {
                            for (group in tracks.groups) {
                                if (group.type == C.TRACK_TYPE_TEXT) {
                                    for (i in 0 until group.length) {
                                        val fmt = group.getTrackFormat(i)
                                        if (fmt.label?.contains("Web") == true || fmt.language?.equals(activeWebSub.language, true) == true) {
                                            this@apply.trackSelectionParameters = this@apply.trackSelectionParameters.buildUpon()
                                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                                .setOverrideForType(
                                                    androidx.media3.common.TrackSelectionOverride(
                                                        group.mediaTrackGroup,
                                                        listOf(i)
                                                    )
                                                )
                                                .build()
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }
                })
            }
    }

    /**
     * CloudStream-style source switching: hot-swap the media source mid-playback
     * while resuming at the exact same playback position.
     */
    fun applyWebSubtitle(webSub: DownloadedWebSubtitle?) {
        if (webSub != null && webSub.file.exists()) {
            try {
                val cues = SrtParser.parse(webSub.file.readText())
                activeSubCues = cues
                selectedWebSubId = webSub.id
            } catch (e: Throwable) {
                android.util.Log.e("HRSL-Subtitles", "Failed to parse subtitle: ${e.message}")
            }
        } else {
            activeSubCues = emptyList()
            selectedWebSubId = null
        }
    }

    fun switchToSource(index: Int) {
        if (index !in streams.indices || index == currentStreamIndex) return
        val resumePos = exoPlayer.currentPosition
        val wasPlaying = isPlaying
        currentStreamIndex = index
        exoPlayer.setMediaSource(buildStreamMediaSource(context, streams[index]))
        exoPlayer.seekTo(resumePos)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = wasPlaying
        val q = streams[index].quality
        gestureIndicatorText = if (q != null && q.isNotBlank()) "Source: ${q}p" else "Source switched"
    }

    // Position tracker tick
    LaunchedEffect(exoPlayer, isPlaying) {
        while (isPlaying) {
            currentPosition = exoPlayer.currentPosition.coerceAtLeast(0L)
            totalDuration = exoPlayer.duration.coerceAtLeast(0L)
            delay(100)
        }
    }
    val currentCueText = remember(currentPosition, activeSubCues) {
        if (activeSubCues.isEmpty()) null
        else activeSubCues.firstOrNull { currentPosition in it.startMs..it.endMs }?.text
    }

    // Lifecycle handling (auto-landscape on enter, restore orientation, pause on background, release on exit)
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val originalOrientation = activity?.requestedOrientation ?: android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> exoPlayer.pause()
                Lifecycle.Event.ON_RESUME -> if (isPlaying) exoPlayer.play()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            activity?.requestedOrientation = originalOrientation
            lifecycleOwner.lifecycle.removeObserver(observer)
            exoPlayer.release()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            // Gesture Controls (Left = Brightness, Right = Volume)
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, dragAmount ->
                    val isLeftSide = change.position.x < size.width / 2f
                    if (isLeftSide && activity != null) {
                        // Adjust Screen Brightness
                        val lp = activity.window.attributes
                        val currentBrightness = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
                        val delta = -dragAmount / size.height
                        val newBrightness = (currentBrightness + delta).coerceIn(0.01f, 1.0f)
                        lp.screenBrightness = newBrightness
                        activity.window.attributes = lp
                        gestureIndicatorText = "Brightness: ${(newBrightness * 100).toInt()}%"
                    } else {
                        // Adjust Volume
                        val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        val delta = if (dragAmount < 0) 1 else -1
                        val newVol = (currentVol + delta).coerceIn(0, maxVolume)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
                        gestureIndicatorText = "Volume: ${(newVol * 100 / maxVolume)}%"
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { offset ->
                        if (offset.x < size.width / 2f) {
                            exoPlayer.seekTo((exoPlayer.currentPosition - 10000).coerceAtLeast(0L))
                            gestureIndicatorText = "-10s"
                        } else {
                            exoPlayer.seekTo((exoPlayer.currentPosition + 10000).coerceAtMost(exoPlayer.duration))
                            gestureIndicatorText = "+10s"
                        }
                    },
                    onTap = {
                        showControls = !showControls
                    }
                )
            }
    ) {
        // Video Viewport with AspectRatio Mode
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                    resizeMode = currentAspectMode.mode
                    subtitleView?.apply {
                        setUserDefaultStyle()
                        setUserDefaultTextSize()
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    playerViewRef = this
                }
            },
            update = { view ->
                view.resizeMode = currentAspectMode.mode
            },
            modifier = Modifier.fillMaxSize()
        )
        // Independent Subtitle Text Overlay (100% decouple from player lifecycle)
        if (!currentCueText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (showControls) 96.dp else 28.dp)
                    .background(Color.Black.copy(alpha = 0.75f), shape = RoundedCornerShape(6.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = currentCueText,
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    lineHeight = 22.sp
                )
            }
        }

        // Gesture Feedback Indicator Toast Overlay
        if (gestureIndicatorText != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.75f), shape = RoundedCornerShape(12.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Text(
                    text = gestureIndicatorText!!,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White
                )
            }
        }

        // Buffering Indicator
        if (isBuffering) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Custom Overlay Controls
        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
            ) {
                // Top App Bar with Title, Back & Quick Action Icons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            maxLines = 1
                        )
                    }

                    // Action Icons (Sources, Audio, Subtitles, Aspect, Speed)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        // Source Selector (CloudStream-style mirror/quality switcher)
                        IconButton(onClick = { showSourceSheet = true }) {
                            Icon(
                                imageVector = Icons.Default.VideoLibrary,
                                contentDescription = "Sources",
                                tint = if (streams.size > 1) MaterialTheme.colorScheme.primary else Color.White
                            )
                        }

                        // Audio Track Selector
                        IconButton(onClick = { showAudioDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.Audiotrack,
                                contentDescription = "Audio Tracks",
                                tint = if (audioTracks.isNotEmpty()) MaterialTheme.colorScheme.primary else Color.White
                            )
                        }

                        // Subtitles Selector
                        IconButton(onClick = { showSubtitleDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.Subtitles,
                                contentDescription = "Subtitles",
                                tint = if (subtitleTracks.any { it.isSelected }) MaterialTheme.colorScheme.primary else Color.White
                            )
                        }

                        // Video Quality Selector (1080p, 720p, 480p, Auto)
                        IconButton(onClick = { showQualityDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.HighQuality,
                                contentDescription = "Video Quality",
                                tint = if (selectedQualityLabel != "Auto") MaterialTheme.colorScheme.primary else Color.White
                            )
                        }

                        // Aspect Ratio Cycle
                        IconButton(onClick = {
                            currentAspectMode = when (currentAspectMode) {
                                AspectRatioMode.FIT -> AspectRatioMode.ZOOM
                                AspectRatioMode.ZOOM -> AspectRatioMode.STRETCH
                                AspectRatioMode.STRETCH -> AspectRatioMode.FIT
                            }
                            playerViewRef?.resizeMode = currentAspectMode.mode
                            gestureIndicatorText = currentAspectMode.label
                        }) {
                            Icon(
                                imageVector = Icons.Default.AspectRatio,
                                contentDescription = "Aspect Ratio",
                                tint = Color.White
                            )
                        }

                        // Playback Speed
                        IconButton(onClick = { showSpeedDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.Speed,
                                contentDescription = "Speed",
                                tint = Color.White
                            )
                        }
                    }
                }

                // Center Play/Pause & Skip Controls
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { exoPlayer.seekTo((exoPlayer.currentPosition - 10000).coerceAtLeast(0L)) }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Replay10,
                            contentDescription = "Rewind 10s",
                            tint = Color.White,
                            modifier = Modifier.size(46.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            when {
                                exoPlayer.playerError != null || exoPlayer.playbackState == Player.STATE_IDLE -> {
                                    exoPlayer.prepare()
                                    exoPlayer.play()
                                }
                                exoPlayer.playbackState == Player.STATE_ENDED -> {
                                    exoPlayer.seekTo(0)
                                    exoPlayer.play()
                                }
                                exoPlayer.isPlaying -> {
                                    exoPlayer.pause()
                                }
                                else -> {
                                    exoPlayer.play()
                                }
                            }
                        },
                        modifier = Modifier
                            .size(72.dp)
                            .background(MaterialTheme.colorScheme.primary, shape = MaterialTheme.shapes.extraLarge)
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(40.dp)
                        )
                    }

                    IconButton(
                        onClick = { exoPlayer.seekTo((exoPlayer.currentPosition + 10000).coerceAtMost(exoPlayer.duration)) }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Forward10,
                            contentDescription = "Forward 10s",
                            tint = Color.White,
                            modifier = Modifier.size(46.dp)
                        )
                    }
                }

                // Bottom Timeline Slider & Duration
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatDuration(currentPosition),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )
                        Text(
                            text = formatDuration(totalDuration),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.LightGray
                        )
                    }

                    Slider(
                        value = if (totalDuration > 0) currentPosition.toFloat() / totalDuration else 0f,
                        onValueChange = { fraction ->
                            currentPosition = (fraction * totalDuration).toLong()
                        },
                        onValueChangeFinished = {
                            exoPlayer.seekTo(currentPosition)
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    // Source Selector Bottom Sheet (CloudStream "select source" equivalent)
    if (showSourceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSourceSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                Text(
                    text = "Select Source",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.padding(bottom = 12.dp)
                )

                LazyColumn(modifier = Modifier.navigationBarsPadding()) {
                    items(streams.size) { index ->
                        val s = streams[index]
                        val isSelected = index == currentStreamIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    switchToSource(index)
                                    showSourceSheet = false
                                }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = s.name?.takeIf { it.isNotBlank() } ?: "Source ${index + 1}",
                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White
                                )
                                Text(
                                    text = buildString {
                                        s.quality?.takeIf { it.isNotBlank() }?.let { append("${it}p") }
                                        if (s.format.isNotBlank()) {
                                            if (isNotEmpty()) append(" · ")
                                            append(s.format)
                                        }
                                    }.ifBlank { "Auto" },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Audio Tracks Selection Dialog
    if (showAudioDialog) {
        AlertDialog(
            onDismissRequest = { showAudioDialog = false },
            title = { Text(text = "Select Audio Track", color = Color.White) },
            text = {
                LazyColumn {
                    if (audioTracks.isEmpty()) {
                        item { Text(text = "No additional audio tracks found", color = Color.LightGray) }
                    } else {
                        items(audioTracks) { track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val builder = exoPlayer.trackSelectionParameters.buildUpon()
                                        if (track.language != null) {
                                            builder.setPreferredAudioLanguage(track.language)
                                        }
                                        if (track.trackGroup != null) {
                                            builder.setOverrideForType(
                                                androidx.media3.common.TrackSelectionOverride(
                                                    track.trackGroup,
                                                    listOf(track.trackIndex)
                                                )
                                            )
                                        }
                                        exoPlayer.trackSelectionParameters = builder.build()
                                        gestureIndicatorText = "Audio: ${track.label}"
                                        showAudioDialog = false
                                    }
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(text = track.label, color = Color.White)
                                if (track.isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAudioDialog = false }) {
                    Text(text = "Close", color = MaterialTheme.colorScheme.primary)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    // Subtitle Tracks Selection Dialog
    if (showSubtitleDialog) {
        AlertDialog(
            onDismissRequest = { showSubtitleDialog = false },
            title = { Text(text = "Select Subtitles", color = Color.White) },
            text = {
                LazyColumn {
                    // Search Subtitles on Web Action
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showSubtitleDialog = false
                                    showOnlineSubDialog = true
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Public,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Search Subtitles on Web",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                Text(
                                    text = "Download .srt from SubSource / Web",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp
                                )
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                    // Section 1: Downloaded from Web (if any exist)
                    if (downloadedSubtitles.isNotEmpty()) {
                        item {
                            Text(
                                text = "Downloaded from Web",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                            )
                        }

                        items(downloadedSubtitles) { webSub ->
                            val isChosen = selectedWebSubId == webSub.id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (isChosen) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                        else Color.Transparent
                                    )
                                    .clickable {
                                        selectedWebSubId = webSub.id
                                        applyWebSubtitle(webSub)
                                        showSubtitleDialog = false
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Public,
                                        contentDescription = null,
                                        tint = if (isChosen) MaterialTheme.colorScheme.primary else Color.Gray,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = "${webSub.language} (Web)",
                                            color = Color.White,
                                            fontWeight = if (isChosen) FontWeight.Bold else FontWeight.Normal,
                                            fontSize = 14.sp
                                        )
                                        Text(
                                            text = webSub.releaseInfo,
                                            color = Color.Gray,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (isChosen) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Active",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            try { webSub.file.delete() } catch (_: Throwable) {}
                                            val remaining = downloadedSubtitles.filter { it.id != webSub.id }
                                            downloadedSubtitles = remaining
                                            if (selectedWebSubId == webSub.id) {
                                                selectedWebSubId = null
                                                applyWebSubtitle(null)
                                            }
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Delete",
                                            tint = Color.Red.copy(alpha = 0.85f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }

                    // Section 2: Stream Tracks
                    item {
                        Text(
                            text = "Stream Tracks",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.LightGray,
                            modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)
                        )
                    }

                    // Option to turn off
                    item {
                        val isOff = selectedWebSubId == null && !subtitleTracks.any { it.isSelected }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedWebSubId = null
                                    applyWebSubtitle(null)
                                    showSubtitleDialog = false
                                }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "Off", color = Color.White)
                            if (isOff) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    items(subtitleTracks) { track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedWebSubId = null
                                    applyWebSubtitle(null)
                                    val builder = exoPlayer.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                    if (track.language != null) {
                                        builder.setPreferredTextLanguage(track.language)
                                    }
                                    if (track.trackGroup != null) {
                                        builder.setOverrideForType(
                                            androidx.media3.common.TrackSelectionOverride(
                                                track.trackGroup,
                                                listOf(track.trackIndex)
                                            )
                                        )
                                    }
                                    exoPlayer.trackSelectionParameters = builder.build()
                                    gestureIndicatorText = "Subtitles: ${track.label}"
                                    showSubtitleDialog = false
                                }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = track.label, color = Color.White)
                            if (selectedWebSubId == null && track.isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSubtitleDialog = false }) {
                    Text(text = "Close", color = MaterialTheme.colorScheme.primary)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }
    // Online Subtitles Search & Download Dialog
    if (showOnlineSubDialog) {
        AlertDialog(
            onDismissRequest = { showOnlineSubDialog = false },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Online Subtitles", color = Color.White, fontWeight = FontWeight.Bold)
                    if (isDownloadingSub) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp
                        )
                    }
                }
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = onlineSubQuery,
                        onValueChange = { onlineSubQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("Search title...", color = Color.Gray) },
                        trailingIcon = {
                            IconButton(onClick = {
                                scope.launch {
                                    isSearchingOnlineSubs = true
                                    onlineSubResults = OnlineSubtitleManager.searchSubtitles(onlineSubQuery)
                                    isSearchingOnlineSubs = false
                                }
                            }) {
                                Icon(Icons.Default.Search, contentDescription = "Search", tint = MaterialTheme.colorScheme.primary)
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    if (isSearchingOnlineSubs) {
                        Box(modifier = Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    } else if (onlineSubResults.isEmpty()) {
                        Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = "No subtitles found. Try editing the title search.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        val languages = remember(onlineSubResults) {
                            listOf("All") + onlineSubResults.map { it.language }.distinct().sorted()
                        }

                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                        ) {
                            items(languages) { lang ->
                                FilterChip(
                                    selected = selectedOnlineSubLang == lang,
                                    onClick = { selectedOnlineSubLang = lang },
                                    label = { Text(text = lang, fontSize = 12.sp) }
                                )
                            }
                        }

                        val filteredResults = remember(onlineSubResults, selectedOnlineSubLang) {
                            if (selectedOnlineSubLang == "All") onlineSubResults
                            else onlineSubResults.filter { it.language.equals(selectedOnlineSubLang, ignoreCase = true) }
                        }

                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(filteredResults) { sub ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                        .clickable {
                                            if (!isDownloadingSub) {
                                                scope.launch {
                                                    isDownloadingSub = true
                                                    val file = OnlineSubtitleManager.downloadSubtitle(context, sub)
                                                    isDownloadingSub = false
                                                    if (file != null) {
                                                        val newSub = DownloadedWebSubtitle(
                                                            id = "${sub.language}_${System.currentTimeMillis()}",
                                                            language = sub.language,
                                                            releaseInfo = sub.releaseInfo,
                                                            file = file
                                                        )
                                                        val updatedList = downloadedSubtitles + newSub
                                                        downloadedSubtitles = updatedList
                                                        selectedWebSubId = newSub.id
                                                        applyWebSubtitle(newSub)
                                                        showOnlineSubDialog = false
                                                    }
                                                }
                                            }
                                        }
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = sub.language,
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp
                                            )
                                            if (sub.isHearingImpaired) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = "HI",
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier
                                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = sub.releaseInfo,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = "Download Subtitle",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showOnlineSubDialog = false }) {
                    Text(text = "Close", color = MaterialTheme.colorScheme.primary)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    // Playback Speed Dialog
    if (showSpeedDialog) {
        AlertDialog(
            onDismissRequest = { showSpeedDialog = false },
            title = { Text(text = "Playback Speed", color = Color.White) },
            text = {
                val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                Column {
                    speeds.forEach { spd ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    currentSpeed = spd
                                    exoPlayer.setPlaybackSpeed(spd)
                                    showSpeedDialog = false
                                }
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(text = "${spd}x", color = Color.White)
                            if (currentSpeed == spd) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSpeedDialog = false }) {
                    Text(text = "Close", color = MaterialTheme.colorScheme.primary)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    // Video Quality Selection Dialog
    if (showQualityDialog) {
        AlertDialog(
            onDismissRequest = { showQualityDialog = false },
            title = { Text(text = "Video Quality", color = Color.White) },
            text = {
                LazyColumn {
                    // Auto option
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedQualityLabel = "Auto"
                                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                        .buildUpon()
                                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                        .clearVideoSizeConstraints()
                                        .build()
                                    gestureIndicatorText = "Quality: Auto"
                                    showQualityDialog = false
                                }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "Auto (Recommended)", color = Color.White)
                            if (selectedQualityLabel == "Auto") {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    items(videoTracks) { track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedQualityLabel = track.label
                                    val builder = exoPlayer.trackSelectionParameters
                                        .buildUpon()
                                        .setMaxVideoSize(track.width, track.height)
                                        .setMinVideoSize(track.width, track.height)
                                    if (track.trackGroup != null) {
                                        builder.setOverrideForType(
                                            androidx.media3.common.TrackSelectionOverride(
                                                track.trackGroup,
                                                listOf(track.trackIndex)
                                            )
                                        )
                                    }
                                    exoPlayer.trackSelectionParameters = builder.build()
                                    gestureIndicatorText = "Quality: ${track.label}"
                                    showQualityDialog = false
                                }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = track.label, color = Color.White)
                            if (selectedQualityLabel == track.label) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showQualityDialog = false }) {
                    Text(text = "Close", color = MaterialTheme.colorScheme.primary)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }
}

private fun formatDuration(millis: Long): String {
    val totalSeconds = (millis / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val hours = minutes / 60
    val remMinutes = minutes % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, remMinutes, seconds)
    } else {
        "%02d:%02d".format(remMinutes, seconds)
    }
}
