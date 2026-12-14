package com.taehagen.spotifygood.ui.screens.wrapped

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.taehagen.spotifygood.model.MediaRef
import com.taehagen.spotifygood.ui.components.MediaCarousel
import com.taehagen.spotifygood.ui.components.SectionHeader

private val Lilac = Color(0xFFA1A2F7)

/** The season's colours: the chip's outline, the banner, the badge. */
internal val WrappedRainbow = listOf(Color(0xFFFFC862), Color(0xFF8FB339), Color(0xFF89BCF8), Color(0xFF6C5CDF))

/** What the Wrapped feed opens. */
internal class WrappedActions(
    val stories: () -> Unit,
    val media: (MediaRef) -> Unit,
    val actions: (MediaRef) -> Unit,
    val videos: (List<WrappedTile>, Int) -> Unit,
)

/** Home with its Wrapped chip on: the season's shortcuts, the way into the story, and its shelves. */
internal fun LazyListScope.wrappedFeed(home: WrappedHome, on: WrappedActions) {
    home.sections.forEachIndexed { index, section ->
        item(key = "wrapped:$index:${section.id}", contentType = "wrapped:${section.kind}") {
            when (section.kind) {
                "shortcuts" -> Shortcuts(section.items, home, on)
                "banner" -> Banner(home.year.orEmpty(), on.stories)
                "videos" -> Videos(section, on)
                else -> MediaCarousel(section.title, section.items.mapNotNull { it.media }, onItemClick = on.media, onItemLongClick = on.actions)
            }
        }
    }
}

@Composable
private fun Shortcuts(items: List<WrappedTile>, home: WrappedHome, on: WrappedActions) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { t ->
                    val modifier = Modifier.weight(1f)
                    when (t.kind) {
                        "stories" -> Shortcut("Your Wrapped", modifier, on.stories) { Badge(home.year?.takeLast(2)?.let { "’$it" } ?: "★") }
                        "section" -> {
                            val videos = home.sections.firstOrNull { it.kind == "videos" && t.section in it.id }
                            Shortcut(videos?.title ?: "Your Artist Messages", modifier, { videos?.let { on.videos(it.items, 0) } }) { Cover(videos?.items?.firstOrNull()?.image) }
                        }
                        else -> t.media?.let { m -> Shortcut(m.name, modifier, { on.media(m) }) { Cover(m.images.firstOrNull()?.url) } }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Cover(url: String?) {
    AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

@Composable
private fun Badge(text: String) {
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(WrappedRainbow)), Alignment.Center) {
        Text(text, color = Color.Black, fontSize = 20.sp, fontFamily = wrappedFont(900, 130), fontWeight = FontWeight.Black)
    }
}

@Composable
private fun Shortcut(label: String, modifier: Modifier, onClick: () -> Unit, art: @Composable () -> Unit) {
    Row(
        modifier.height(56.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(56.dp)) { art() }
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp))
    }
}

@Composable
private fun Banner(year: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(220.dp).clip(shape).background(Color(0xFF1A1A1A))
            .background(
                Brush.verticalGradient(
                    0f to Color(0xFF5F8008).copy(alpha = 0.5f), 0.12f to Color(0xFF6C5CDF).copy(alpha = 0.55f), 0.32f to Color.Transparent,
                    0.68f to Color.Transparent, 0.88f to Color(0xFF6C5CDF).copy(alpha = 0.55f), 1f to Color(0xFF89BCF8).copy(alpha = 0.7f),
                ),
            )
            .border(2.dp, Brush.linearGradient(WrappedRainbow), shape).clickable(onClick = onClick),
        Alignment.Center,
    ) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
            Text(
                listOf("Your", year, "Wrapped").filter { it.isNotEmpty() }.joinToString(" "), color = Lilac, fontSize = 24.sp, lineHeight = 28.sp,
                textAlign = TextAlign.Center, fontFamily = wrappedFont(900, 150), fontWeight = FontWeight.Black,
            )
            Text("Dive into your year in listening.", color = Lilac, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            Button(onClick, colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) { Text("Let's go") }
        }
    }
}

@Composable
private fun Videos(section: WrappedSection, on: WrappedActions) {
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(title = section.title)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(section.items, key = { i, t -> "$i:${t.manifestId}" }) { i, t ->
                Box(Modifier.width(146.dp).height(220.dp).clip(RoundedCornerShape(10.dp)).clickable { on.videos(section.items, i) }) {
                    Cover(t.image)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
                    Text(
                        t.title, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
                    )
                }
            }
        }
    }
}
