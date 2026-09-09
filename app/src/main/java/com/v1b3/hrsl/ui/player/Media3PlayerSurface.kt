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

enum class AspectRatioMode(val label: String, val mode: Int) {
    FIT("Fit (16:9)", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ZOOM("Zoom (Fill)", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL)
}

@OptIn(UnstableApi::class)
private fun buildStreamMediaSource(context: Context, item: StreamItem): MediaSource {
    val mergedHeaders = item.headers.toMutableMap()

    // 1. Inject WebView CookieManager cookies from both net52.cc and stream host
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
            if (urlStr.contains(".m3u8")) {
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
    initialIndex: Int = 0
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
        val renderersFactory = NextRenderersFactory(context)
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
                    }
                })
            }
    }

    /**
     * CloudStream-style source switching: hot-swap the media source mid-playback
     * while resuming at the exact same playback position.
     */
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
            delay(500)
        }
    }

    // Lifecycle handling (pause on background, release on exit)
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> exoPlayer.pause()
                Lifecycle.Event.ON_RESUME -> if (isPlaying) exoPlayer.play()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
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
                            if (isPlaying) exoPlayer.pause() else exoPlayer.play()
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
                    // Option to turn off
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                        .buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        .build()
                                    showSubtitleDialog = false
                                }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(text = "Off", color = Color.White)
                            if (!subtitleTracks.any { it.isSelected }) {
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
                            horizontalArrangement = Arrangement.SpaceBetween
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
            },
            confirmButton = {
                TextButton(onClick = { showSubtitleDialog = false }) {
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
