package com.taehagen.spotifygood.ui.screens.wrapped

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.rive.runtime.kotlin.core.Fit
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.NumberFormat

/**
 * What a card may ask of the story around it: to [play] another of its audio previews, and to hold
 * the story's own buttons back while it is [asking] something.
 */
internal class WrappedScope(val muted: Boolean, val play: (JsonObject?) -> Unit, val asking: (Boolean) -> Unit)

/** The contents of [card] over its background. A template without its own layout shows its texts. */
@Composable
internal fun BoxScope.WrappedCardContent(card: WrappedCard, scope: WrappedScope) {
    val c = card.content
    when (card.template) {
        "title" -> Headline(c.paragraph("paragraph") ?: c.paragraph("title"))
        "titleSubtitle", "titleSubtitleButton", "wrappedPlaces1", "wrappedTwinIntro", "outroWrapUp" -> Headline(c.paragraph("title"), c.paragraph("subtitle"))
        "introWelcomeMessage", "introWelcomeMessageV3" -> Headline(c.paragraph("welcomeMessage") ?: c.paragraph("welcomeMessageTitle"))
        "introLiveCounter" -> Headline(c.paragraph("fallbackTitle"))
        "artistCardsIntro" -> Headline(c.paragraph("header"), c.paragraph("body"))
        "entityTitle", "entityTitleSubtitle" -> Entity(c.url("image"), listOf(c.paragraph("title"), c.paragraph("subtitle")))
        "wrappedTwinGift" -> Entity(c.url("image"), listOf(c.paragraph("title"), c.paragraph("subtitle"), c.paragraph("footer")), above = c.paragraph("header"))
        "introTrack" -> IntroTrack(c)
        "minutesListenedReveal" -> Minutes(c)
        "listeningAgeReveal" -> ListeningAge(c, scope)
        "topGenreList" -> Genres(c, scope)
        "relationshipStatusReveal" -> SoundStatus(c)
        "topSongJourneyFramingReveal" -> SongReveal(c)
        "topFiveSongs" -> RankedRows(c.paragraph("header"), c.list("listItems"), "position", "title", "subtitle", "image", scope)
        "topAlbumsList" -> Albums(c, scope)
        "topPlaylistsList" -> Playlists(c, scope)
        "topAlbumsCarousel" -> AlbumCrate(c, scope)
        "wrappedPlaces2" -> ListeningPlace(c, scope)
        "artistCardsReveal" -> ArtistCards(c, scope)
        "artistCardsList" -> ArtistList(c)
        "video" -> c.obj("video").let { v -> WrappedVideo(Modifier.fillMaxSize(), v.obj("source").str("url"), v.obj("source").str("manifestId"), muted = scope.muted) }
        "wrappedTwinSearching" -> TwinProfile(c)
        "wrappedTwinTelepathy" -> Telepathy(c)
        "timeMachine2" -> TimeMachine(c, scope)
        "summaryShare" -> Summary(c)
        "unknown" -> Unknown(c, scope, hasAudio = card.audio != null)
        else -> Generic(c)
    }
}

/** Appears [delayMs] after its card opens, sliding up a little. */
@Composable
private fun Reveal(delayMs: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(delayMs.toLong())
        shown = true
    }
    AnimatedVisibility(shown, modifier, enter = fadeIn(tween(500)) + slideInVertically(tween(500)) { it / 4 }) { content() }
}

@Composable
private fun BoxScope.Headline(title: WrappedText?, subtitle: WrappedText? = null) {
    Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        Reveal(500) { WrappedParagraph(title) }
        if (subtitle != null) Reveal(1_100) { WrappedParagraph(subtitle) }
    }
}

@Composable
private fun Art(url: String?, modifier: Modifier, corner: Dp = 4.dp, description: String? = null) {
    AsyncImage(model = url, contentDescription = description, contentScale = ContentScale.Crop, modifier = modifier.clip(RoundedCornerShape(corner)).background(Color.White.copy(alpha = 0.08f)))
}

@Composable
private fun BoxScope.Entity(image: String?, lines: List<WrappedText?>, above: WrappedText? = null) {
    Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        WrappedParagraph(above)
        Reveal(400) { Art(image, Modifier.fillMaxWidth(0.82f).aspectRatio(1f)) }
        lines.filterNotNull().forEachIndexed { i, line -> Reveal(900 + 400 * i) { WrappedParagraph(line) } }
    }
}

