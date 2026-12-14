package com.taehagen.spotifygood.ui.screens.wrapped

import com.taehagen.spotifygood.model.MediaRef
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull

// Spotify Wrapped's data (JVM-testable): the Home feed, and the story cards as the engine decodes
// them (JSON with the client's own field names; see the engine's `wrapped.rs`).

/** Home's Wrapped chip; [eligible] is false out of season or for an account without a Wrapped. */
@Serializable
data class WrappedHome(val eligible: Boolean = false, val year: String? = null, val sections: List<WrappedSection> = emptyList())

@Serializable
data class WrappedSection(val id: String = "", val kind: String = "", val title: String = "", val items: List<WrappedTile> = emptyList())

/** One tile by [kind]: "stories", "media" ([media]), "video" ([title], [image], [manifestId]), "section" ([section]). */
@Serializable
data class WrappedTile(
    val kind: String = "",
    val media: MediaRef? = null,
    val title: String = "",
    val image: String = "",
    val manifestId: String = "",
    val section: String = "",
)

@Serializable
data class WrappedStories(val cards: List<JsonObject> = emptyList())

internal fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject
internal fun JsonObject?.str(key: String): String? = (this?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
internal fun JsonObject?.int(key: String): Int? = (this?.get(key) as? JsonPrimitive)?.intOrNull
internal fun JsonObject?.float(key: String): Float? = (this?.get(key) as? JsonPrimitive)?.floatOrNull
internal fun JsonObject?.bool(key: String): Boolean? = (this?.get(key) as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject?.list(key: String): List<JsonObject> = (this?.get(key) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
internal val JsonObject?.type: String? get() = str("type")

/** An `Image`'s or other message's URL. */
internal fun JsonObject?.url(key: String): String? = obj(key).str("url")

/** A stretch of a paragraph; [value] ones are the numbers and names Wrapped emphasizes. */
internal data class WrappedSpan(val text: String, val color: String?, val weight: Int?, val width: Int?, val value: Boolean)

/** A `Paragraph` ready to draw. [size] in sp when the server sets it, else from its style. */
internal data class WrappedText(val spans: List<WrappedSpan>, val size: Int, val alignment: Int, val maxLines: Int, val background: String?, val glow: String? = null) {
    val plain: String get() = spans.joinToString("") { it.text }
}

private val PLACEHOLDER = Regex("""\$(\d+)""")

/** Sizes of the client's story card font styles (1 = largest display … 9 = caption). */
private fun sizeOf(style: Int?): Int = when (style) {
    1 -> 40
    2 -> 34
    3 -> 28
    4 -> 24
    5 -> 20
    6 -> 18
    7, 8 -> 16
    9, 10 -> 14
    11 -> 11
    else -> 16
}

/** Reads a `Paragraph`: one of its variants holds `text` (with `$1` … filled from `textValues`). */
internal fun JsonObject?.paragraph(key: String): WrappedText? = obj(key)?.let(::wrappedText)

internal fun wrappedText(paragraph: JsonObject): WrappedText? {
    val body = paragraph.takeIf { it["text"] is JsonObject }
        ?: paragraph.values.filterIsInstance<JsonObject>().firstOrNull { it["text"] is JsonObject } ?: return null
    val base = body.obj("text") ?: return null
    val template = base.str("text") ?: return null
    val values = body.list("textValues")
    fun span(text: String, style: JsonObject, value: Boolean) = WrappedSpan(
        text, style.str("textColor") ?: base.str("textColor"),
        style.obj("fontVariation").int("weight") ?: if (value && style.int("storyCardFontStyle") == 8) 700 else null,
        style.obj("fontVariation").int("width"), value,
    )
    val spans = mutableListOf<WrappedSpan>()
    var from = 0
    PLACEHOLDER.findAll(template).forEach { m ->
        val value = values.getOrNull(m.groupValues[1].toInt() - 1) ?: return@forEach
        if (m.range.first > from) spans += span(template.substring(from, m.range.first), base, false)
        spans += span(value.str("text").orEmpty(), value, true)
        from = m.range.last + 1
    }
    if (from < template.length) spans += span(template.substring(from), base, false)
    return WrappedText(
        spans,
        size = base.int("fontSize")?.takeIf { it > 0 } ?: sizeOf(base.int("storyCardFontStyle")),
        alignment = body.int("alignment") ?: 2,
        maxLines = body.int("maxLines")?.takeIf { it > 0 } ?: 6,
        background = body.obj("box").str("backgroundColor"),
        glow = body.obj("glowBox").str("fillColor"),
    )
}

/** A card as drawn: its template's name and contents, whatever year's message holds it. */
internal data class WrappedCard(
    val id: String,
    val template: String,
    val content: JsonObject,
    val background: JsonObject?,
    val backgroundColor: String?,
    val title: String,
    val audio: JsonObject?,
    val shareable: Boolean,
)

/** Wrapped Party plays inside Spotify only. */
private val UNSUPPORTED = Regex("^wrapped-party")

internal fun wrappedCard(layout: JsonObject): WrappedCard? {
    val story = layout.obj("storyCard") ?: return null
    val id = story.str("id") ?: layout.str("id") ?: return null
    if (UNSUPPORTED.containsMatchIn(id)) return null
    val holder = story.entries.firstOrNull { (k, v) -> v is JsonObject && (k == "classicContent" || k.startsWith("bespokeContent")) }?.value as? JsonObject ?: return null
    val (template, content) = holder.entries
        .firstOrNull { (k, v) -> v is JsonObject && k != "backgroundAnimation" && k != "audioOverride" }
        ?.let { it.key to it.value as JsonObject } ?: return null
    return WrappedCard(
        id = id,
        template = template,
        content = content,
        background = holder.obj("backgroundAnimation") ?: BACKGROUNDS.firstNotNullOfOrNull { content.obj(it) },
        backgroundColor = story.str("backgroundColor"),
        title = story.str("accessibilityTitle") ?: "Your Wrapped",
        audio = layout.obj("audioPreview") ?: holder.obj("audioOverride"),
        shareable = story["shareConfiguration"] is JsonObject,
    )
}

/** The names the cards give their background animation. */
private val BACKGROUNDS = listOf("riveBackgroundAnimation", "backgroundAnimation", "riveBackground", "background", "gridAnimation")

/** Every paragraph under [e], in the message's order: what an unknown card shows. */
internal fun allParagraphs(e: JsonElement): List<WrappedText> = when (e) {
    is JsonObject -> if (e.type == "Paragraph") listOfNotNull(wrappedText(e)) else e.values.flatMap(::allParagraphs)
    is JsonArray -> e.flatMap(::allParagraphs)
    else -> emptyList()
}

/** A piece of a card the engine doesn't know: the texts and picture found together; [row]: one of a list. */
internal data class WrappedBlock(val texts: List<WrappedText>, val image: String?, val row: Boolean)

/** Names of icons, words of the app's own buttons, and hints for gestures only Spotify's card has. */
private val ICON_NAME = Regex("[a-z]+(-[a-z]+)+")
private val HINT = Regex("(tap|swipe) .*", RegexOption.IGNORE_CASE)
private val BUTTONS = setOf("share", "share this story", "retry", "keep going")
private const val MAX_UNKNOWN_BLOCKS = 16

/** The blocks of an unknown card worth drawing (see the engine's `guess_contents`). */
internal fun unknownBlocks(content: JsonObject): List<WrappedBlock> {
    val seen = mutableSetOf<Pair<List<String>, String?>>()
    val blocks = content.list("blocks").map { b ->
        val texts = b.list("texts").mapNotNull(::wrappedText)
            .filter { t -> t.plain.any(Char::isLetterOrDigit) && !ICON_NAME.matches(t.plain) && !HINT.matches(t.plain) && t.plain.lowercase() !in BUTTONS }
            .distinctBy { it.plain }
        WrappedBlock(texts, b.url("image"), b.bool("row") == true)
    }.filter { it.texts.isNotEmpty() || it.image != null }
    val listed = blocks.any { it.row && it.texts.isNotEmpty() }
    // In a list, a picture on its own is a detail of a row, and a few characters (a clock's digits) say nothing.
    return blocks.filter { b -> !b.row || !listed || (b.texts.isNotEmpty() && (b.image != null || b.texts.any { it.plain.length > 2 })) }
        .filter { b -> seen.add(b.texts.map { it.plain } to b.image) }
        .take(MAX_UNKNOWN_BLOCKS)
}

/** Files a card needs before it looks right: its animation and that animation's images. */
internal fun assetsOf(animation: JsonObject?): List<String> =
    listOfNotNull(animation.str("url")) + animation.list("onInitInputs").mapNotNull { it.obj("value").str("imageUrl") }
