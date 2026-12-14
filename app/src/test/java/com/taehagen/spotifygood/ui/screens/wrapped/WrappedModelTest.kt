package com.taehagen.spotifygood.ui.screens.wrapped

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedModelTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun `numbers are filled into a paragraph in their own style`() {
        val text = wrappedText(
            json(
                """{"type":"Paragraph","multi":{"alignment":2,"maxLines":3,"text":{"text":"Top $1 of listeners, ahead of $2.","textColor":"#CDED74","storyCardFontStyle":7},
                "textValues":[{"text":"15%","textColor":"#FFFFFF","storyCardFontStyle":8},{"text":"856 million"}]}}""",
            ),
        )!!
        assertEquals("Top 15% of listeners, ahead of 856 million.", text.plain)
        assertEquals(listOf(false, true, false, true, false), text.spans.map { it.value })
        assertEquals("#FFFFFF", text.spans[1].color)
        assertEquals("#CDED74", text.spans[3].color) // a value without a colour takes the sentence's
        assertEquals(3, text.maxLines)
    }

    @Test
    fun `a placeholder without a value stays as written`() {
        assertEquals("Costs $1", wrappedText(json("""{"single":{"text":{"text":"Costs $1"}}}"""))!!.plain)
        assertNull(wrappedText(json("""{"type":"Paragraph"}""")))
    }

    @Test
    fun `a card is its template, contents and background`() {
        val classic = wrappedCard(
            json(
                """{"id":"top-genre-1","audioPreview":{"url":"u"},"storyCard":{"id":"top-genre-1","accessibilityTitle":"Genres","shareConfiguration":{},
                "classicContent":{"type":"ClassicContent","backgroundAnimation":{"url":"bg"},"titleSubtitle":{"type":"TitleSubtitle"}}}}""",
            ),
        )!!
        assertEquals("titleSubtitle", classic.template)
        assertEquals("bg", classic.background.str("url"))
        assertEquals("u", classic.audio.str("url"))
        assertTrue(classic.shareable)
        // Next year's message has another number in its name.
        val bespoke = wrappedCard(json("""{"storyCard":{"id":"x","bespokeContent2027":{"type":"B","newCard":{"background":{"url":"bg2"}}}}}"""))!!
        assertEquals("newCard", bespoke.template)
        assertEquals("bg2", bespoke.background.str("url"))
        // Wrapped Party is played inside Spotify.
        assertNull(wrappedCard(json("""{"storyCard":{"id":"wrapped-party-1","classicContent":{"title":{}}}}""")))
    }

    @Test
    fun `an unknown card shows its texts and lists without the clutter`() {
        fun text(t: String) = """{"type":"Paragraph","multi":{"text":{"text":"$t"}}}"""
        fun block(row: Boolean, image: String?, vararg t: String) =
            """{"row":$row,"image":${image?.let { """{"url":"$it"}""" }},"texts":[${t.joinToString { text(it) }}]}"""
        val card = wrappedCard(
            json(
                """{"storyCard":{"id":"n","bespokeContent2031":{"backgroundAnimation":{"url":"bg"},"unknown":{"type":"Unknown","blocks":[
                ${block(false, null, "Your list", "Share this story", "arrow-left", "Tap to flip")},
                ${block(true, "i1", "1", "One", "One")},${block(true, "detail")},${block(true, null, "00", "50")},${block(true, "i1", "1", "One")}]}}}}""",
            ),
        )!!
        assertEquals("unknown", card.template)
        assertEquals("bg", card.background.str("url"))
        val blocks = unknownBlocks(card.content)
        assertEquals(listOf(listOf("Your list"), listOf("1", "One")), blocks.map { b -> b.texts.map { it.plain } })
        assertEquals(listOf(null, "i1"), blocks.map { it.image })
    }

    @Test
    fun `a card's files are its animation and pictures`() {
        val animation = json("""{"url":"a.riv","onInitInputs":[{"path":"grain","value":{"imageUrl":"g.webp"}},{"path":"n","value":{"numberValue":2}}]}""")
        assertEquals(listOf("a.riv", "g.webp"), assetsOf(animation))
        assertEquals(emptyList<String>(), assetsOf(null))
    }
}