@Composable
private fun BoxScope.IntroTrack(c: JsonObject) {
    val reveal = c.obj("trackReveal")
    Entity(c.url("albumArt"), listOf(reveal.paragraph("dateLine"), reveal.paragraph("revealTitle"), reveal.paragraph("trackAndArtist")))
}

@Composable
private fun BoxScope.Minutes(c: JsonObject) {
    val minutes = c.int("minutes") ?: 0
    val tiers = c.list("tiers")
    val count = remember { Animatable(0f) }
    LaunchedEffect(minutes) { count.animateTo(minutes.toFloat(), tween(3_500, delayMillis = 400, easing = FastOutSlowInEasing)) }
    val done = count.value >= minutes
    // The praise grows with the number, as the client's tiers do.
    val tier = tiers.getOrNull(((count.value / minutes.coerceAtLeast(1)) * tiers.size).toInt().coerceAtMost(tiers.lastIndex))
    val title = c.paragraph("title")
    Column(Modifier.align(Alignment.Center).padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        WrappedParagraph(tier.paragraph("title"))
        Text(
            NumberFormat.getIntegerInstance().format(count.value.toInt()),
            color = wrappedColor(title?.spans?.firstOrNull()?.color), fontSize = 64.sp, fontFamily = wrappedFont(1000, 110), fontWeight = FontWeight.Black, maxLines = 1, softWrap = false,
        )
        WrappedParagraph(title)
        // Keeps its place while hidden, so the number does not jump.
        WrappedParagraph(c.paragraph("associatedDataPoint"), Modifier.graphicsLayer { alpha = if (done) 1f else 0f })
    }
}

@Composable
private fun Age(value: Int, color: Color) {
    val shown = remember(value) { Animatable(0f) }
    LaunchedEffect(value) { shown.animateTo(value.toFloat(), tween(1_200, delayMillis = 300)) }
    Text("${shown.value.toInt()}", color = color, fontSize = 120.sp, lineHeight = 124.sp, fontFamily = wrappedFont(1000, 110), fontWeight = FontWeight.Black)
}

@Composable
private fun BoxScope.ListeningAge(c: JsonObject, scope: WrappedScope) {
    val quiz = c.obj("quizFlow")
    val last = quiz.int("lastYearListeningAge")
    val age = c.int("listeningAge") ?: 0
    val color = wrappedColor((quiz.paragraph("quizTitle") ?: c.paragraph("resultTitle"))?.spans?.firstOrNull()?.color)
    var guess by remember { mutableStateOf<Int?>(null) }
    val asking = quiz != null && last != null && guess == null
    LaunchedEffect(asking) { scope.asking(asking) }
    if (quiz != null && last != null && guess == null) {
        Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp).padding(bottom = 120.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            WrappedParagraph(quiz.paragraph("quizTitle"))
            Age(last, color)
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp).padding(bottom = 40.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
            WrappedParagraph(quiz.paragraph("quizPrompt"))
            listOf("youngerQuizButton" to -1, "sameAgeQuizButton" to 0, "olderQuizButton" to 1).forEach { (key, value) ->
                val b = quiz.obj(key) ?: return@forEach
                Box(
                    Modifier.fillMaxWidth().clip(CircleShape).background(wrappedColor(b.str("backgroundColor"), Color.Black))
                        .border(1.dp, wrappedColor(b.str("outlineColor")), CircleShape)
                        .clickable {
                            guess = value
                            scope.play(c.obj("audioPreview"))
                        }.padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { WrappedParagraph(b.paragraph("label")) }
            }
        }
    } else {
        Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
            if (last != null) guess?.let { WrappedParagraph(quiz.paragraph(if (it == age.compareTo(last)) "feedbackCorrect" else "feedbackWrong")) }
            Age(age, color)
            Reveal(1_500) { WrappedParagraph(c.paragraph("resultTitle")) }
            Reveal(2_000) { WrappedParagraph(c.paragraph("resultSubtitle")) }
        }
    }
}

