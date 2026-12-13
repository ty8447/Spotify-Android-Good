package com.taehagen.spotifygood.ui.screens.playlist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.taehagen.spotifygood.model.transitionInto
import com.taehagen.spotifygood.model.PlaylistItem
import com.taehagen.spotifygood.model.best
import com.taehagen.spotifygood.ui.components.Artwork
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
private data class Harmonized(val itemIds: List<String> = emptyList(), val etag: String? = null)

private sealed interface ReorderStep {
    data object Confirm : ReorderStep
    data object Loading : ReorderStep
    data class Suggested(val order: List<PlaylistItem>, val etag: String) : ReorderStep
    data class Message(val title: String, val body: String, val retry: Boolean = false) : ReorderStep
}

/**
 * Spotify's Smart Reorder: confirm, fetch the suggested order (by bpm and key; pairs with custom
 * transitions stay together), show it, apply it on the server. [items]: the playlist's rows.
 */
@Composable
internal fun SmartReorderFlow(playlistUri: String, items: List<PlaylistItem>, attrs: Map<String, AudioAttr>, onDone: (applied: Boolean) -> Unit) {
    val graph = rememberAppGraph()
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<ReorderStep>(ReorderStep.Confirm) }
    var applying by remember { mutableStateOf(false) }
    val ids = items.mapNotNull { it.uid }
    // Runs of songs joined by custom transitions stay together.
    val chains = remember(items) {
        val out = mutableListOf<MutableList<String>>()
        items.forEachIndexed { i, item ->
            val next = items.getOrNull(i + 1)
            if (item.transitionInto(next)?.custom == true && item.uid != null && next?.uid != null) {
                val last = out.lastOrNull()
                if (last != null && last.last() == item.uid) last += next.uid!! else out += mutableListOf(item.uid!!, next.uid!!)
            }
        }
        out.toList()
    }

    fun body(etag: String? = null): JsonObject = buildJsonObject {
        put("uri", playlistUri)
        etag?.let { put("etag", it) }
        put("chains", JsonArray(chains.map { c -> JsonArray(c.map(::JsonPrimitive)) }))
    }

    fun fetch() {
        if (ids.size < 3) {
            step = ReorderStep.Message("Not enough tracks to reorder", "Add more tracks to use Smart Reorder on this Mix.")
            return
        }
        step = ReorderStep.Loading
        scope.launch {
            runCatching { graph.rpc.call<Harmonized>("playlist.harmonize", body()) }
                .onSuccess { h ->
                    val byId = items.filter { it.uid != null }.associateBy { it.uid!! }
                    val order = h.itemIds.mapNotNull { byId[it] }
                    step = when {
                        h.etag == null || order.isEmpty() -> ReorderStep.Message("Something went wrong", "We couldn't reorder your playlist. Try again or use Smart Reorder later.", retry = true)
                        order.map { it.uid } == ids.take(order.size) ->
                            ReorderStep.Message("Your playlist has already been reordered", "You can use Smart Reorder again if you make changes to this playlist.")
                        else -> ReorderStep.Suggested(order, h.etag)
                    }
                }
                .onFailure { step = ReorderStep.Message("Something went wrong", "We couldn't reorder your playlist. Try again or use Smart Reorder later.", retry = true) }
        }
    }

    when (val s = step) {
        ReorderStep.Confirm -> AlertDialog(
            onDismissRequest = { onDone(false) },
            title = { Text("Get smoother transitions with Smart Reorder") },
            text = { Text("Reordering your playlists by bpm and key makes transitions sound better.") },
            confirmButton = { Button(onClick = ::fetch) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { onDone(false) }) { Text("Cancel") } },
        )
        ReorderStep.Loading -> Dialog(onDismissRequest = {}) { CircularProgressIndicator() }
        is ReorderStep.Message -> AlertDialog(
            onDismissRequest = { onDone(false) },
            title = { Text(s.title) },
            text = { Text(s.body) },
            confirmButton = { if (s.retry) Button(onClick = ::fetch) { Text("Try again") } else TextButton(onClick = { onDone(false) }) { Text("Close") } },
            dismissButton = { if (s.retry) TextButton(onClick = { onDone(false) }) { Text("Close") } },
        )
        is ReorderStep.Suggested -> Dialog(onDismissRequest = { onDone(false) }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(color = Color(0xFF121212), contentColor = Color.White, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    Text(
                        "Suggested order", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    )
                    LazyColumn(Modifier.weight(1f)) {
                        itemsIndexed(s.order, key = { _, it -> it.uid ?: it.uri ?: "" }) { i, item ->
                            val track = item.track
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${i + 1}", color = Color(0xFFB3B3B3), modifier = Modifier.width(28.dp))
                                Artwork(track?.album?.images?.best(), null, Modifier.size(44.dp), RoundedCornerShape(4.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(track?.name ?: item.episode?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        track?.artists?.joinToString(", ") { it.name }.orEmpty(), color = Color(0xFFB3B3B3),
                                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                BpmKeyBadge(attrs[item.uri], track?.durationMs)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { onDone(false) }, modifier = Modifier.weight(1f)) { Text("Cancel") }
                        Button(
                            onClick = {
                                if (applying) return@Button
                                applying = true
                                scope.launch {
                                    runCatching { graph.rpc.call<Harmonized>("playlist.harmonizeSave", body(s.etag)) }
                                        .onSuccess { onDone(true) }
                                        .onFailure {
                                            applying = false
                                            step = ReorderStep.Message("Something went wrong", "We couldn't reorder your playlist. Try again or use Smart Reorder later.", retry = true)
                                        }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1ED760), contentColor = Color.Black),
                            modifier = Modifier.weight(1f),
                        ) { Text(if (applying) "Applying…" else "Apply", fontWeight = FontWeight.Bold) }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}
