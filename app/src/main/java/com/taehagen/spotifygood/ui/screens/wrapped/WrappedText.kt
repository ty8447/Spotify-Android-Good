package com.taehagen.spotifygood.ui.screens.wrapped

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.concurrent.ConcurrentHashMap

/** `#RRGGBB` or `#AARRGGBB`. */
internal fun wrappedColor(hex: String?, fallback: Color = Color.White): Color {
    val h = hex?.removePrefix("#") ?: return fallback
    val v = h.toLongOrNull(16) ?: return fallback
    return when (h.length) {
        6 -> Color(0xFF000000 or v)
        8 -> Color(v)
        else -> fallback
    }
}

private val families = ConcurrentHashMap<Pair<Int, Int>, FontFamily>()

/**
 * Wrapped's wide display type: Android's own Roboto Flex at the weight and width the card asks for
 * (a phone without it shows its default font).
 */
internal fun wrappedFont(weight: Int, width: Int): FontFamily = families.getOrPut(weight to width) {
    FontFamily(
        Font(
            DeviceFontFamilyName("roboto-flex"),
            weight = FontWeight(weight.coerceIn(1, 1000)),
            variationSettings = FontVariation.Settings(FontVariation.weight(weight.coerceIn(1, 1000)), FontVariation.width(width.coerceIn(25, 151).toFloat())),
        ),
    )
}

private fun DrawScope.glowBehind(words: Rect, color: Color) {
    val box = words
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color.copy(alpha = 0.8f).toArgb()
        maskFilter = android.graphics.BlurMaskFilter(6.dp.toPx(), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    drawContext.canvas.nativeCanvas.drawRoundRect(box.left, box.top, box.right, box.bottom, 12.dp.toPx(), 12.dp.toPx(), paint)
}

/** Draws a card's paragraph in its own colours, weights and widths. [scale] resizes it. */
@Composable
internal fun WrappedParagraph(text: WrappedText?, modifier: Modifier = Modifier, maxLines: Int = text?.maxLines ?: 1, align: TextAlign? = null, color: Color? = null, size: Int? = null, glows: Boolean = true) {
    if (text == null) return
    val styled = remember(text, color) {
        buildAnnotatedString {
            text.spans.forEach { s ->
                val weight = s.weight ?: if (s.value) 700 else 400
                withStyle(SpanStyle(color = color ?: wrappedColor(s.color), fontFamily = wrappedFont(weight, s.width ?: 100), fontWeight = FontWeight(weight))) { append(s.text) }
            }
        }
    }
    val sp = size ?: text.size
    // The client's "glow box": a soft dark patch under the words, for the bright backgrounds.
    var words by remember { mutableStateOf<Rect?>(null) }
    val glow = text.glow?.takeIf { glows }?.let { wrappedColor(it) }
    Text(
        styled,
        fontSize = sp.sp,
        lineHeight = (sp * 1.15f).sp,
        textAlign = align ?: when (text.alignment) {
            1 -> TextAlign.Start
            3 -> TextAlign.End
            else -> TextAlign.Center
        },
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { l ->
            if (glow != null && l.lineCount > 0) {
                words = Rect((0 until l.lineCount).minOf { l.getLineLeft(it) }, 0f, (0 until l.lineCount).maxOf { l.getLineRight(it) }, l.size.height.toFloat())
            }
        },
        modifier = text.background?.let { modifier.background(wrappedColor(it), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp) }
            ?: if (glow == null) modifier else modifier.drawBehind { words?.let { glowBehind(it, glow) } },
    )
}