@Composable
private fun BoxScope.Genres(c: JsonObject, scope: WrappedScope) {
    val genres = c.list("genres")
    var selected by remember { mutableIntStateOf(0) }
    var song by remember { mutableIntStateOf(0) }
    Column(Modifier.align(Alignment.Center).padding(horizontal = 20.dp)) {
        WrappedParagraph(c.paragraph("title"), Modifier.fillMaxWidth().padding(bottom = 20.dp))
        genres.forEachIndexed { i, g ->
            val color = if (i == selected) wrappedColor(c.str("selectedColor")) else null
            Column(
                Modifier.fillMaxWidth().clickable {
                    val previews = g.list("audioPreviews")
                    song = if (i == selected) song + 1 else 0
                    selected = i
                    if (previews.isNotEmpty()) scope.play(previews[song % previews.size])
                }.padding(vertical = 14.dp).animateContentSize(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    WrappedParagraph(g.paragraph("rankLabel"), color = color)
                    WrappedParagraph(g.paragraph("genreName"), maxLines = 1, color = color, align = TextAlign.Start)
                }
                if (i == selected) WrappedParagraph(g.paragraph("retuneText"), Modifier.padding(top = 4.dp), color = color)
            }
            if (i < genres.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(wrappedColor(c.paragraph("title")?.spans?.firstOrNull()?.color).copy(alpha = 0.6f)))
        }
    }
}

@Composable
private fun BoxScope.SoundStatus(c: JsonObject) {
    Column(Modifier.align(Alignment.TopCenter).padding(top = 160.dp).padding(horizontal = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Reveal(3_000) { WrappedParagraph(c.paragraph("header")) }
        Reveal(3_400) { WrappedParagraph(c.paragraph("title")) }
    }
    Reveal(4_000, Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp).padding(bottom = 180.dp)) { WrappedParagraph(c.paragraph("subtitle")) }
}

@Composable
private fun BoxScope.SongReveal(c: JsonObject) {
    val song = c.obj("song")
    val canvas = song.obj("video").obj("source").str("url")
    if (canvas != null) {
        Reveal(2_500, Modifier.fillMaxSize()) {
            Box {
                WrappedVideo(Modifier.fillMaxSize(), url = canvas)
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
            }
        }
    }
    val lines = listOf(c.paragraph("revealTitle") ?: song.paragraph("rank"), song.paragraph("songName"), song.paragraph("artistName"), song.paragraph("flavorText"))
    Column(
        Modifier.align(if (canvas != null) Alignment.BottomCenter else Alignment.Center).padding(horizontal = 24.dp).padding(bottom = if (canvas != null) 130.dp else 0.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
    ) {
        if (canvas == null) Reveal(2_500) { Art(song.url("coverImage"), Modifier.fillMaxWidth(0.8f).aspectRatio(1f)) }
        lines.filterNotNull().forEachIndexed { i, line -> Reveal(3_000 + 300 * i) { WrappedParagraph(line) } }
    }
}

/** Ranked rows with artwork; tapping one plays its preview. */
@Composable
private fun BoxScope.RankedRows(title: WrappedText?, items: List<JsonObject>, rank: String, name: String, by: String, image: String, scope: WrappedScope) {
    Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp), Arrangement.spacedBy(12.dp)) {
        WrappedParagraph(title, Modifier.fillMaxWidth().padding(bottom = 12.dp))
        items.forEachIndexed { i, item ->
            Reveal(300 + 150 * i) {
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = item.obj("audioPreview") != null) { scope.play(item.obj("audioPreview")) },
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    WrappedParagraph(item.paragraph(rank))
                    Art(item.url(image), Modifier.size(64.dp))
                    Column(Modifier.weight(1f)) {
                        WrappedParagraph(item.paragraph(name), maxLines = 1, align = TextAlign.Start)
                        WrappedParagraph(item.paragraph(by), maxLines = 1, align = TextAlign.Start, glows = false)
                    }
                }
            }
        }
    }
}

/** Where the five covers of a collage go: left, top and size as parts of its width; a slight tilt. */
private val COLLAGE = listOf(
    floatArrayOf(0.09f, 0.00f, 0.34f, -3f), floatArrayOf(0.49f, 0.08f, 0.32f, 4f), floatArrayOf(0.00f, 0.32f, 0.31f, 2f),
    floatArrayOf(0.31f, 0.40f, 0.32f, -2f), floatArrayOf(0.66f, 0.34f, 0.33f, 3f),
)

