package com.taehagen.spotifygood.ui.screens.wrapped

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.taehagen.spotifygood.data.callOffMain
import com.taehagen.spotifygood.model.MediaRef
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import java.io.File
import kotlin.coroutines.resume

private val Scrim = Color(0x991F1F1F)

/**
 * The account's Wrapped, as Spotify tells it: one card per screen, swiped up, each with its own
 * animation and a preview of one of the year's songs.
 */
@Composable
internal fun WrappedStoriesDialog(topSongs: MediaRef?, onOpen: (MediaRef) -> Unit, onDismiss: () -> Unit) {
    val graph = rememberAppGraph()
    var cards by remember { mutableStateOf<List<WrappedCard>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failed = false
        runCatching { graph.rpc.callOffMain<WrappedStories>("catalog.wrappedStories") }
            .onSuccess { s -> cards = withContext(Dispatchers.Default) { s.cards.mapNotNull(::wrappedCard) } }
            .onFailure {
                Log.w("Wrapped", "stories: ${it.message?.take(160)}")
                failed = true
            }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xFF121212))) {
            val list = cards
            if (!list.isNullOrEmpty()) {
                Stories(list, topSongs, onOpen, onDismiss)
                return@Box
            }
            if (failed || list != null) {
                Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Your Wrapped couldn't be loaded.", color = Color.White)
                    TextButton(onClick = {
                        cards = null
                        attempt++
                    }) { Text("Try again") }
                }
            } else {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            }
            RoundButton(onDismiss, "Close your Wrapped", Icons.AutoMirrored.Rounded.ArrowBack, Modifier.align(Alignment.TopStart))
        }
    }
}

@Composable
private fun RoundButton(onClick: () -> Unit, label: String, icon: ImageVector, modifier: Modifier = Modifier) {
    FilledIconButton(
        onClick = onClick,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Scrim, contentColor = Color.White),
        modifier = modifier.safeDrawingPadding().padding(12.dp),
    ) { Icon(icon, contentDescription = label) }
}

@Composable
private fun Stories(cards: List<WrappedCard>, topSongs: MediaRef?, onOpen: (MediaRef) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    val coroutines = rememberCoroutineScope()
    val pager = rememberPagerState { cards.size }
    val card = cards[pager.settledPage]
    var muted by remember { mutableStateOf(false) }
    // The card's own song, or the one picked on it (a genre, an album…).
    var audio by remember(pager.settledPage) { mutableStateOf(card.audio) }
    val beats = remember { MutableSharedFlow<Boolean>(extraBufferCapacity = 4) }
    // A video card has its own sound.
    StoryAudio(audio.takeIf { card.template != "video" }, muted, beats)

    // The next cards' animations and pictures, so they start as soon as they are swiped to.
    LaunchedEffect(pager.settledPage) {
        (1..2).mapNotNull { cards.getOrNull(pager.settledPage + it) }.forEach { WrappedAssets.prefetch(context, it.background) }
    }
    var capturing by remember { mutableStateOf(false) }
    var asking by remember(pager.settledPage) { mutableStateOf(false) }
    VerticalPager(pager, Modifier.fillMaxSize(), key = { cards[it].id }) { page ->
        val c = cards[page]
        Box(Modifier.fillMaxSize().background(wrappedColor(c.backgroundColor, Color(0xFF1F1F1F))).semantics { contentDescription = c.title }) {
            // Started only once the card is the one on screen.
            if (page == pager.settledPage) {
                c.background?.let { WrappedRive(it, Modifier.fillMaxSize(), beats = beats, bpm = c.audio.obj("beats").float("bpm") ?: 0f) }
                WrappedCardContent(c, WrappedScope(muted, play = { picked -> if (picked != null) audio = picked }, asking = { asking = it }))
            }
        }
    }
    if (capturing) return
    Box(Modifier.fillMaxSize()) {
        RoundButton(onDismiss, "Close your Wrapped", Icons.AutoMirrored.Rounded.ArrowBack, Modifier.align(Alignment.TopStart))
        audio.obj("displayInfo")?.let { song ->
            Text(
                listOfNotNull(song.str("title"), song.str("subtitle")).joinToString(" • "), color = Color.White, fontSize = 12.sp, maxLines = 1,
                modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 20.dp).clip(CircleShape).background(Scrim)
                    .padding(horizontal = 14.dp, vertical = 7.dp).widthIn(max = 180.dp).basicMarquee(),
            )
        }
        RoundButton(
            { muted = !muted }, if (muted) "Unmute" else "Mute",
            if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, Modifier.align(Alignment.TopEnd),
        )
        if (pager.settledPage < cards.lastIndex && !asking) {
            RoundButton({ coroutines.launch { pager.animateScrollToPage(pager.settledPage + 1) } }, "Next", Icons.Rounded.KeyboardArrowDown, Modifier.align(Alignment.BottomStart))
        }
        if (topSongs != null && card.id.startsWith("top-songs-playlist")) {
            StoryButton("Open playlist", Modifier.align(Alignment.BottomCenter)) {
                onDismiss()
                onOpen(topSongs)
            }
        } else if (card.shareable && window != null && !asking) {
            StoryButton("Share this story", Modifier.align(Alignment.BottomCenter)) {
                coroutines.launch {
                    // Without the buttons: a few frames for them to leave the screen.
                    capturing = true
                    repeat(3) { withFrameNanos { } }
                    val image = capture(window)
                    capturing = false
                    image?.let { share(context, it, card.title) }
                }
            }
        }
    }
}

