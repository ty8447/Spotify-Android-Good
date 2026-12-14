package com.taehagen.spotifygood.ui.screens.wrapped

import android.graphics.Color as AndroidColor
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.taehagen.spotifygood.data.callOffMain
import com.taehagen.spotifygood.data.rpcArgs
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import com.taehagen.spotifygood.ui.screens.video.VideoSource
import kotlinx.serialization.json.put

/**
 * A Wrapped video filling its box: a plain [url] (a song's Canvas) or Spotify's own [manifestId]
 * (HLS with its keys, as music videos). Shows [poster] until it plays, and if it can't.
 */
@Composable
internal fun WrappedVideo(modifier: Modifier = Modifier, url: String? = null, manifestId: String? = null, poster: String? = null, active: Boolean = true, muted: Boolean = true) {
    val context = LocalContext.current
    val graph = rememberAppGraph()
    var source by remember(url, manifestId) { mutableStateOf(url?.let { VideoSource(manifestUrl = it) }) }
    LaunchedEffect(url, manifestId) {
        if (url == null && manifestId != null) {
            source = runCatching { graph.rpc.callOffMain<VideoSource>("catalog.wrappedVideo", rpcArgs { put("manifestId", manifestId) }) }
                .onFailure { Log.w("Wrapped", "video: ${it.message?.take(120)}") }.getOrNull()
        }
    }
    Box(modifier) {
        poster?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        val s = source ?: return@Box
        val player = remember(s) {
            val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(s.headers)
            ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(http)).build().apply {
                repeatMode = Player.REPEAT_MODE_ONE
                val item = MediaItem.Builder().setUri(s.manifestUrl)
                if (s.licenseUrl.isNotEmpty()) {
                    item.setMimeType(MimeTypes.APPLICATION_M3U8).setDrmConfiguration(
                        MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).setLicenseUri(s.licenseUrl).setLicenseRequestHeaders(s.headers).build(),
                    )
                }
                setMediaItem(item.build())
                prepare()
            }
        }
        // With sound it takes the audio focus, so music playing on this phone pauses.
        LaunchedEffect(player, muted) {
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), !muted)
        }
        var started by remember { mutableStateOf(true) }
        LifecycleStartEffect(player) {
            started = true
            onStopOrDispose { started = false }
        }
        DisposableEffect(player) { onDispose { player.release() } }
        SideEffect {
            player.volume = if (muted) 0f else 1f
            player.playWhenReady = active && started
        }
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM; setShutterBackgroundColor(AndroidColor.TRANSPARENT) } },
            update = { it.player = player },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** The feed's videos (artists' messages, the editors' picks) full screen, swiped vertically from [start]. */
@Composable
internal fun WrappedVideos(videos: List<WrappedTile>, start: Int, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val pager = rememberPagerState(initialPage = start) { videos.size }
            var muted by remember { mutableStateOf(false) }
            VerticalPager(pager, Modifier.fillMaxSize()) { page ->
                val v = videos[page]
                Box(Modifier.fillMaxSize().clickable(onClickLabel = if (muted) "Unmute" else "Mute") { muted = !muted }) {
                    WrappedVideo(Modifier.fillMaxSize(), manifestId = v.manifestId, poster = v.image, active = pager.settledPage == page, muted = muted)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.7f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f))))
                    Text(
                        v.title, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 3,
                        modifier = Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(20.dp),
                    )
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.safeDrawingPadding().align(Alignment.TopStart)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
            }
        }
    }
}