/** The covers of a top five, scattered; tapping one is tapping its row. */
@Composable
private fun Collage(images: List<String?>, chosen: Int, modifier: Modifier = Modifier, onClick: (Int) -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth().aspectRatio(1.36f)) {
        val w = maxWidth
        images.take(COLLAGE.size).forEachIndexed { i, url ->
            val (x, y, size, tilt) = COLLAGE[i]
            val scale by animateFloatAsState(if (i == chosen) 1.18f else 1f, label = "cover")
            Art(
                url,
                Modifier.offset(w * x, w * y).zIndex(if (i == chosen) 1f else 0f).size(w * size)
                    .graphicsLayer {
                        rotationZ = tilt
                        scaleX = scale
                        scaleY = scale
                    }.clickable { onClick(i) },
            )
        }
    }
}

@Composable
private fun BoxScope.Playlists(c: JsonObject, scope: WrappedScope) {
    val playlists = c.list("playlists")
    var open by remember { mutableIntStateOf(-1) }
    fun tap(i: Int) {
        open = if (i == open) -1 else i
        if (open == i) scope.play(playlists[i].obj("audioPreview"))
    }
    Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp).padding(bottom = 40.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        WrappedParagraph(c.paragraph("title"))
        WrappedParagraph(c.paragraph("subtitle"))
        Collage(playlists.map { it.url("coverImage") }, open, Modifier.padding(vertical = 8.dp), ::tap)
        playlists.forEachIndexed { i, p ->
            Column(Modifier.clickable { tap(i) }, Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    WrappedParagraph(p.paragraph("rank"), glows = false)
                    WrappedParagraph(p.paragraph("name"), maxLines = 1)
                }
                if (i == open) {
                    WrappedParagraph(p.paragraph("associatedDataPoint"))
                    WrappedParagraph(p.paragraph("associatedDataPoint2"))
                }
            }
        }
    }
}

@Composable
private fun BoxScope.Albums(c: JsonObject, scope: WrappedScope) {
    val albums = c.list("albums")
    var chosen by remember { mutableIntStateOf(-1) }
    fun tap(i: Int) {
        chosen = i
        scope.play(albums[i].obj("audioPreview"))
    }
    Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp).padding(bottom = 40.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        WrappedParagraph(c.paragraph("title"))
        Collage(albums.map { it.url("albumImage") }, chosen, Modifier.padding(vertical = 8.dp), ::tap)
        albums.forEachIndexed { i, a ->
            Row(Modifier.fillMaxWidth().clickable { tap(i) }, Arrangement.spacedBy(10.dp)) {
                WrappedParagraph(a.paragraph("rank"), glows = false)
                Column {
                    WrappedParagraph(a.paragraph("albumName"), maxLines = 1, align = TextAlign.Start)
                    WrappedParagraph(a.paragraph("artistName"), maxLines = 1, align = TextAlign.Start, glows = false)
                }
            }
        }
    }
}

@Composable
private fun BoxScope.AlbumCrate(c: JsonObject, scope: WrappedScope) {
    val albums = c.list("albums")
    val pager = rememberPagerState { albums.size }
    LaunchedEffect(pager.settledPage) { scope.play(albums.getOrNull(pager.settledPage).obj("audioPreview")) }
    Column(Modifier.align(Alignment.Center), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 48.dp), pageSpacing = 12.dp, verticalAlignment = Alignment.Top) { i ->
            val a = albums[i]
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Art(a.url("albumImage"), Modifier.fillMaxWidth().aspectRatio(1f), description = a.obj("albumImage").str("altText"))
                Spacer(Modifier.height(4.dp))
                WrappedParagraph(a.paragraph("highlight"))
                WrappedParagraph(a.paragraph("albumName"), maxLines = 3)
                WrappedParagraph(a.paragraph("artistName"), maxLines = 2)
                WrappedParagraph(a.paragraph("associatedDataPoint"))
            }
        }
        if (pager.currentPage == 0) WrappedParagraph(c.obj("swipeHint").paragraph("text"))
    }
}

private val MANIFEST = Regex("sources/([0-9a-f]{32})")