@Composable
private fun StoryButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF1F1F1F)),
        modifier = modifier.safeDrawingPadding().padding(bottom = 14.dp),
    ) { Text(label) }
}

/** Loops the preview [audio] while the story is on screen and reports its beats. */
@Composable
private fun StoryAudio(audio: JsonObject?, muted: Boolean, beats: MutableSharedFlow<Boolean>) {
    val context = LocalContext.current
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            // Takes the audio focus: music playing on this phone pauses (another device's goes on).
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            repeatMode = Player.REPEAT_MODE_ONE
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleStartEffect(player) {
        player.playWhenReady = true
        onStopOrDispose { player.playWhenReady = false }
    }
    SideEffect { player.volume = if (muted) 0f else 1f }
    val url = audio.str("url")
    // Cards of one story share their song: it plays on instead of starting over.
    LaunchedEffect(url) {
        if (url == null) {
            player.clearMediaItems()
        } else {
            player.setMediaItem(MediaItem.fromUri(url))
            player.prepare()
        }
    }
    LaunchedEffect(audio) {
        fun floats(key: String) = (audio.obj("beats")?.get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull }.orEmpty()
        val times = floats("times")
        val bars = floats("downbeats").toSet()
        if (times.isEmpty()) return@LaunchedEffect
        var last = 0f
        while (true) {
            withFrameNanos { }
            val now = player.currentPosition / 1000f
            if (player.isPlaying && now - last < 1f) times.lastOrNull { it <= now && it > last }?.let { beats.tryEmit(it in bars) }
            last = now
        }
    }
}

/** The story window as a picture. */
private suspend fun capture(window: Window): Bitmap? = suspendCancellableCoroutine { done ->
    val view = window.decorView
    val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    runCatching {
        PixelCopy.request(window, bitmap, { result -> if (done.isActive) done.resume(bitmap.takeIf { result == PixelCopy.SUCCESS }) }, Handler(Looper.getMainLooper()))
    }.onFailure { if (done.isActive) done.resume(null) }
}

/** Opens Android's share sheet with [image]. */
private suspend fun share(context: Context, image: Bitmap, title: String) {
    val file = withContext(Dispatchers.IO) {
        File(File(context.cacheDir, "wrapped").apply { mkdirs() }, "share.png").also { f -> f.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.profilephotos", file)
    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(title, uri)
    val chooser = Intent.createChooser(send, title)
    if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(chooser) }
}
