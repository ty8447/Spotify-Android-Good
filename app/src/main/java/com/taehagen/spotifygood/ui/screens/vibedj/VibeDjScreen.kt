package com.taehagen.spotifygood.ui.screens.vibedj

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.ui.state.ToggleableState
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.taehagen.spotifygood.model.ContextType
import com.taehagen.spotifygood.model.PlaybackSource
import com.taehagen.spotifygood.model.Track
import com.taehagen.spotifygood.model.best
import com.taehagen.spotifygood.ui.components.Artwork
import com.taehagen.spotifygood.model.PlaybackStatus
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import com.taehagen.spotifygood.ui.navigation.LocalAppNavigator
import com.taehagen.spotifygood.ui.screens.library.contentPaddingWith
import com.taehagen.spotifygood.vibedj.DjArc
import com.taehagen.spotifygood.vibedj.DjEvent
import com.taehagen.spotifygood.vibedj.DjFx
import com.taehagen.spotifygood.vibedj.DjPick
import com.taehagen.spotifygood.vibedj.DjPlan
import com.taehagen.spotifygood.vibedj.DjPoolTrack
import com.taehagen.spotifygood.vibedj.DjPrefs
import com.taehagen.spotifygood.vibedj.DjSource
import com.taehagen.spotifygood.vibedj.DjState
import com.taehagen.spotifygood.vibedj.DjStyle
import com.taehagen.spotifygood.vibedj.DjTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VibeDjScreen(contentPadding: PaddingValues) {
    val graph = rememberAppGraph()
    val repo = graph.vibeDj
    val navigator = LocalAppNavigator.current
    val state by repo.state.collectAsStateWithLifecycle()
    val plan by repo.plan.collectAsStateWithLifecycle()
    val prefs by repo.prefs.collectAsStateWithLifecycle()
    val source by repo.source.collectAsStateWithLifecycle()
    val starting by repo.starting.collectAsStateWithLifecycle()
    val options by repo.sources.collectAsStateWithLifecycle()
    val picks by repo.picks.collectAsStateWithLifecycle()
    val fillContext by repo.fillContext.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf<DjSource?>(null) }
    val playback by graph.events.playback.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }

    // A smooth playhead: the snapshot's position moved on by the clock.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) withFrameMillis { now = System.currentTimeMillis() } }
    val position = when {
        state.phase == "mix" -> state.aPosMs.toDouble()
        playback.status == PlaybackStatus.PLAYING ->
            playback.positionMs + (now - playback.positionTimestampMs).coerceAtLeast(0) * playback.playbackSpeed
        else -> playback.positionMs.toDouble()
    }
    val remote = playback.source == PlaybackSource.REMOTE

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Vibe DJ", fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = navigator::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            },
            actions = {
                if (state.active) TextButton(onClick = repo::stop) { Text("Stop") }
            },
        )
        LazyColumn(contentPadding = contentPaddingWith(contentPadding), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (remote) item { Hint("Vibe DJ mixes on this phone. Play here (or on Bluetooth) to use it; other devices still see what's playing.") }
            if (state.active) {
                item { MixCard(plan, state, position) }
                item { NextCard(plan, state, repo::lockNext, repo::swapNext, repo::mixNow) }
                item { ReviewCard(state.current) }
                item { TargetCard(state) { picking = true } }
                item { SetCard(state) }
                item { StatusLine(state) }
            } else {
                item {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Mix like a club DJ", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "Vibe DJ listens to every song (tempo, beats, key, energy) right on your phone, picks what fits next and blends it in on the beat.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("Mix from", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                        // Sources that can't mix right now are grayed out; the line under them says
                        // what will be mixed (and why, when the choice had to change).
                        val can = { s: DjSource -> options.isEmpty() || options[s] != null }
                        val effective = source.takeIf(can) ?: DjSource.entries.firstOrNull(can) ?: source
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DjSource.entries.forEach { s ->
                                val n = picks[s.id].orEmpty().size
                                val label = when {
                                    s == DjSource.CONTEXT && n > 0 -> "Playlists ($n)"
                                    s == DjSource.DOWNLOADS && n > 0 -> "Downloads ($n)"
                                    s == DjSource.CONTEXT && playback.context?.type == com.taehagen.spotifygood.model.ContextType.ALBUM -> "This album"
                                    else -> s.label
                                }
                                HelpChip(s == effective, label, (options[s] ?: "Not available now: ${s.unavailable}.") to null, can(s)) { repo.setSource(s) }
                            }
                        }
                        // Or choose: any playlists and albums (library or search), or some downloads.
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { choosing = DjSource.CONTEXT }) { Text("Choose playlists") }
                            OutlinedButton(onClick = { choosing = DjSource.DOWNLOADS }) { Text("Choose downloads") }
                        }
                        val what = options[effective]?.replaceFirstChar { it.lowercase() }
                        Text(
                            when {
                                what == null -> "Nothing to mix from yet: play a song."
                                effective != source -> "${source.label} isn't available (${source.unavailable}), so it will mix $what."
                                else -> "It will mix $what."
                            },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // "This playlist" (no explicit picks): keep the set inside the chosen
                        // playlist or album, unless the user wants similar songs mixed in too.
                        if (effective == DjSource.CONTEXT && picks[DjSource.CONTEXT.id].orEmpty().isEmpty()) {
                            Toggle(
                                "Add similar songs",
                                "Top a short playlist or album up with songs Spotify matches. Off keeps the set inside it.",
                                fillContext, repo::setFillContext,
                            )
                        }
                        Button(
                            onClick = { scope.launch { runCatching { repo.start() } } },
                            enabled = !starting && !remote && what != null,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        ) {
                            Icon(Icons.Rounded.GraphicEq, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (starting) "Gathering songs…" else "Start Vibe DJ")
                        }
                        if (what != null && (playback.track == null || playback.track?.isEpisode == true)) {
                            Text("Nothing playing: it starts with a song from these.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item { PrefsSection(prefs, repo::setPrefs) }
            item { OptionsCard("Offline", "Analyze downloads so they mix without a connection") { BackgroundSection() } }
            item { OptionsCard("Transition review (developer)", "Rate each mix and share the log") { ReviewSection() } }
        }
    }
    if (picking) TargetSheet(onDismiss = { picking = false })
    choosing?.let { PicksSheet(it) { choosing = null } }
}

/** The set so far (covers and names, the playing song last) and saving it as a playlist. */
@Composable
private fun SetCard(state: DjState) {
    val repo = rememberAppGraph().vibeDj
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<String?>(null) }
    val set by produceState(emptyList<String>(), state.current) { value = repo.history() }
    if (set.isEmpty()) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("THE SET", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text("${set.size} song${if (set.size == 1) "" else "s"} · ${fmt(state.elapsedMs.toDouble())}", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Tracklist") }
            }
            if (open) {
                val metas = rememberTracks(set)
                set.forEachIndexed { i, uri ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("${i + 1}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(20.dp))
                        Artwork(metas[uri]?.album?.images?.best(64), null, Modifier.size(36.dp))
                        Column(Modifier.weight(1f)) {
                            Text(metas[uri]?.name ?: "…", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (i == set.lastIndex) FontWeight.Bold else null)
                            Text(metas[uri]?.artists?.firstOrNull()?.name.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
            }
            OutlinedButton(onClick = {
                scope.launch {
                    val name = "Vibe DJ · " + java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.US).format(java.util.Date())
                    saved = runCatching { repo.saveSet(name) }.getOrNull()?.let { "Saved as \"$name\" in your library" } ?: "Couldn't save the set"
                }
            }) { Text("Save set as playlist") }
            saved?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

private fun kindLabel(kind: String) = when (kind) {
    "playlist" -> "Playlist"
    "album" -> "Album"
    "collection" -> "Liked Songs"
    else -> "Song"
}

/**
 * Choosing what to mix from: playlists and albums (your library, or found by search; none: the
 * playing one) or downloads (playlists, albums and single songs; none: every download).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PicksSheet(source: DjSource, onDismiss: () -> Unit) {
    val graph = rememberAppGraph()
    val repo = graph.vibeDj
    val current by repo.picks.collectAsStateWithLifecycle()
    val playing by graph.events.playback.collectAsStateWithLifecycle()
    var chosen by remember { mutableStateOf(current[source.id].orEmpty()) }
    // The playlist or album playing now, first in the list (to mix from it alongside others).
    val now = playing.context?.takeIf { source != DjSource.DOWNLOADS && it.type in setOf(ContextType.PLAYLIST, ContextType.ALBUM, ContextType.COLLECTION) }?.let {
        val kind = when (it.type) { ContextType.ALBUM -> "album"; ContextType.COLLECTION -> "collection"; else -> "playlist" }
        DjPick(it.uri, it.name ?: if (kind == "collection") "Liked Songs" else "This $kind", kind, playing.track?.imageUrl, "Playing now")
    }
    var query by remember { mutableStateOf("") }
    val downloads = source == DjSource.DOWNLOADS
    // The playlist or album opened to pick its songs.
    var open by remember { mutableStateOf<DjPick?>(null) }
    val base by produceState<List<DjPick>?>(null, source) { value = if (downloads) repo.downloadPicks() else repo.libraryPicks() }
    val found by produceState<List<DjPick>?>(null, query) { value = null; if (!downloads && query.isNotBlank()) { delay(350); value = repo.searchPicks(query) } }
    // Downloaded songs a chosen list already takes in: hidden (the list stands for them).
    val covered by produceState(emptySet<String>(), chosen.filter { it.kind != "track" }.map { it.uri }) { value = if (downloads) repo.coveredBy(chosen) else emptySet() }
    val shown = when {
        downloads -> base?.filter { query.isBlank() || it.name.contains(query, true) || it.detail?.contains(query, true) == true }
        // Chosen ones found by search stay in view above the library.
        query.isBlank() -> base?.let { b -> listOfNotNull(now) + chosen.filter { c -> c.from == null && b.none { it.uri == c.uri } } + b }
        else -> found
    }?.distinctBy { it.uri }
        ?.filterNot { it.kind == "track" && it.uri in covered }
        // What's chosen at the top (in the order it was chosen), then the rest as listed.
        ?.sortedBy { p -> chosen.indexOfFirst { it.uri == p.uri || it.from == p.uri }.let { if (it < 0) Int.MAX_VALUE else it } }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (downloads) "Mix from downloads" else "Mix from playlists & albums", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                if (downloads) "Tick downloaded playlists, albums or songs, or open one to pick its songs. None picked: every download."
                else "Tick playlists and albums (yours, or search for more), or open one to pick its songs. None picked: the one that's playing.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (open == null) OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text(if (downloads) "Filter downloads" else "Search playlists and albums") },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val songs = chosen.count { it.kind == "track" }
                val lists = chosen.size - songs
                Text(
                    if (chosen.isEmpty()) (if (downloads) "All downloads" else "The playing playlist")
                    else listOfNotNull(lists.takeIf { it > 0 }?.let { "$it list${if (it > 1) "s" else ""}" }, songs.takeIf { it > 0 }?.let { "$it song${if (it > 1) "s" else ""}" }).joinToString(" + "),
                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                )
                if (chosen.isNotEmpty()) TextButton(onClick = { chosen = emptyList() }) { Text("Clear") }
                Button(onClick = { repo.setPicks(source, chosen); onDismiss() }) { Text("Done") }
            }
        }
        val list = open
        if (list != null) {
            // One list's songs: Select all (a dash while only some are), or song by song.
            val songs by produceState<List<DjPick>?>(null, list.uri) { value = repo.listSongs(list, downloads) }
            val all = songs.orEmpty()
            val whole = chosen.any { it.uri == list.uri }
            val some = chosen.any { it.from == list.uri }
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { open = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                Text(list.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                item {
                    Row(
                        Modifier.fillMaxWidth().clickable { chosen = toggleAll(chosen, list) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TriStateCheckbox(state = if (whole) ToggleableState.On else if (some) ToggleableState.Indeterminate else ToggleableState.Off, onClick = null)
                        Text("Select all" + (songs?.let { " (${it.size} songs)" } ?: ""), fontWeight = FontWeight.Bold)
                    }
                }
                if (songs == null) item { Hint("Loading songs…") }
                items(all, key = { it.uri }) { song ->
                    val on = whole || chosen.any { it.uri == song.uri && it.from == list.uri }
                    PickRow(song, if (on) ToggleableState.On else ToggleableState.Off) { chosen = toggleSong(chosen, list, all, song) }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
            if (shown.isNullOrEmpty()) item {
                Hint(
                    when {
                        shown == null -> if (query.isBlank()) "Loading…" else "Searching…"
                        downloads -> "No downloads match."
                        else -> "Nothing found."
                    }
                )
            }
            items(shown.orEmpty(), key = { it.uri }) { p ->
                if (p.kind == "track") {
                    val on = chosen.any { it.uri == p.uri }
                    PickRow(p, if (on) ToggleableState.On else ToggleableState.Off) {
                        chosen = if (chosen.any { it.uri == p.uri }) chosen.filter { it.uri != p.uri } else chosen + p
                    }
                } else {
                    val state = when {
                        chosen.any { it.uri == p.uri } -> ToggleableState.On
                        chosen.any { it.from == p.uri } -> ToggleableState.Indeterminate
                        else -> ToggleableState.Off
                    }
                    // The row opens the list's songs; its box takes or drops the whole list.
                    PickRow(p, state, onBox = { chosen = toggleAll(chosen, p) }) { open = p }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

/** A row of the picker: cover, name, kind and its box ([onBox]: the box acts apart from the row). */
@Composable
private fun PickRow(p: DjPick, state: ToggleableState, enabled: Boolean = true, onBox: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Artwork(p.image, null, Modifier.size(44.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant)
            val line = listOfNotNull(kindLabel(p.kind), p.detail, if (!enabled) "in a chosen list" else null).joinToString(" · ")
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        TriStateCheckbox(state = state, onClick = onBox, enabled = enabled)
    }
}

/** Takes in or drops the whole of [list] (songs picked from it one by one fold into it). */
private fun toggleAll(chosen: List<DjPick>, list: DjPick): List<DjPick> {
    val rest = chosen.filter { it.uri != list.uri && it.from != list.uri }
    return if (chosen.any { it.uri == list.uri }) rest else rest + list
}

/** Picks or drops one song of [list] ([songs]: all of them); every song picked folds back into the list. */
private fun toggleSong(chosen: List<DjPick>, list: DjPick, songs: List<DjPick>, song: DjPick): List<DjPick> {
    val mine = if (chosen.any { it.uri == list.uri }) songs.map { it.uri }.toSet() else chosen.filter { it.from == list.uri }.map { it.uri }.toSet()
    val next = if (song.uri in mine) mine - song.uri else mine + song.uri
    val rest = chosen.filter { it.uri != list.uri && it.from != list.uri }
    return if (songs.isNotEmpty() && next.size == songs.size) rest + list else rest + songs.filter { it.uri in next }
}

@Composable
private fun Hint(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun StatusLine(state: DjState) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    val analysing = if (state.pending > 0 || state.analyzing != null) " · checking ${state.pending + if (state.analyzing != null) 1 else 0} songs" else ""
    Hint("${state.status.ifEmpty { "Listening…" }}$analysing")
    Hint("Mixing from: ${state.source?.name ?: "the pool"} · ${state.poolSize} songs")
}

/** Names and covers of these songs, looked up once (a pool song can come without its name). */
@Composable
private fun rememberTracks(uris: List<String>): Map<String, Track> {
    val repo = rememberAppGraph().vibeDj
    return produceState(emptyMap(), uris) { value = repo.tracks(uris) }.value
}

/** A song's name, looked up when the plan came without it (never its raw id). */
@Composable
private fun nameOf(track: DjTrack?): String =
    track?.name?.ifEmpty { null } ?: track?.uri?.takeIf { it.isNotEmpty() }?.let { rememberTracks(listOf(it))[it]?.name } ?: ""

/** A filter chip that explains itself on a long press: what it does and an example. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HelpChip(selected: Boolean, label: String, help: Pair<String, String?>?, enabled: Boolean = true, onClick: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(selected = selected, onClick = onClick, label = { Text(label) }, enabled = enabled)
        if (help != null && enabled) Box(Modifier.matchParentSize().combinedClickable(onClick = onClick, onLongClick = { open = true }))
    }
    if (open && help != null) AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Got it") } },
        title = { Text(label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(help.first)
                help.second?.let { Text("Example: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
    )
}

internal fun styleLabel(id: String) = if (id == "cut") "Cut" else DjStyle.of(id).label

/** "Loop roll → " before the style, for a cut led in by an effect. */
internal fun fxLabel(id: String) = DjFx.entries.firstOrNull { it.id == id }?.let { "${it.label} → " }.orEmpty()

/** Gains of the current (A) and next (B) song at progress [p] of a mix, as the native mixer. */
private fun gains(style: String, p: Float): Pair<Float, Float> {
    val x = p.coerceIn(0f, 1f)
    val out = { v: Float -> cos(v.coerceIn(0f, 1f) * PI.toFloat() / 2) }
    val inn = { v: Float -> sin(v.coerceIn(0f, 1f) * PI.toFloat() / 2) }
    return when (style) {
        "bassSwap" -> (if (x < 0.6f) 1f else out((x - 0.6f) / 0.4f)) to inn(x / 0.4f)
        "filterSweep" -> (if (x < 0.75f) 1f - x * 0.3f else out((x - 0.75f) / 0.25f) * 0.75f) to inn(x / 0.3f)
        "echoOut" -> (if (x < 0.15f) 1f - x / 0.15f else 0.35f * (1f - x)) to 1f
        "cut" -> (if (x < 0.5f) 1f else 0f) to (if (x < 0.5f) 0f else 1f)
        else -> out(x) to inn(x)
    }
}

internal fun fmt(ms: Double): String {
    val s = (ms / 1000).toInt().coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/** The transition view: both songs' energy over time, where they overlap, and how they blend. */
@Composable
private fun MixCard(plan: DjPlan?, state: DjState, position: Double) {
    val accent = MaterialTheme.colorScheme.primary
    val second = MaterialTheme.colorScheme.tertiary
    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val text = rememberTextMeasurer()
    val label = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
    val pulse by rememberInfiniteTransition(label = "beat").animateFloat(
        0f, 1f, infiniteRepeatable(tween(((plan?.transition?.beatMs ?: 500.0).toInt()).coerceIn(250, 1500), easing = LinearEasing), RepeatMode.Restart), label = "pulse",
    )
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val t = plan?.transition
            val nextName = nameOf(plan?.next)
            val headline = when {
                plan == null -> "Picking the next song…"
                state.phase == "mix" -> "${styleLabel(t!!.style)} · ${(state.progress * 100).toInt()}%"
                state.phase == "armed" -> "Matching ${if (t!!.aPitchSemitones != 0f) "tempo & key" else "tempo"} · ${fxLabel(t.fx)}${styleLabel(t.style)} in ${fmt(t.mixStartMs - position)}"
                state.phase in setOf("settle", "handoff", "join", "glide") -> "Landing ${nextName.ifEmpty { "the next song" }}"
                else -> "${fxLabel(t!!.fx)}${styleLabel(t.style)} in ${fmt(t.mixStartMs - position)}"
            }
            Text(headline, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (t != null) {
                val tempoA = (t.aSpeed - 1) * 100
                val tempoB = (t.speed - 1) * 100
                val detail = buildList {
                    if (t.beats > 0) add("${t.beats} beats")
                    add(fmt(t.lengthMs))
                    if (abs(tempoA) >= 0.1 || abs(tempoB) >= 0.1) add("tempo %+.1f%% / %+.1f%%".format(tempoA, tempoB))
                    if (abs(t.gainDb) >= 0.5) add("level %+.0f dB".format(t.gainDb))
                }.joinToString(" · ")
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Canvas(Modifier.fillMaxWidth().height(190.dp)) {
                if (plan == null || t == null) {
                    // Idle: a soft equaliser pulse.
                    val n = 24
                    val w = size.width / n
                    for (i in 0 until n) {
                        val h = size.height * (0.15f + 0.6f * abs(sin(i * 0.7f + pulse * 2 * PI.toFloat())))
                        drawRoundRect(lerp(accent, second, i / n.toFloat()).copy(alpha = 0.6f), Offset(i * w + 2, size.height - h), Size(w - 4, h), CornerRadius(6f))
                    }
                    return@Canvas
                }
                val mixStart = t.mixStartMs
                val mixEnd = mixStart + t.lengthMs
                val from = min(position - 8_000, mixStart - 20_000)
                val to = max(mixEnd + 25_000, from + 40_000)
                val xOf = { ms: Double -> ((ms - from) / (to - from) * size.width).toFloat() }
                val laneH = size.height * 0.36f
                val aTop = size.height * 0.08f
                val bTop = aTop + laneH + size.height * 0.12f
                // What happens when, as colored bands (see the legend below).
                val mx0 = xOf(mixStart)
                val mx1 = max(xOf(mixEnd), mx0 + 3f)
                stages(t).forEach { st ->
                    val x0 = xOf(st.from)
                    val x1 = max(xOf(st.to), x0 + 3f)
                    drawRoundRect(st.color.copy(alpha = 0.22f), Offset(x0, 0f), Size(x1 - x0, size.height), CornerRadius(12f))
                }
                lane(plan.current, { it.toDouble() }, aTop, laneH, xOf, accent, second, dim, until = mixEnd, from = null)
                // B's time in A's: during the mix both play stretched, B's beats on A's.
                val bAt = { ms: Long -> mixStart + (ms - t.entryMs) * t.aSpeed / t.speed }
                lane(plan.next, { bAt(it) }, bTop, laneH, xOf, second, accent, dim, until = null, from = mixStart)
                // Gain curves through the overlap.
                val pathA = Path()
                val pathB = Path()
                for (i in 0..40) {
                    val p = i / 40f
                    val x = mx0 + (mx1 - mx0) * p
                    val (ga, gb) = gains(t.style, p)
                    if (i == 0) pathA.moveTo(x, aTop + laneH * (1 - ga)) else pathA.lineTo(x, aTop + laneH * (1 - ga))
                    if (i == 0) pathB.moveTo(x, bTop + laneH * (1 - gb)) else pathB.lineTo(x, bTop + laneH * (1 - gb))
                }
                drawPath(pathA, Color.White.copy(alpha = 0.85f), style = Stroke(3f, cap = StrokeCap.Round))
                drawPath(pathB, Color.White.copy(alpha = 0.85f), style = Stroke(3f, cap = StrokeCap.Round))
                if (t.style == "bassSwap" || t.style == "filterSweep") {
                    val sx = mx0 + (mx1 - mx0) * t.swapAt
                    drawLine(Color.White.copy(alpha = 0.5f), Offset(sx, aTop), Offset(sx, bTop + laneH), 2f)
                    drawText(text, if (t.style == "bassSwap") "BASS SWAP" else "FILTER OPEN", Offset(sx + 4, aTop + laneH + 4), label)
                } else if (t.style == "cut") {
                    drawLine(Color.White.copy(alpha = 0.7f), Offset(mx0, aTop), Offset(mx0, bTop + laneH), 4f)
                    drawText(text, "CUT", Offset(mx0 + 4, aTop + laneH + 4), label)
                }
                // Phrase labels.
                plan.current.phrases.filter { it.kind != "body" }.forEach { ph ->
                    val x = xOf(ph.startMs.toDouble())
                    if (x in 0f..size.width - 40) drawText(text, ph.kind.uppercase(), Offset(x + 2, 0f), label)
                }
                plan.next.phrases.filter { it.kind != "body" }.forEach { ph ->
                    val x = xOf(bAt(ph.startMs))
                    if (x in 0f..size.width - 40) drawText(text, ph.kind.uppercase(), Offset(x + 2, bTop + laneH + 2), label)
                }
                // Playhead with a beat glow.
                val px = xOf(position)
                drawLine(accent.copy(alpha = 0.25f * (1 - pulse)), Offset(px, 0f), Offset(px, size.height), 14f * (1 - pulse) + 4f)
                drawLine(Color.White, Offset(px, 0f), Offset(px, size.height), 3f)
            }
            if (t != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                stages(t).forEach { st ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.size(10.dp)) { drawCircle(st.color) }
                        Spacer(Modifier.width(4.dp))
                        Text("${st.label} ${fmt(st.to - st.from)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                TrackBadge(plan?.current, "Now")
                if (plan?.current?.camelot != null && plan.next.camelot != null) {
                    CamelotWheel(plan.current.camelot, plan.next.camelot, Modifier.size(64.dp))
                }
                TrackBadge(plan?.next, "Next")
            }
        }
    }
}

private class Stage(val label: String, val from: Double, val to: Double, val color: Color)

/** The mix's stages in the playing song's time, each its own color: the tempo ramp, the effect,
 *  the next song coming in (bass cut / filtered), the bass swapped (old song fading), the next
 *  song settling to its own tempo. */
private fun stages(t: com.taehagen.spotifygood.vibedj.DjTransition): List<Stage> {
    val start = t.mixStartMs
    val end = start + t.lengthMs
    val swap = start + t.lengthMs * t.swapAt
    return buildList {
        if (t.preGlideMs >= 1_000 && (abs(t.aSpeed - 1) > 1e-3 || abs(t.speed - 1) > 1e-3)) add(Stage("Tempo ramp", start - t.preGlideMs, start, Color(0xFFFFB74D)))
        if (t.fx != "none" && t.fxMs > 0) add(Stage(DjFx.entries.firstOrNull { it.id == t.fx }?.label ?: "Effect", start - t.fxMs, start, Color(0xFFE57373)))
        when (t.style) {
            "bassSwap", "filterSweep" -> {
                add(Stage(if (t.style == "bassSwap") "Next in, bass cut" else "Next in, filtered", start, swap, Color(0xFF64B5F6)))
                add(Stage("Bass swapped, old fades", swap, end, Color(0xFFBA68C8)))
            }
            "cut" -> {}
            else -> add(Stage(if (t.style == "echoOut") "Echo out" else "Blend", start, end, Color(0xFF64B5F6)))
        }
        if (t.settleMs >= 1_000 && abs(t.speed - 1) > 1e-3) add(Stage("Settling tempo", end, end + t.settleMs, Color(0xFF81C784)))
    }
}

/** One song's lane: a bar per musical bar, its height the bar's energy. */
private fun DrawScope.lane(
    track: DjTrack,
    timeOf: (Long) -> Double,
    top: Float,
    height: Float,
    xOf: (Double) -> Float,
    low: Color,
    high: Color,
    dim: Color,
    until: Double?,
    from: Double?,
) {
    drawRoundRect(dim, Offset(0f, top), Size(size.width, height), CornerRadius(10f))
    val bars = track.barsMs
    for (i in bars.indices) {
        val t0 = timeOf(bars[i])
        val t1 = if (i + 1 < bars.size) timeOf(bars[i + 1]) else t0 + 2_000
        val x0 = xOf(t0)
        val x1 = xOf(t1)
        if (x1 < 0 || x0 > size.width) continue
        val e = (track.energy.getOrNull(i) ?: 0) / 255f
        val faded = (until != null && t0 >= until) || (from != null && t1 <= from)
        val c = lerp(low, high, e).copy(alpha = if (faded) 0.18f else 0.9f)
        val h = height * (0.12f + 0.88f * e)
        drawRoundRect(c, Offset(x0 + 1, top + height - h), Size(max(x1 - x0 - 2, 1f), h), CornerRadius(3f))
    }
}

@Composable
private fun TrackBadge(track: DjTrack?, caption: String) {
    Column(Modifier.width(120.dp)) {
        Text(caption.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text(nameOf(track).ifEmpty { "—" }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
        val facts = listOfNotNull(track?.bpm?.let { "%.0f BPM".format(it) }, track?.camelot, track?.key).joinToString(" · ")
        Text(facts.ifEmpty { "analyzing…" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The Camelot wheel: outer ring major (B), inner minor (A); the playing key and the next one lit. */
@Composable
private fun CamelotWheel(a: String, b: String, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val second = MaterialTheme.colorScheme.tertiary
    val base = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    Canvas(modifier) {
        val r = size.minDimension / 2
        val c = Offset(size.width / 2, size.height / 2)
        for (ring in listOf('B', 'A')) {
            val radius = if (ring == 'B') r * 0.82f else r * 0.5f
            for (n in 1..12) {
                val key = "$n$ring"
                val color = when (key) {
                    a -> accent
                    b -> second
                    else -> base
                }
                val start = -90f + (n - 1) * 30f - 14f
                drawArc(color, start, 28f, false, Offset(c.x - radius, c.y - radius), Size(radius * 2, radius * 2), style = Stroke(r * 0.26f))
            }
        }
    }
}

@Composable
private fun NextCard(planOrNull: DjPlan?, state: DjState, onLock: (String?) -> Unit, onSwap: () -> Unit, onMixNow: () -> Unit) {
    val plan = planOrNull ?: return
    val next = plan.next
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("UP NEXT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            val meta = rememberTracks(listOf(next.uri))[next.uri]
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Artwork(meta?.album?.images?.best(120), null, Modifier.size(48.dp))
                Column(Modifier.weight(1f)) {
                    Text(next.name.ifEmpty { meta?.name ?: "Looking it up…" }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val artist = next.artist.ifEmpty { meta?.artists?.firstOrNull()?.name.orEmpty() }
                    if (artist.isNotEmpty()) Text(artist, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (plan.reasons.isNotEmpty()) Text("Why: " + plan.reasons.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            val locked = state.locked == next.uri
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onLock(if (locked) null else next.uri) }) {
                    Icon(if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (locked) "Locked" else "Lock")
                }
                OutlinedButton(onClick = onSwap, enabled = state.phase == "pass") {
                    Icon(Icons.Rounded.Shuffle, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Swap")
                }
                OutlinedButton(onClick = onMixNow, enabled = state.phase == "pass") {
                    Icon(Icons.Rounded.SkipNext, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Mix now")
                }
            }
        }
    }
}

@Composable
private fun TargetCard(state: DjState, onPick: () -> Unit) {
    val repo = rememberAppGraph().vibeDj
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("GET TO A SONG", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            val target = state.target
            if (target == null) {
                Text("Pick a song and Vibe DJ finds a path of songs to get there.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = onPick) { Text("Choose a song") }
            } else {
                // The song chosen, how many mixes away, and the songs on the way (the path starts
                // at the playing song).
                val metas = rememberTracks((target.path + target.uri).distinct())
                val song = metas[target.uri]
                val hops = target.path.size - 1
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Artwork(song?.album?.images?.best(120), null, Modifier.size(56.dp))
                    Column(Modifier.weight(1f)) {
                        Text(song?.name ?: "Looking it up…", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        song?.artists?.firstOrNull()?.let { Text(it.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        val way = when {
                            hops < 1 -> "Finding a way there…"
                            hops == 1 -> "1 transition: it's mixed in next"
                            else -> "$hops transitions (${hops - 1} song${if (hops > 2) "s" else ""} on the way)"
                        }
                        Text("$way · ${if (target.asap) "as soon as possible" else "seamless"}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (hops > 1) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    target.path.forEachIndexed { i, uri ->
                        if (i > 0) Text("→", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Artwork(metas[uri]?.album?.images?.best(64), metas[uri]?.name, Modifier.size(if (i == 0 || i == hops) 40.dp else 32.dp))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onPick) { Text("Change") }
                    TextButton(onClick = { repo.setTarget(null, false) }) { Text("Clear") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TargetSheet(onDismiss: () -> Unit) {
    val repo = rememberAppGraph().vibeDj
    var tracks by remember { mutableStateOf<List<DjPoolTrack>?>(null) }
    var query by remember { mutableStateOf("") }
    var asap by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { tracks = runCatching { repo.poolTracks() }.getOrDefault(emptyList()) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Get to…", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !asap, onClick = { asap = false }, label = { Text("Seamless") })
                FilterChip(selected = asap, onClick = { asap = true }, label = { Text("As soon as possible") })
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search the pool") }, singleLine = true)
            val shown = tracks.orEmpty().filter {
                query.isBlank() || it.name.contains(query, true) || it.artist.contains(query, true)
            }
            LazyColumn(Modifier.fillMaxWidth().height(420.dp)) {
                if (tracks == null) item { Text("Loading…", Modifier.padding(16.dp)) }
                items(shown, key = { it.uri }) { t ->
                    Column(
                        Modifier.fillMaxWidth().clickable { repo.setTarget(t, asap); onDismiss() }.padding(vertical = 10.dp),
                    ) {
                        Text(t.name.ifEmpty { t.uri }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (t.artist.isNotEmpty()) Text(t.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/**
 * The event the set plays for, each with how many of the songs it would mix (or is mixing) suit it,
 * among those already analyzed.
 */
@Composable
private fun EventSection(prefs: DjPrefs, onChange: (DjPrefs) -> Unit) {
    val repo = rememberAppGraph().vibeDj
    val state by repo.state.collectAsStateWithLifecycle()
    val source by repo.source.collectAsStateWithLifecycle()
    val picks by repo.picks.collectAsStateWithLifecycle()
    val counts by produceState<com.taehagen.spotifygood.vibedj.VibeDjRepository.VibeCounts?>(null, state.active, state.poolSize, state.pending == 0, source, picks) {
        value = repo.vibeCounts(state.active)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DjEvent.entries.forEach { e ->
            val n = counts?.counts?.get(e.id)
            HelpChip(prefs.event == e.id, if (n != null) "${e.label} ($n)" else e.label, e.help) { onChange(prefs.copy(event = e.id)) }
        }
    }
    counts?.let {
        Text(
            "Of ${it.total} songs, ${it.analyzed} are analyzed so far; the counts are how many of those suit each event.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A titled card of options that opens and closes; closed, a line says what's set. */
@Composable
private fun OptionsCard(title: String, summary: String, content: @Composable ColumnScope.() -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(title) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (!open) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(if (open) "▴" else "▾", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open) content()
        }
    }
}

@Composable
private fun PrefsSection(prefs: DjPrefs, onChange: (DjPrefs) -> Unit) {
    val lengths = listOf(
        Triple("full", "Full songs", "Each song plays nearly to its end before the mix." to "Album listening with smooth joins."),
        Triple("club", "Club", "Mixes out partway through each song, like a club DJ (set the range below)." to "25–50%: the hook and a chorus, then on to the next."),
        Triple("quick", "Quick", "Moves on within the first minute or so of each song." to "A fast-paced party mix that touches many songs."),
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("How it mixes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Tap a section to open it; long-press an option to see what it does.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OptionsCard(
            "The event",
            DjEvent.entries.firstOrNull { it.id == prefs.event }?.label ?: "Any",
        ) { EventSection(prefs, onChange) }
        OptionsCard(
            "Length & energy",
            "${lengths.firstOrNull { it.first == prefs.length.kind }?.second ?: "Full songs"} · ${DjArc.entries.firstOrNull { it.id == prefs.energyArc }?.label ?: ""}",
        ) {
            Text("Song length", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                lengths.forEach { (k, l, help) -> HelpChip(prefs.length.kind == k, l, help) { onChange(prefs.copy(length = prefs.length.copy(kind = k))) } }
            }
            if (prefs.length.kind == "club") {
                Text("Play ${(prefs.length.min * 100).toInt()}–${(prefs.length.max * 100).toInt()}% of each song", style = MaterialTheme.typography.bodySmall)
                RangeSlider(
                    value = prefs.length.min..prefs.length.max,
                    onValueChange = { onChange(prefs.copy(length = prefs.length.copy(min = it.start, max = it.endInclusive))) },
                    valueRange = 0.1f..0.9f,
                )
            }
            Text("Energy", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DjArc.entries.forEach { a -> HelpChip(prefs.energyArc == a.id, a.label, a.help) { onChange(prefs.copy(energyArc = a.id)) } }
            }
            if (prefs.energyArc == "journey" || prefs.energyArc == "build") {
                Text("Session: ${prefs.sessionMinutes} min", style = MaterialTheme.typography.bodySmall)
                Slider(prefs.sessionMinutes.toFloat(), { onChange(prefs.copy(sessionMinutes = it.toInt())) }, valueRange = 15f..180f, steps = 10)
            }
        }
        OptionsCard("Transitions", "${prefs.styles.size} blend styles · ${prefs.fx.size} effects") {
            Text("Blends", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DjStyle.entries.forEach { s ->
                    val on = s.id in prefs.styles
                    HelpChip(on, s.label, s.help) {
                        val next = if (on) prefs.styles - s.id else prefs.styles + s.id
                        if (next.isNotEmpty()) onChange(prefs.copy(styles = next))
                    }
                }
            }
            Text("Effects into a cut", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DjFx.entries.forEach { f ->
                    val on = f.id in prefs.fx
                    HelpChip(on, f.label, f.help) { onChange(prefs.copy(fx = if (on) prefs.fx - f.id else prefs.fx + f.id)) }
                }
            }
            Text(
                "Like a club DJ: the playing song eases to the next one's tempo, the next comes in on a phrase with its bass cut, and the basslines swap on the downbeat, so one bass plays at a time and two vocals never overlap. Where songs would clash, or a drop calls for it, they cut on the one instead, with a filter, echo, loop riser, vinyl brake or spinback.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OptionsCard(
            "Mixing rules",
            listOfNotNull("plan ahead".takeIf { prefs.planAhead }, "harmonic".takeIf { prefs.harmonic }, "key lock".takeIf { prefs.keyLock }).joinToString(" · ").ifEmpty { "All off" },
        ) {
            Toggle(
                "Plan ahead",
                "Checks the songs that could follow the next one while it's still coming up, so a good mix is always ready (uses a little more data and battery)",
                prefs.planAhead,
            ) { onChange(prefs.copy(planAhead = it)) }
            Toggle("Harmonic mixing", "Prefer songs in compatible keys, and shift the playing song's pitch a semitone or two where they clash", prefs.harmonic) { onChange(prefs.copy(harmonic = it)) }
            Toggle(
                "Key lock",
                if (prefs.keyLock) "Keeps each song's pitch while tempos change" else "Pitch follows tempo like a turntable: the songs glide to meet, smoothest",
                prefs.keyLock,
            ) { onChange(prefs.copy(keyLock = it)) }
        }
    }
}

@Composable
private fun Toggle(title: String, subtitle: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange)
    }
}

@Composable
private fun BackgroundSection() {
    val repo = rememberAppGraph().vibeDj
    val context = androidx.compose.ui.platform.LocalContext.current
    val on by repo.analyzeDownloads.collectAsStateWithLifecycle()
    var info by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        val c = repo.cacheInfo()
        info = "${c.tracks} songs analyzed · ${com.taehagen.spotifygood.ui.components.formatBytes(context, c.bytes)}" +
            if (c.withSound < c.tracks) " · ${c.withSound} with the new sound profile" else ""
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Toggle("Analyze downloads while charging", "So Vibe DJ can mix them offline", on, repo::setAnalyzeDownloads)
        Box(Modifier.fillMaxWidth()) {
            Text(info ?: "", Modifier.align(Alignment.CenterStart), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { scope.launch { repo.clearCache(); info = "0 songs analyzed" } }, Modifier.align(Alignment.CenterEnd)) { Text("Clear") }
        }
    }
}