@Composable
private fun BoxScope.ListeningPlace(c: JsonObject, scope: WrappedScope) {
    val video = c.obj("video")
    WrappedVideo(Modifier.fillMaxSize(), manifestId = video.str("manifestId") ?: video.str("url")?.let { MANIFEST.find(it)?.groupValues?.get(1) }, poster = video.str("thumbnailUrl"))
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.76f), 0.35f to Color.Transparent, 0.6f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.76f))))
    Column(Modifier.align(Alignment.TopCenter).padding(top = 100.dp).padding(horizontal = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Reveal(400) { WrappedParagraph(c.paragraph("intro")) }
        Reveal(800) { WrappedParagraph(c.paragraph("title")) }
    }
    Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp).padding(bottom = 130.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Reveal(1_200) { WrappedParagraph(c.paragraph("description")) }
        listOf("track1", "track2").mapNotNull { c.obj(it) }.forEach { t ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.45f))
                    .clickable(enabled = t.str("previewUrl") != null) { scope.play(previewOf(t)) }.padding(8.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Art(t.url("image"), Modifier.size(44.dp))
                Column(Modifier.weight(1f)) {
                    WrappedParagraph(t.paragraph("title"), maxLines = 1, align = TextAlign.Start, size = 15)
                    WrappedParagraph(t.paragraph("artist"), maxLines = 1, align = TextAlign.Start, size = 13)
                }
            }
        }
    }
}

/** A place's song in the shape of the other cards' `AudioPreview`. */
private fun previewOf(track: JsonObject): JsonObject {
    fun s(v: String?) = JsonPrimitive(v.orEmpty())
    return JsonObject(
        mapOf(
            "url" to s(track.str("previewUrl")),
            "displayInfo" to JsonObject(mapOf("title" to s(track.paragraph("title")?.plain), "subtitle" to s(track.paragraph("artist")?.plain))),
        ),
    )
}

/** The pack, then the artists' trading cards from fifth to first. Tapping one flips it. */
@Composable
private fun BoxScope.ArtistCards(c: JsonObject, scope: WrappedScope) {
    val cards = remember(c) { c.list("artistCards").sortedByDescending { it.int("rank") ?: 0 } }
    val pager = rememberPagerState { cards.size + 1 }
    LaunchedEffect(pager.settledPage) { if (pager.settledPage > 0) scope.play(cards[pager.settledPage - 1].obj("audioPreview")) }
    Column(Modifier.align(Alignment.Center), Arrangement.spacedBy(18.dp), Alignment.CenterHorizontally) {
        HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 44.dp), pageSpacing = 16.dp) { page ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (page == 0) {
                    ArtistPack(c.obj("packWrapper"), c.url("wrappedLogo"))
                } else {
                    val a = cards[page - 1]
                    val top = a.int("rank") == 1
                    WrappedParagraph((if (top) c.paragraph("revealTitle") else null) ?: a.paragraph("carouselTitle"))
                    TradingCard(a, c.url("wrappedLogo"))
                    if (top) WrappedParagraph(c.paragraph("revealBody"))
                }
            }
        }
        if (pager.currentPage == 0) {
            WrappedParagraph(c.paragraph("openPackHint"))
            WrappedParagraph(c.paragraph("openPackHintSubtitle"))
        } else {
            WrappedParagraph(c.paragraph("tapHint"))
            if (pager.currentPage < cards.size) WrappedParagraph(c.paragraph("swipeHint"))
        }
    }
}

@Composable
private fun ArtistPack(pack: JsonObject?, logo: String?) {
    val ink = wrappedColor(pack.str("textColor"), Color.Black)
    Box(Modifier.fillMaxWidth().aspectRatio(0.68f).clip(RoundedCornerShape(4.dp)).background(Color.White)) {
        AsyncImage(pack.url("backgroundImage"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        AsyncImage(pack.url("titleImage"), "Your top 5 artists", Modifier.align(Alignment.TopStart).padding(16.dp).fillMaxWidth(0.74f), contentScale = ContentScale.FillWidth, alignment = Alignment.TopStart)
        AsyncImage(logo, null, Modifier.align(Alignment.TopEnd).padding(12.dp).fillMaxHeight(0.5f).width(28.dp), contentScale = ContentScale.Fit)
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp), Arrangement.SpaceBetween) {
            Text(pack.str("subtitle").orEmpty(), color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = wrappedFont(700, 100))
            Text(pack.str("packRange").orEmpty(), color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = wrappedFont(700, 100))
        }
    }
}

