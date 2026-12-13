package com.taehagen.spotifygood.ui.screens.playlist

import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import kotlinx.coroutines.delay
import kotlinx.serialization.json.add
import kotlinx.serialization.json.putJsonArray
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.taehagen.spotifygood.model.MixStyles
import com.taehagen.spotifygood.model.MixTransition
import com.taehagen.spotifygood.model.PlaylistItem
import com.taehagen.spotifygood.model.best
import com.taehagen.spotifygood.playback.PlayRequest
import com.taehagen.spotifygood.ui.components.Artwork
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** Two songs of a mixed playlist and the transition between them (from song A's row). */
internal data class TransitionPair(
    val playlistUri: String,
    val a: PlaylistItem,
    val b: PlaylistItem,
    val aAttr: AudioAttr?,
    val bAttr: AudioAttr?,
    val canEdit: Boolean,
)

// Spotify's editor colors, one per layer.
private val VolumeBlue = Color(0xFF3DAEE0)
private val EqYellow = Color(0xFFF7C431)
private val FilterPink = Color(0xFFE88BEA)
private val FxWhite = Color(0xFFD9D9D9)
private val LoopOrange = Color(0xFFF59B23)
private val SpotifyGreen = Color(0xFF1ED760)

private data class StyleOption(val id: Int, val name: String)

private enum class Layer(val title: String, val color: Color, val beta: Boolean, val options: List<StyleOption>) {
    Volume(
        "Volume", VolumeBlue, false,
        listOf(
            6 to "Smooth crossfade", 7 to "Overlap", 5 to "Fade in fade out", 10 to "Cut in fade out", 9 to "Fade in cut out",
            1 to "Center cut", 2 to "Crossfade", 3 to "Slow in fast out", 4 to "Fast in slow out", 8 to "Switcheroo",
            11 to "Fade in fast out", 12 to "Fade in 1 bar cut out", 13 to "Overlap 1 bar cut out", 0 to "None",
        ).map { StyleOption(it.first, it.second) },
    ),
    Eq(
        "EQ", EqYellow, false,
        listOf(
            4 to "Center bass swap", 10 to "End bass swap", 11 to "Start bass swap", 1 to "3-band fade", 12 to "Quick bass cut",
            13 to "Long bass cut", 3 to "Bass crossfade", 2 to "Bass fade in", 15 to "Bass fade out", 14 to "Start fade out",
            7 to "Bass & mid swap", 8 to "Mid swap", 9 to "Hi swap", 0 to "None",
        ).map { StyleOption(it.first, it.second) },
    ),
    Filter(
        "Filter", FilterPink, false,
        listOf(
            0 to "None", 10 to "Low pass filter out", 9 to "Low pass filter in", 11 to "Low pass filter in low pass filter out",
            13 to "Low pass filter in high pass filter out", 6 to "High pass filter out", 5 to "High pass filter in",
            7 to "High pass filter in high pass filter out", 12 to "High pass filter in low pass filter out",
            14 to "High-pass filter half out", 1 to "Echo", 2 to "Reverb", 3 to "Riser", 4 to "Reverb riser", 8 to "Echo at end",
        ).map { StyleOption(it.first, it.second) },
    ),
    Effects(
        "Effects", FxWhite, true,
        listOf(
            0 to "None", 1 to "Reverb out center", 2 to "Reverb cut end", 3 to "Reverb out end", 4 to "Echo ½ cut end",
            5 to "Echo ½ out end", 6 to "Echo ¾ cut end", 7 to "Echo ¾ out end", 8 to "Delay ½ cut end", 9 to "Delay ¾ cut end",
            10 to "Echo 1 cut end", 11 to "Echo 1 out end",
        ).map { StyleOption(it.first, it.second) },
    ),
    Looping(
        "Looping", LoopOrange, true,
        listOf(0 to "None", 8 to "1 beat loop", 1 to "2 beat loop", 2 to "4 beat loop", 3 to "8 beat loop", 4 to "16 beat loop", 5 to "Loop halving")
            .map { StyleOption(it.first, it.second) },
    );

    fun of(s: MixStyles) = when (this) {
        Volume -> s.volume
        Eq -> s.eq
        Filter -> s.filter
        Effects -> s.fx
        Looping -> s.looping
    }

    fun with(s: MixStyles, id: Int) = when (this) {
        Volume -> s.copy(volume = id)
        Eq -> s.copy(eq = id)
        Filter -> s.copy(filter = id)
        Effects -> s.copy(fx = id)
        Looping -> s.copy(looping = id)
    }

    fun label(id: Int) = options.firstOrNull { it.id == id }?.name ?: "Custom"
}

private fun presetStyles(id: Int): MixStyles = MixTransition.presetStyles(id)

/** The presets in Spotify's order (Auto is -1). */
private val PRESETS = listOf(-1, 1, 3, 2, 17, 4, 11, 20, 21, 22, 0)

/** "02:20" (Spotify's mixed playlists pad the minutes). */
internal fun mmss(ms: Long): String {
    val s = ms / 1000
    return "%02d:%02d".format(s / 60, s % 60)
}

/** Whether two tempos are close enough to beat-match (±8 %, or half/double time). */
internal fun canBeatmatch(a: Float, b: Float): Boolean {
    if (a <= 0f || b <= 0f) return false
    return listOf(1f, 2f, 0.5f).any { k -> abs(a / (b * k) - 1f) <= 0.08f }
}

@Serializable
private data class SavedTransition(val transition: MixTransition? = null)

/** A song's level over time in three bands (Spotify's own, drawn by its editor). */
@Serializable
internal data class Wave(val windowMs: Double = 0.0, val lows: List<Int> = emptyList(), val mids: List<Int> = emptyList(), val highs: List<Int> = emptyList())

@Serializable
private data class Waves(val items: Map<String, Wave> = emptyMap())

/** What one edit changes: for undo and redo. */
private data class Edit(val preset: Int, val styles: MixStyles, val beatmatch: Boolean, val bars: Int)

/** Spotify's "Edit transition" page: presets, layers, beatmatching, duration; saved to the playlist. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransitionEditor(pair: TransitionPair, onDismiss: () -> Unit, onSaved: (MixTransition?) -> Unit, onAddToPlaylist: (List<String>) -> Unit) {
    val graph = rememberAppGraph()
    val scope = rememberCoroutineScope()
    val t = pair.a.transition
    val aTrack = pair.a.track
    val bTrack = pair.b.track
    val bpmA = pair.aAttr?.bpm?.toFloat()?.takeIf { it > 0 } ?: t?.bpmA ?: 0f
    val bpmB = pair.bAttr?.bpm?.toFloat()?.takeIf { it > 0 } ?: t?.bpmB ?: 0f
    val matchable = canBeatmatch(bpmA, bpmB)
    val initialPreset = if (t?.custom == true) t.presetId else -1
    val initialStyles = t?.styles?.takeIf { t.raw.isNotBlank() } ?: presetStyles(1)
    // 0: Spotify's default, A's last 5 seconds.
    val initial = remember { Edit(initialPreset, initialStyles, t?.beatmatched == true && matchable, t?.bars ?: 0) }
    var edit by remember { mutableStateOf(initial) }
    val undo = remember { mutableStateListOf<Edit>() }
    val redo = remember { mutableStateListOf<Edit>() }
    val (preset, styles, beatmatch, bars) = edit
    /** The transition as it would be saved, for the drawing. */
    var draft by remember { mutableStateOf(t) }
    var waves by remember { mutableStateOf<Map<String, Wave>>(emptyMap()) }
    var sheet by remember { mutableStateOf<Layer?>(null) }
    var barsSheet by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val changed = edit != initial
    /** When the preview's overlap began (elapsed realtime), for the playhead. */
    var playFrom by remember { mutableStateOf(0.0) }
    val close = { if (changed && pair.canEdit) discard = true else onDismiss() }

    fun args(): JsonObject = buildJsonObject {
        put("uri", pair.playlistUri)
        put("aItem", pair.a.uid ?: "")
        put("bItem", pair.b.uid ?: "")
        put("aUri", aTrack?.uri ?: "")
        put("bUri", bTrack?.uri ?: "")
        put("aDurationMs", (aTrack?.durationMs ?: 0L).toDouble())
        put("bpmA", bpmA)
        put("bpmB", bpmB)
        t?.raw?.takeIf { it.isNotBlank() }?.let { put("current", it) }
        // An edited layer makes it a custom transition (on the preset it started from).
        val id = if (preset < 0 && styles != initialStyles) (t?.presetId ?: 1) else preset
        put("presetId", id)
        putJsonObject("styles") {
            put("volume", styles.volume)
            put("eq", styles.eq)
            put("filter", styles.filter)
            put("fx", styles.fx)
            put("looping", styles.looping)
        }
        if (matchable) put("beatmatch", beatmatch)
        if (bars > 0 && bars != initial.bars) put("bars", bars)
    }

    /** Plays the edit, from a moment before it. */
    suspend fun play() {
        val set = runCatching { graph.rpc.call<SavedTransition>("playlist.previewTransition", args()) }.getOrNull()?.transition ?: draft
        val start = set?.startAMs?.takeIf { it > 0 } ?: ((aTrack?.durationMs ?: 0L) - 5_000.0)
        playFrom = start
        graph.player.play(
            PlayRequest(contextUri = pair.playlistUri, startUri = aTrack?.uri, startUid = pair.a.uid, positionMs = max(0.0, start - LEAD_MS).toLong()),
        )
        playing = true
    }

    fun preview() {
        scope.launch {
            if (playing) {
                graph.player.pause()
                playing = false
            } else {
                play()
            }
        }
    }

    /** Applies an edit; what's playing follows it, as in Spotify's editor. */
    fun change(to: Edit, history: Boolean = true) {
        if (to == edit) return
        if (history) {
            undo += edit
            redo.clear()
        }
        edit = to
        scope.launch {
            runCatching { graph.rpc.call<SavedTransition>("playlist.transitionDraft", args()) }.getOrNull()?.transition?.let { draft = it }
            if (playing) play()
        }
    }

    LaunchedEffect(Unit) {
        launch {
            runCatching { graph.rpc.call<Waves>("playlist.waveforms", buildJsonObject { putJsonArray("uris") { aTrack?.uri?.let { add(it) }; bTrack?.uri?.let { add(it) } } }) }
                .onSuccess { waves = it.items }
        }
        if (t == null || t.raw.isBlank()) {
            runCatching { graph.rpc.call<SavedTransition>("playlist.transitionDraft", args()) }.getOrNull()?.transition?.let { draft = it }
        }
    }
    // The preview ends with the transition: a few seconds into B, or when something else plays.
    val snapshot by graph.playback.snapshot.collectAsState()
    LaunchedEffect(playing, snapshot.track?.uri, snapshot.status) {
        if (!playing) return@LaunchedEffect
        if (snapshot.track?.uri == bTrack?.uri && snapshot.isPlaying) {
            delay(8_000)
            graph.player.pause()
            playing = false
        }
    }

    fun save() {
        if (saving) return
        saving = true
        scope.launch {
            runCatching { graph.rpc.call<SavedTransition>("playlist.setTransition", args()) }
                .onSuccess {
                    if (playing) graph.player.pause()
                    onSaved(it.transition)
                    onDismiss()
                }
                .onFailure { error = "Couldn't save transition to playlist" }
            saving = false
        }
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(color = Color(0xFF121212), contentColor = Color.White, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                // Header: close, more, Save.
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Cancel", modifier = Modifier.size(28.dp)) }
                    Spacer(Modifier.weight(1f))
                    if (undo.isNotEmpty() || redo.isNotEmpty()) {
                        Row(Modifier.clip(RoundedCornerShape(18.dp)).background(Color(0xFF2A2A2A)), verticalAlignment = Alignment.CenterVertically) {
                            listOf(Triple(undo, redo, Icons.AutoMirrored.Rounded.Undo to "Undo"), Triple(redo, undo, Icons.AutoMirrored.Rounded.Redo to "Redo")).forEach { (from, back, look) ->
                                Box(
                                    Modifier.size(width = 46.dp, height = 36.dp).clickable(enabled = from.isNotEmpty()) {
                                        back += edit
                                        change(from.removeAt(from.lastIndex), history = false)
                                    },
                                    contentAlignment = Alignment.Center,
                                ) { Icon(look.first, look.second, tint = if (from.isEmpty()) Color(0xFF6A6A6A) else Color.White, modifier = Modifier.size(22.dp)) }
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                    }
                    Box(
                        Modifier.size(width = 44.dp, height = 36.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF2A2A2A)).clickable { menu = true },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.MoreVert, "More options") }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = ::save,
                        enabled = changed && pair.canEdit && !saving,
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black, disabledContainerColor = Color(0xFF1B4D2E), disabledContentColor = Color(0xFF0E2617)),
                        shape = RoundedCornerShape(20.dp),
                    ) { Text("Save", fontWeight = FontWeight.Bold) }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    SongLine(pair.a, bpmA, pair.aAttr, matchable)
                    OverlapView(
                        aWave = waves[aTrack?.uri],
                        bWave = waves[bTrack?.uri],
                        t = draft,
                        styles = styles,
                        only = sheet,
                        playing = playing,
                        position = {
                            // A's clock until B takes over (then the overlap has passed).
                            if (snapshot.track?.uri == aTrack?.uri) (snapshot.positionAt() - playFrom) / max(1.0, draft?.durationMs ?: 5_000.0) else 1.0 + snapshot.positionAt() / 10_000.0
                        },
                        onPlay = ::preview,
                    )
                    // Duration in bars (Spotify's "Duration" sheet), for songs that can be beat-matched.
                    if (matchable || bars > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        Surface(
                            color = Color(0xFF2A2A2A), shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(enabled = pair.canEdit) { barsSheet = true },
                        ) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (bars > 0) "$bars bars" else "${((draft?.durationMs ?: 5_000.0) / 1000).roundToInt()} seconds",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Icon(Icons.Rounded.KeyboardArrowDown, null, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    SongLine(pair.b, bpmB, pair.bAttr, matchable)
                    // Presets.
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        HorizontalDivider(Modifier.weight(1f), color = Color(0xFF2E2E2E))
                        Text("Presets", color = Color(0xFFB3B3B3), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp))
                        HorizontalDivider(Modifier.weight(1f), color = Color(0xFF2E2E2E))
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PRESETS.forEach { id ->
                            val on = preset == id && (id < 0 || styles == presetStyles(id))
                            Surface(
                                color = if (on) Color.White else Color(0xFF2A2A2A),
                                contentColor = if (on) Color.Black else Color.White,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = pair.canEdit) {
                                    val layers = if (id < 0) initialStyles.takeIf { initialPreset < 0 } ?: presetStyles(t?.presetId ?: 1) else presetStyles(id)
                                    change(edit.copy(preset = id, styles = layers))
                                },
                            ) {
                                Row(Modifier.width(98.dp).padding(vertical = 16.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                    if (id < 0) {
                                        Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(if (id < 0) "Auto" else MixTransition.presetName(id), maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Layer.entries.forEach { layer ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = pair.canEdit) { sheet = layer }.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(width = 3.dp, height = 18.dp).background(layer.color, RoundedCornerShape(2.dp)))
                            Spacer(Modifier.width(12.dp))
                            Text(layer.title, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.weight(1f))
                            Text(layer.label(layer.of(styles)), color = Color(0xFFB3B3B3), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = Color(0xFFB3B3B3))
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Beatmatching", style = MaterialTheme.typography.titleMedium, color = if (matchable) Color.White else Color(0xFF7A7A7A))
                            if (!matchable) Text("Beatmatch unavailable", style = MaterialTheme.typography.bodySmall, color = Color(0xFF7A7A7A))
                        }
                        Switch(checked = beatmatch, onCheckedChange = { change(edit.copy(beatmatch = it)) }, enabled = matchable && pair.canEdit)
                    }
                    if (!pair.canEdit) {
                        Text(
                            "You can't edit the transitions in this playlist.",
                            color = Color(0xFFB3B3B3), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(18.dp),
                        )
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(18.dp)) }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
        sheet?.let { start ->
            LayerSheet(
                start = start,
                styles = styles,
                onPick = { layer, id -> change(edit.copy(styles = layer.with(styles, id))) },
                onDismiss = { sheet = null },
            )
        }
        if (barsSheet) {
            ModalBottomSheet(onDismissRequest = { barsSheet = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color(0xFF242424)) {
                Text("Duration", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
                Text(
                    "Choose how long your tracks should transition for.",
                    color = Color(0xFFB3B3B3), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                listOf(1, 2, 4, 8, 16, 32).forEach { n ->
                    OptionRow("$n bars", n == bars) { change(edit.copy(bars = n)); barsSheet = false }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
        if (menu) {
            ModalBottomSheet(onDismissRequest = { menu = false }, containerColor = Color(0xFF242424)) {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(aTrack?.album?.images?.best(), null, Modifier.size(48.dp), RoundedCornerShape(4.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("${aTrack?.name.orEmpty()} • ${bTrack?.name.orEmpty()}", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Mix Transition", color = Color(0xFFB3B3B3), style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider(color = Color(0xFF3A3A3A))
                Row(
                    Modifier.fillMaxWidth().clickable {
                        menu = false
                        onAddToPlaylist(listOfNotNull(aTrack?.uri, bTrack?.uri))
                    }.padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.AddCircleOutline, null)
                    Spacer(Modifier.width(16.dp))
                    Text("Add to playlist")
                }
                Spacer(Modifier.height(24.dp))
            }
        }
        if (discard) {
            AlertDialog(
                onDismissRequest = { discard = false },
                title = { Text("Discard changes?") },
                text = { Text("If you go back now, you'll lose your changes.") },
                confirmButton = { Button(onClick = { discard = false }, colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black)) { Text("Keep editing") } },
                dismissButton = {
                    TextButton(onClick = {
                        discard = false
                        if (playing) graph.player.pause()
                        scope.launch { runCatching { graph.rpc.call<SavedTransition>("playlist.previewTransition", buildJsonObject { put("uri", pair.playlistUri); put("presetId", -1) }) } }
                        onDismiss()
                    }) { Text("Discard") }
                },
            )
        }
    }
}

@Composable
private fun SongLine(item: PlaylistItem, bpm: Float, attr: AudioAttr?, matchable: Boolean) {
    val track = item.track ?: return
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(track.album?.images?.best(), null, Modifier.size(50.dp), RoundedCornerShape(4.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artists.joinToString(", ") { it.name }, color = Color(0xFFB3B3B3), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            if (bpm > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!matchable) {
                        Box(Modifier.size(14.dp).background(LoopOrange, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.PriorityHigh, "beatmatching not possible", tint = Color.Black, modifier = Modifier.size(11.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    Text("${bpm.roundToInt()} bpm", color = if (matchable) Color.White else LoopOrange, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                attr?.camelot?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it, color = Color.Black, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(runCatching { Color(android.graphics.Color.parseColor(attr.color)) }.getOrDefault(Color(0xFFB3B3B3)), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(mmss(track.durationMs), color = Color(0xFFB3B3B3), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** The style cards (Volume, EQ, Filter, Effects, Looping), swiped through as in Spotify's editor. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LayerSheet(start: Layer, styles: MixStyles, onPick: (Layer, Int) -> Unit, onDismiss: () -> Unit) {
    val pager = rememberPagerState(initialPage = start.ordinal) { Layer.entries.size }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = 0.3f),
    ) {
        HorizontalPager(pager, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp), pageSpacing = 10.dp) { page ->
            val layer = Layer.entries[page]
            Surface(color = Color(0xFF2A2A2A), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().height(380.dp)) {
                Column {
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(width = 32.dp, height = 4.dp).background(Color(0xFF5A5A5A), RoundedCornerShape(2.dp)))
                    }
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(width = 3.dp, height = 18.dp).background(layer.color, RoundedCornerShape(2.dp)))
                        Spacer(Modifier.width(10.dp))
                        Text(layer.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        if (layer.beta) {
                            Text(" •", color = Color(0xFFB3B3B3))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Beta", style = MaterialTheme.typography.labelSmall, color = Color(0xFFD0D0D0),
                                modifier = Modifier.background(Color(0xFF555555), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Color(0xFF3A3A3A))
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        layer.options.forEach { o -> OptionRow(o.name, layer.of(styles) == o.id) { onPick(layer, o.id) } }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.Center) {
            repeat(Layer.entries.size) { i ->
                Box(Modifier.padding(horizontal = 4.dp).size(7.dp).background(if (pager.currentPage == i) Color.White else Color(0xFF6A6A6A), CircleShape))
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
private fun OptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (selected) Icon(Icons.Rounded.Check, null, tint = SpotifyGreen)
    }
}

// ---- The overlap drawing: both songs' lanes, and each layer's automation over the overlap. ----

private fun smooth(x: Float): Float {
    val c = x.coerceIn(0f, 1f)
    return c * c * (3 - 2 * c)
}

private fun ramp(p: Float, from: Float, to: Float): Float = if (to <= from) (if (p >= from) 1f else 0f) else ((p - from) / (to - from)).coerceIn(0f, 1f)

/** Volume of A and B at p (as the core's mixer plays it). */
private fun volumeAt(style: Int, p: Float): Pair<Float, Float> = when (style) {
    0, 7 -> 1f to 1f
    1 -> (1 - ramp(p, 0.5f, 0.53f)) to ramp(p, 0.47f, 0.5f)
    2 -> (1 - p) to p
    3 -> (1 - p).pow(2) to p * p
    4 -> (1 - p * p) to (1 - (1 - p).pow(2))
    5 -> (1 - ramp(p, 0.5f, 1f)) to ramp(p, 0f, 0.5f)
    6 -> cos(smooth(p) * PI.toFloat() / 2) to sin(smooth(p) * PI.toFloat() / 2)
    8 -> (1 - ramp(p, 0.45f, 0.5f)) to ramp(p, 0.45f, 0.5f)
    9 -> (1 - ramp(p, 0.98f, 1f)) to ramp(p, 0f, 0.5f)
    10 -> (1 - p) to 1f
    11 -> (1 - ramp(p, 0.75f, 1f)) to p
    12 -> (1 - ramp(p, 0.85f, 0.86f)) to ramp(p, 0f, 0.85f)
    13 -> (1 - ramp(p, 0.85f, 0.86f)) to 1f
    else -> (1 - p) to p
}

/** Bass level (1 = full) of A and B at p. */
private fun eqAt(style: Int, p: Float): Pair<Float, Float> {
    val swap = { at: Float -> smooth((p - (at - 0.03f)) / 0.03f) }
    return when (style) {
        2 -> 1f to smooth(p)
        3 -> (1 - smooth(p)) to smooth(p)
        1, 4, 7, 8, 9 -> (1 - swap(0.5f)) to swap(0.5f)
        10 -> (1 - swap(0.98f)) to swap(0.98f)
        11 -> (1 - swap(0.08f)) to swap(0.08f)
        12 -> (1 - swap(0.25f)) to swap(0.25f)
        13 -> (1 - swap(0.2f)) to swap(0.8f)
        14 -> (1 - smooth(ramp(p, 0f, 0.5f))) to 1f
        15 -> (1 - smooth(p)) to 1f
        else -> 1f to 1f
    }
}

/** The mids and highs, which the 3-band fade eases over on their own: how far down at p. */
private fun bandAt(p: Float, high: Boolean): Pair<Float, Float> {
    val q = smooth(if (high) ramp(p, 0.08f, 0.6f) else ramp(p, 0.2f, 0.95f))
    return (1 - 0.6f * q) to (1 - 0.6f * (1 - q))
}

/** Each song's filter at p: 0 open, up to 1 a high-pass, down to -1 a low-pass. B opens over the first half, A closes over the second. */
private fun filterAt(style: Int, p: Float): Pair<Float, Float> {
    val out = ramp(p, 0.5f, 1f)
    val closing = 1 - ramp(p, 0f, 0.5f)
    return when (style) {
        5 -> 0f to closing
        6 -> out to 0f
        7 -> out to closing
        9 -> 0f to -closing
        10 -> -out to 0f
        11 -> -out to -closing
        12 -> -out to closing
        13 -> out to -closing
        14 -> out * 0.55f to 0f
        3, 4 -> p * 0.8f to 0f
        else -> 0f to 0f
    }
}

/** A's effect send (0–1) at p. */
private fun fxAt(style: Int, p: Float): Float = when (style) {
    1 -> ramp(p, 0f, 0.5f)
    2, 4, 6, 8, 10 -> if (p < 0.99f) ramp(p, 0.5f, 1f) else 0f
    3, 5, 7, 9, 11 -> ramp(p, 0.5f, 1f)
    else -> 0f
}

/** The overlap: A's and B's waveforms where they meet, with each layer's automation over them. */
@Composable
private fun OverlapView(aWave: Wave?, bWave: Wave?, t: MixTransition?, styles: MixStyles, only: Layer?, playing: Boolean, position: () -> Double, onPlay: () -> Unit) {
    var head by remember { mutableStateOf(-1f) }
    LaunchedEffect(playing) {
        head = -1f
        while (playing) {
            withFrameMillis { head = position().toFloat() }
        }
    }
    Box(Modifier.fillMaxWidth().height(330.dp).padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val left = size.width * 0.145f
            val right = size.width * 0.855f
            val boxW = right - left
            drawRoundRect(Color(0xFF262626), topLeft = Offset(left, 0f), size = Size(boxW, size.height), cornerRadius = CornerRadius(14.dp.toPx()))
            val laneH = size.height / 2
            val pad = 18.dp.toPx()
            val gap = 18.dp.toPx()
            val top = { lane: Int -> if (lane == 0) pad else laneH + gap }
            val h = laneH - pad - gap
            val mid = { lane: Int -> top(lane) + h / 2 }
            val dur = t?.durationMs?.takeIf { it > 0 } ?: 5_000.0
            // A plays into the overlap; B comes in with it. Both on the overlap's time scale.
            drawLine(Color(0xFF3A3A3A), Offset(0f, mid(0)), Offset(size.width, mid(0)), 1f)
            drawWave(aWave, t?.startAMs ?: 0.0, dur * (t?.speedA ?: 1.0), left, boxW, 0f, size.width, mid(0), h * 0.46f)
            drawWave(bWave, t?.startBMs ?: 0.0, dur * (t?.speedB ?: 1.0), left, boxW, left, size.width, mid(1), h * 0.46f)
            fun curve(color: Color, lane: Int, f: (Float) -> Float) {
                val path = Path()
                for (i in 0..200) {
                    val p = i / 200f
                    val x = left + boxW * p
                    val y = top(lane) + (1 - f(p).coerceIn(0f, 1f)) * h
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color, style = Stroke(width = 2.5.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round))
            }
            val show = { l: Layer -> only == null || only == l }
            if (show(Layer.Volume)) {
                // A song still up at the end (or up from the start) leaves (or comes in) there at once.
                curve(VolumeBlue, 0) { if (it >= 1f) 0f else volumeAt(styles.volume, it).first }
                curve(VolumeBlue, 1) { if (it <= 0f) 0f else volumeAt(styles.volume, it).second }
            }
            if (show(Layer.Eq) && styles.eq != 0) {
                if (styles.eq == 1) {
                    listOf(true, false).forEach { high ->
                        curve(EqYellow.copy(alpha = 0.5f), 0) { 0.5f * bandAt(it, high).first }
                        curve(EqYellow.copy(alpha = 0.5f), 1) { 0.5f * bandAt(it, high).second }
                    }
                }
                curve(EqYellow, 0) { 0.5f * eqAt(styles.eq, it).first }
                curve(EqYellow, 1) { 0.5f * eqAt(styles.eq, it).second }
            }
            if (show(Layer.Effects) && styles.fx != 0) curve(FxWhite, 0) { 0.5f * fxAt(styles.fx, it) }
            if (show(Layer.Filter) && styles.filter != 0) {
                curve(FilterPink, 0) { 0.5f + 0.5f * filterAt(styles.filter, it).first }
                curve(FilterPink, 1) { 0.5f + 0.5f * filterAt(styles.filter, it).second }
            }
            if (show(Layer.Looping) && styles.looping != 0) {
                val w = boxW * 0.08f
                drawRect(LoopOrange.copy(alpha = 0.35f), topLeft = Offset(right - w, 0f), size = Size(w, laneH))
            }
            if (playing && head > -0.2f && head < 1.2f) {
                val x = left + boxW * head
                drawLine(SpotifyGreen, Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
            }
        }
        Surface(
            color = Color(0xFF444444), shape = RoundedCornerShape(12.dp),
            modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onPlay),
        ) {
            Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, if (playing) "Stop" else "Play", modifier = Modifier.padding(horizontal = 20.dp, vertical = 7.dp).size(26.dp))
        }
    }
}

/** How long before the overlap the preview starts. */
private const val LEAD_MS = 4_000.0

private val WaveLow = Color(0xFF1B34B0)
private val WaveMid = Color(0xFFC27A2C)
private val WaveHigh = Color(0xFFD8D0C0)

/** [wave] around [startMs], which falls on [left]; [spanMs] of it fill [boxW]. Bass behind, then mids and highs. */
private fun DrawScope.drawWave(wave: Wave?, startMs: Double, spanMs: Double, left: Float, boxW: Float, x0: Float, x1: Float, mid: Float, amp: Float) {
    val w = wave?.takeIf { it.windowMs > 0 } ?: return
    val peak = maxOf(w.lows.maxOrNull() ?: 0, w.mids.maxOrNull() ?: 0, 1).toFloat()
    val step = 2f
    listOf(w.lows to WaveLow, w.mids to WaveMid, w.highs to WaveHigh).forEach { (band, color) ->
        val path = Path()
        val points = mutableListOf<Offset>()
        var x = x0
        while (x <= x1) {
            val at = startMs + (x - left) / boxW * spanMs
            val from = (at / w.windowMs).toInt()
            val to = ((at + step / boxW * spanMs) / w.windowMs).toInt()
            var v = 0
            if (at >= 0) for (i in from..max(from, to)) v = max(v, band.getOrElse(i) { 0 })
            points += Offset(x, v / peak * amp)
            x += step
        }
        points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, mid - p.y) else path.lineTo(p.x, mid - p.y) }
        points.asReversed().forEach { path.lineTo(it.x, mid + it.y) }
        path.close()
        drawPath(path, color)
    }
}

/** The transition between two rows of a mixed playlist, as Spotify shows it: "✦ Auto ›". */
@Composable
internal fun TransitionChip(t: MixTransition?, onClick: (() -> Unit)?) {
    Box(Modifier.fillMaxWidth().height(50.dp)) {
        // The line joining the two songs' covers.
        Box(Modifier.padding(start = 39.dp).width(2.dp).fillMaxHeight().background(Color(0xFF3A3A3A)))
        Surface(
            color = Color(0xFF2A2A2A), shape = RoundedCornerShape(8.dp),
            modifier = Modifier.padding(start = 22.dp).align(Alignment.CenterStart).clip(RoundedCornerShape(8.dp))
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        ) {
            Row(Modifier.padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (t?.custom == true) {
                    Icon(Icons.Rounded.GraphicEq, null, modifier = Modifier.size(20.dp))
                } else {
                    Box(Modifier.size(18.dp).background(SpotifyGreen, RoundedCornerShape(3.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.AutoAwesome, null, tint = Color(0xFF121212), modifier = Modifier.size(13.dp))
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(t?.name ?: "Auto", style = MaterialTheme.typography.bodyMedium)
                Icon(Icons.Rounded.KeyboardArrowRight, null, tint = Color(0xFFB3B3B3), modifier = Modifier.size(20.dp))
            }
        }
    }
}
