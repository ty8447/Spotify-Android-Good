package com.taehagen.spotifygood.ui.screens.playlist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.taehagen.spotifygood.data.callOffMain
import com.taehagen.spotifygood.AppGraph
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * The row under a playlist's buttons, as Spotify has it: "Video" (songs with a music video play it
 * and show its thumbnail) and "Select" (check songs to add them to a playlist or the queue).
 * An owned playlist also gets "Mix" here ([mix]).
 */
@Composable
internal fun PlaylistViewRow(
    videoOn: Boolean,
    selecting: Boolean,
    onVideo: () -> Unit,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    mix: (@Composable () -> Unit)? = null,
) {
    Row(modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        mix?.invoke()
        FilterChip(
            selected = videoOn,
            onClick = onVideo,
            leadingIcon = { Icon(Icons.Rounded.OndemandVideo, null, Modifier.size(18.dp)) },
            label = { Text("Video") },
        )
        FilterChip(
            selected = selecting,
            onClick = onSelect,
            leadingIcon = { Icon(Icons.Rounded.CheckCircleOutline, null, Modifier.size(18.dp)) },
            label = { Text("Select") },
        )
    }
}

@Serializable
private data class VideoThumbs(val thumbs: Map<String, String> = emptyMap())

/** Music-video thumbnails by song URI; "" marks a song looked up without one (kept for the app's life). */
private val thumbCache = ConcurrentHashMap<String, String>()

/** The music-video thumbnails of [uris] while video mode is [on] (songs without a video are absent). */
@Composable
internal fun rememberVideoThumbs(graph: AppGraph, uris: List<String>, on: Boolean): Map<String, String> {
    var thumbs by remember { mutableStateOf(thumbCache.filterValues { it.isNotEmpty() }) }
    LaunchedEffect(on, uris) {
        if (!on) return@LaunchedEffect
        val missing = uris.filter { it.startsWith("spotify:track:") && !thumbCache.containsKey(it) }.distinct()
        for (chunk in missing.chunked(100)) {
            val found = runCatching {
                graph.rpc.callOffMain<VideoThumbs>(
                    "catalog.videoThumbs",
                    buildJsonObject { put("uris", JsonArray(chunk.map(::JsonPrimitive))) },
                ).thumbs
            }.getOrNull() ?: continue
            chunk.forEach { thumbCache[it] = found[it].orEmpty() }
            thumbs = thumbCache.filterValues { it.isNotEmpty() }
        }
    }
    return if (on) thumbs else emptyMap()
}

/**
 * The floating bar while songs are selected: cancel (deselects all and leaves selection), add the
 * selected songs to a playlist, or to the queue.
 */
@Composable
internal fun SelectionBar(
    count: Int,
    onCancel: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onAddToQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(16.dp),
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp),
    ) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, contentDescription = "Cancel selection") }
            Text(
                if (count == 1) "1 song" else "$count songs",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAddToPlaylist) {
                Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add to playlist")
            }
            TextButton(onClick = onAddToQueue) {
                Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("Queue")
            }
        }
    }
}