@Composable
private fun Stat(stat: JsonObject?, color: Color, modifier: Modifier = Modifier) {
    if (stat == null) return
    Column(modifier) {
        Text(stat.str("label").orEmpty(), color = color.copy(alpha = 0.8f), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = wrappedFont(700, 130), maxLines = 1)
        Text(
            stat.str("value").orEmpty() + stat.str("suffix").orEmpty() + stat.str("badge")?.let { "  $it" }.orEmpty(),
            color = color, fontSize = 18.sp, fontWeight = FontWeight.Black, fontFamily = wrappedFont(900, 75), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun JsonObject?.colors(key: String): List<Color> =
    (this?.get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty().map { wrappedColor(it) }

@Composable
private fun TradingCard(a: JsonObject, logo: String?) {
    var flipped by remember(a) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (flipped) 180f else 0f, tween(500), label = "flip")
    val ink = wrappedColor(a.str("textColor"))
    val side = a.obj("sidebar")
    val stats = a.obj("artistCard")
    val band = side.colors("backgroundColors").ifEmpty { listOf(Color.Gray) }.let { if (it.size == 1) it + it else it }
    Row(
        Modifier.fillMaxWidth().aspectRatio(0.68f)
            .graphicsLayer {
                rotationY = turn
                cameraDistance = 14 * density
            }
            .clip(RoundedCornerShape(20.dp)).background(a.colors("cardBackgroundColors").firstOrNull() ?: Color(0xFF0F0F0F))
            .clickable { flipped = !flipped }
            .semantics { contentDescription = a.str("name").orEmpty() },
    ) {
        Column(
            // The back is drawn mirrored, so it reads right once the card has turned.
            Modifier.weight(1f).fillMaxHeight().graphicsLayer { if (turn > 90f) rotationY = 180f }.padding(16.dp),
            Arrangement.SpaceBetween,
        ) {
            if (turn <= 90f) {
                AsyncImage(a.url("artistImage"), null, Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape), contentScale = ContentScale.Crop)
                Text(a.str("name").orEmpty(), color = ink, fontSize = 32.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black, fontFamily = wrappedFont(900, 70), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Stat(a.obj("frontLeftStat"), ink)
                    Stat(stats.obj("globalFan"), ink)
                }
            } else {
                Text(a.str("name").orEmpty(), color = ink, fontSize = 24.sp, fontWeight = FontWeight.Black, fontFamily = wrappedFont(900, 70), maxLines = 1, overflow = TextOverflow.Ellipsis)
                listOf("firstStream", "tracksPlayed", "daysListened", "listeningPower").forEach { Stat(stats.obj(it), ink) }
                stats.obj("topSong")?.let { s ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Art(s.url("image"), Modifier.size(52.dp))
                        Column {
                            Text(s.str("label").orEmpty(), color = ink.copy(alpha = 0.8f), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = wrappedFont(700, 130))
                            Text(s.str("title").orEmpty(), color = ink, fontSize = 15.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Column(Modifier.width(34.dp).fillMaxHeight().background(Brush.verticalGradient(band)).graphicsLayer { if (turn > 90f) rotationY = 180f }.padding(vertical = 12.dp), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
            AsyncImage(logo, null, Modifier.width(22.dp).weight(1f, fill = false).heightIn(max = 170.dp), contentScale = ContentScale.Fit)
            Text(side.str("bottomLabel").orEmpty(), color = side.colors("textColors").firstOrNull() ?: Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun BoxScope.ArtistList(c: JsonObject) {
    val images = c.list("artistCards").associate { it.int("rank") to it.url("artistImage") }
    Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp), Arrangement.spacedBy(14.dp)) {
        WrappedParagraph(c.paragraph("title"), Modifier.fillMaxWidth().padding(bottom = 12.dp))
        c.list("artistList").forEachIndexed { i, a ->
            Reveal(300 + 150 * i) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    WrappedParagraph(a.paragraph("rank"))
                    Art(images[i + 1], Modifier.size(64.dp), corner = 32.dp)
                    WrappedParagraph(a.paragraph("artistName"), maxLines = 2, align = TextAlign.Start)
                }
            }
        }
    }
}

@Composable
private fun TwinAttribute(a: JsonObject?, modifier: Modifier = Modifier) {
    if (a == null) return
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.45f)).padding(12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        WrappedParagraph(a.paragraph("label"))
        WrappedParagraph(a.paragraph("value"), maxLines = 2)
    }
}

@Composable
private fun BoxScope.TwinProfile(c: JsonObject) {
    c.obj("foregroundAnimation")?.let { WrappedRive(it, Modifier.align(Alignment.TopCenter).padding(top = 110.dp).size(220.dp), fit = Fit.CONTAIN) }
    Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp).padding(bottom = 130.dp), Arrangement.spacedBy(10.dp)) {
        Reveal(900) { TwinAttribute(c.obj("primaryAttribute"), Modifier.fillMaxWidth()) }
        listOf("gridAttribute1" to "gridAttribute2", "gridAttribute3" to "gridAttribute4").forEachIndexed { i, (a, b) ->
            Reveal(1_400 + 400 * i) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TwinAttribute(c.obj(a), Modifier.weight(1f))
                    TwinAttribute(c.obj(b), Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BoxScope.Telepathy(c: JsonObject) {
    c.obj("foregroundAnimation")?.let { WrappedRive(it, Modifier.align(Alignment.TopCenter).padding(top = 90.dp).fillMaxWidth().aspectRatio(1f), fit = Fit.CONTAIN) }
    Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp).padding(bottom = 130.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Reveal(800) { WrappedParagraph(c.paragraph("telepathyTitle")) }
        Reveal(1_300) { WrappedParagraph(c.paragraph("telepathyBody"), maxLines = 8) }
    }
}

@Composable
private fun BoxScope.TimeMachine(c: JsonObject, scope: WrappedScope) {
    val years = c.list("years")
    val pager = rememberPagerState { years.size }
    val coroutines = rememberCoroutineScope()
    LaunchedEffect(pager.settledPage) { scope.play(years.getOrNull(pager.settledPage).obj("audioPreview")) }
    Column(Modifier.align(Alignment.Center), Arrangement.spacedBy(18.dp), Alignment.CenterHorizontally) {
        HorizontalPager(pager) { i ->
            val y = years[i]
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
                WrappedParagraph(y.paragraph("header"))
                WrappedParagraph(y.paragraph("yearTitle"))
                y.obj("riveEntityAnimation")?.let { WrappedRive(it, Modifier.fillMaxWidth(0.7f).aspectRatio(1f), fit = Fit.CONTAIN) }
                WrappedParagraph(y.paragraph("description"), maxLines = 6)
            }
        }
        val row = rememberLazyListState()
        LaunchedEffect(pager.currentPage) { row.animateScrollToItem((pager.currentPage - 1).coerceAtLeast(0)) }
        LazyRow(state = row, contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(years.size) { i ->
                val on = i == pager.currentPage
                val y = years[i]
                Box(
                    Modifier.clip(CircleShape).background(wrappedColor(if (on) y.str("selectedChipBackgroundColor") else c.str("unselectedChipBackgroundColor"), Color.DarkGray))
                        .clickable { coroutines.launch { pager.animateScrollToPage(i) } }.padding(horizontal = 14.dp, vertical = 8.dp),
                ) { WrappedParagraph(y.paragraph("chipLabel"), color = if (on) null else Color.White) }
            }
        }
    }
}

@Composable
private fun BoxScope.Summary(c: JsonObject) {
    val cards = c.list("cards")
    val pager = rememberPagerState { cards.size }
    Column(Modifier.align(Alignment.Center), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 40.dp), pageSpacing = 14.dp) { SummaryCard(cards[it]) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(cards.size) { i -> Box(Modifier.size(7.dp).clip(CircleShape).background(wrappedColor(c.str(if (i == pager.currentPage) "pageIndicatorActiveColor" else "pageIndicatorInactiveColor")))) }
        }
    }
}

@Composable
private fun SummarySection(s: JsonObject?, modifier: Modifier) {
    Column(modifier, Arrangement.spacedBy(2.dp)) {
        WrappedParagraph(s.paragraph("title"), maxLines = 1, align = TextAlign.Start, size = 12)
        val items = s.list("items").mapNotNull(::wrappedText)
        items.forEachIndexed { i, t ->
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (items.size > 1) WrappedParagraph(t.copy(spans = listOf(t.spans.first().copy(text = "${i + 1}"))), size = 12)
                WrappedParagraph(t, maxLines = if (items.size > 1) 1 else 2, align = TextAlign.Start, size = if (items.size > 1) 12 else 17)
            }
        }
        WrappedParagraph(s.paragraph("subtitle"), align = TextAlign.Start, size = 12)
    }
}

@Composable
private fun SummaryCard(card: JsonObject) {
    val hero = card.obj("heroImage")
    Box(Modifier.fillMaxWidth().aspectRatio(0.5625f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF1F1F1F))) {
        AsyncImage(card.url("backgroundImage"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Column(Modifier.fillMaxSize().padding(16.dp), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
            WrappedParagraph(card.paragraph("header"), maxLines = 2)
            Box(Modifier.weight(1f).padding(vertical = 10.dp).aspectRatio(1f), Alignment.Center) {
                AsyncImage(hero.url("heroContainerBackgroundImage"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                val images = hero.list("images").mapNotNull { it.str("url") }
                if (images.size <= 1) {
                    Art(images.firstOrNull(), Modifier.fillMaxSize(0.72f))
                } else {
                    Column(Modifier.fillMaxSize(0.8f), Arrangement.spacedBy(4.dp)) {
                        images.take(4).chunked(2).forEach { row -> Row(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) { row.forEach { Art(it, Modifier.weight(1f).fillMaxHeight()) } } }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                SummarySection(card.obj("topLeftSection"), Modifier.weight(1f))
                SummarySection(card.obj("topRightSection"), Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                SummarySection(card.obj("bottomLeftSection"), Modifier.weight(1f))
                SummarySection(card.obj("bottomRightSection"), Modifier.weight(1f))
            }
            Text(card.str("hashTagText").orEmpty(), color = wrappedColor(card.str("foregroundColor")), fontSize = 10.sp, fontFamily = wrappedFont(600, 120), modifier = Modifier.padding(top = 12.dp))
        }
    }
}

/**
 * A card of a format this app doesn't know (a later year's): what the engine recognized in it, its
 * lists as rows and the rest centered, over its own background or video.
 */
@Composable
private fun BoxScope.Unknown(c: JsonObject, scope: WrappedScope, hasAudio: Boolean) {
    val blocks = remember(c) { unknownBlocks(c) }
    c.obj("video")?.let { v ->
        WrappedVideo(Modifier.fillMaxSize(), v.obj("source").str("url"), v.obj("source").str("manifestId"), muted = scope.muted || hasAudio)
    }
    // Where its texts lie on the background isn't known: it is dimmed so they can be read anywhere.
    if (blocks.isNotEmpty()) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)))
    Column(
        Modifier.align(Alignment.Center).padding(horizontal = 24.dp).padding(top = 132.dp, bottom = 120.dp).verticalScroll(rememberScrollState()),
        Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally,
    ) {
        blocks.forEachIndexed { i, b ->
            Reveal(400 + 150 * i) {
                if (b.row && b.image != null) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Art(b.image, Modifier.size(64.dp))
                        Column(Modifier.weight(1f)) {
                            b.texts.take(4).forEach { WrappedParagraph(it, maxLines = 2, align = TextAlign.Start, size = it.size.coerceAtMost(18), glows = false) }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(if (b.row) 2.dp else 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        b.image?.let { Art(it, Modifier.fillMaxWidth(0.7f).aspectRatio(1f)) }
                        b.texts.take(8).forEach { WrappedParagraph(it, align = TextAlign.Center, size = if (b.row) it.size.coerceAtMost(22) else null) }
                    }
                }
            }
        }
    }
}

/** A card this app has no layout for: its texts, in order. */
@Composable
private fun BoxScope.Generic(c: JsonObject) {
    val texts = remember(c) { allParagraphs(c).distinctBy { it.plain }.take(12) }
    Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp, vertical = 100.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        texts.forEach { WrappedParagraph(it) }
    }
}
