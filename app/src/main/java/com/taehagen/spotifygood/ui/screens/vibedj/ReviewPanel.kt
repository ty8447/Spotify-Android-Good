package com.taehagen.spotifygood.ui.screens.vibedj

// Transition review, a developer tool: rate each mix Vibe DJ makes, mark what was wrong, and share
// the log (with what each mix was planned from) for tuning. Everything for it in the app is in this
// file; VibeDjScreen shows [ReviewCard] and [ReviewSection]. The native side is dj/review.rs.

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.taehagen.spotifygood.AppGraph
import com.taehagen.spotifygood.data.callOffMain
import com.taehagen.spotifygood.data.callUnitOffMain
import com.taehagen.spotifygood.data.putStrings
import com.taehagen.spotifygood.data.rpcArgs
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import com.taehagen.spotifygood.vibedj.DjTransition
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.put

@Serializable
private data class ReviewSide(val uri: String = "", val name: String = "", val artist: String = "", val bpm: Float? = null, val key: String? = null)

@Serializable
private data class ReviewEntry(
    val id: Long,
    val a: ReviewSide = ReviewSide(),
    val b: ReviewSide = ReviewSide(),
    val transition: DjTransition? = null,
    val reasons: List<String> = emptyList(),
    val missed: Boolean = false,
    val rating: String? = null,
    val tags: List<String> = emptyList(),
    val note: String = "",
)

@Serializable
private data class ReviewState(
    val on: Boolean = false,
    val skip: Boolean = false,
    val total: Int = 0,
    val rated: Int = 0,
    /** Mixes heard and still to rate (never the captured ones still playing). */
    val toRate: Int = 0,
    /** Still to rate, newest first. */
    val pending: List<ReviewEntry> = emptyList(),
    /** Rated, newest first. */
    val reviewed: List<ReviewEntry> = emptyList(),
    /** Each planner version's round of ratings in a line (good+ %, bad %, top issues). */
    val stats: List<String> = emptyList(),
)

@Serializable
private data class ReviewExport(val json: String = "")

private val RATINGS = listOf("amazing" to "Amazing", "good" to "Good", "okay" to "Okay", "bad" to "Bad")

/** What can be wrong with a mix (tap any; there's a note for the rest). */
private val ISSUES = listOf(
    "lyrics_overlap" to "Lyrics overlap",
    "cut_lyrics" to "Cut lyrics",
    "wrong_vibe" to "Wrong vibe",
    "energy_jump" to "Energy jump",
    "rhythm" to "Rhythm (1/4 vs 1/8)",
    "beats_drift" to "Beats drift",
    "bad_fade" to "Bad fade",
    "too_early" to "Too early",
    "too_late" to "Too late",
    "loop_stutter" to "Loop stutter",
    "key_clash" to "Key clash",
    "volume_jump" to "Volume jump",
    "click" to "Pop / click",
    "awkward_cut" to "Awkward cut",
    "should_blend" to "Should have blended",
    "too_short" to "Blend too short",
    "fx_wrong" to "Effect didn't fit",
)

private suspend fun AppGraph.reviewState(): ReviewState? = runCatching { rpc.callOffMain<ReviewState>("dj.review.state") }.getOrNull()

/**
 * The mixes to rate while Vibe DJ plays with review on (newest first), and apart from them the ones
 * rated. Each can be played again (its first song from just before the mix) or deleted (not heard).
 */
@Composable
fun ReviewCard(current: String?) {
    val graph = rememberAppGraph()
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ReviewState?>(null) }
    // Refreshed as songs change, and every few seconds (a mix is captured as it's armed).
    LaunchedEffect(current) {
        while (true) {
            state = graph.reviewState()
            delay(4_000)
        }
    }
    val s = state ?: return
    if (!s.on) return
    var rated by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val list = if (rated) s.reviewed else s.pending
    val i = index.coerceIn(0, list.lastIndex.coerceAtLeast(0))
    fun act(method: String, id: Long) = scope.launch {
        error = runCatching { graph.rpc.callUnitOffMain(method, rpcArgs { put("id", id) }) }.exceptionOrNull()?.message
        state = graph.reviewState()
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("REVIEW", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = !rated, onClick = { rated = false; index = 0 }, label = { Text("To rate (${s.toRate})") })
                FilterChip(selected = rated, onClick = { rated = true; index = 0 }, label = { Text("Rated (${s.rated})") })
            }
            val e = list.getOrNull(i)
            if (e == null) {
                Text(
                    if (rated) "Mixes you rate move here." else "Mixes show up here as they're planned. Rate each after you hear it.",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else androidx.compose.runtime.key(e.id) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1} of ${list.size}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { index = i - 1 }, enabled = i > 0) { Text("Newer") }
                    TextButton(onClick = { index = i + 1 }, enabled = i < list.lastIndex) { Text("Older") }
                }
                // The fields restart for each mix shown (a saved one leaves the list).
                ReviewForm(e, onReplay = { act("dj.review.replay", e.id) }, onDelete = { act("dj.review.delete", e.id) }) { rating, tags, note ->
                    scope.launch {
                        runCatching {
                            graph.rpc.callUnitOffMain("dj.review.rate", rpcArgs { put("id", e.id); put("rating", rating); putStrings("tags", tags); put("note", note) })
                        }
                        state = graph.reviewState()
                    }
                }
            }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun ReviewForm(e: ReviewEntry, onReplay: () -> Unit, onDelete: () -> Unit, onSave: (String?, List<String>, String) -> Unit) {
    var rating by remember { mutableStateOf(e.rating) }
    var tags by remember { mutableStateOf(e.tags.toSet()) }
    var note by remember { mutableStateOf(e.note) }
    val t = e.transition
    Text("${e.a.name.ifEmpty { "?" }} → ${e.b.name.ifEmpty { "?" }}", fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(
        listOfNotNull(
            t?.let { fxLabel(it.fx) + styleLabel(it.style) },
            t?.takeIf { it.beats > 0 }?.let { "${it.beats} beats" },
            t?.let { "at ${fmt(it.mixStartMs)}" },
            if (e.missed) "didn't happen" else null,
        ).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (e.reasons.isNotEmpty()) Text("Why: " + e.reasons.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onReplay) { Text("Play again") }
        TextButton(onClick = onDelete) { Text("Didn't hear it · delete") }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RATINGS.forEach { (id, label) -> FilterChip(selected = rating == id, onClick = { rating = if (rating == id) null else id }, label = { Text(label) }) }
    }
    Text("What was wrong", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ISSUES.forEach { (id, label) ->
            val on = id in tags
            FilterChip(selected = on, onClick = { tags = if (on) tags - id else tags + id }, label = { Text(label) })
        }
    }
    OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), placeholder = { Text("Anything else") }, minLines = 1, maxLines = 4)
    Button(
        onClick = {
            onSave(rating, tags.toList(), note)
            // Cleared for the next one (a rated mix moves to Rated).
            if (e.rating == null) {
                rating = null
                tags = emptySet()
                note = ""
            }
        },
        // A rating moves it to Rated; the issues and note go with it.
        enabled = rating != null,
    ) {
        Text(if (e.rating != null) "Update" else "Save")
    }
}

/** The review switches, the count so far, and sharing or clearing the log. */
@Composable
fun ReviewSection() {
    val graph = rememberAppGraph()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var state by remember { mutableStateOf<ReviewState?>(null) }
    LaunchedEffect(Unit) { state = graph.reviewState() }
    val s = state ?: ReviewState()
    fun mode(on: Boolean, skip: Boolean) = scope.launch {
        runCatching { graph.rpc.callUnitOffMain("dj.review.mode", rpcArgs { put("on", on); put("skip", skip) }) }
        state = graph.reviewState()
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Captures each mix with what it was planned from, to rate and send back for tuning.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Capture mixes to rate", Modifier.weight(1f))
            Switch(checked = s.on, onCheckedChange = { mode(it, s.skip && it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Skip to the mixes")
                Text("Plays 30 s before and after each mix, skipping the rest of the song.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = s.skip, enabled = s.on, onCheckedChange = { mode(s.on, it) })
        }
        Text("${s.total} captured · ${s.rated} rated", style = MaterialTheme.typography.bodySmall)
        s.stats.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = s.total > 0, onClick = {
                scope.launch {
                    val doc = runCatching { graph.rpc.callOffMain<ReviewExport>("dj.review.export").json }.getOrNull() ?: return@launch
                    val file = java.io.File(context.cacheDir, "vibe-dj-review-${System.currentTimeMillis()}.json").apply { writeText(doc) }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.profilephotos", file)
                    val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "Share the review log"))
                }
            }) { Text("Share log") }
            TextButton(enabled = s.total > 0, onClick = {
                scope.launch {
                    runCatching { graph.rpc.callUnitOffMain("dj.review.clear") }
                    state = graph.reviewState()
                }
            }) { Text("Clear") }
        }
    }
}
