package com.taehagen.spotifygood.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Surface
import androidx.annotation.DrawableRes
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.SessionCommand
import com.taehagen.spotifygood.R
import com.taehagen.spotifygood.playback.PlaybackSessionCommands
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Now Playing drawn by us on the car app's surface: Back, the white logo and the "playing from"
 * title, the song, a wavy progress bar and the controls. Android Auto draws its wavy bar only on its
 * own screens; a template's bar is always straight. Android Auto still owns the surface: taps come
 * back as points ([onClick]). Main thread only (it reads the media controller).
 */
internal class NowPlayingCanvas(
    private val context: CarContext,
    private val library: CarLibrary,
    private val onBack: () -> Unit,
    private val onQueue: () -> Unit,
    /** The first frame is up: the screen can stop waiting for a surface. */
    private val onShown: () -> Unit,
) : SurfaceCallback {
    private val handler = Handler(Looper.getMainLooper())
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var dp = 1f
    private var inset = Rect()
    private var shown = false

    /** Whether Now Playing is the screen on top: nothing is drawn under another one. */
    var active = false
        set(value) {
            field = value
            handler.removeCallbacks(frame)
            if (value) handler.post(frame)
        }

    private class Target(val area: RectF, val run: (x: Float) -> Unit)

    private val targets = mutableListOf<Target>()
    private val icons = mutableMapOf<Int, Drawable>()

    /** 0 (paused: flat) … 1 (playing: full waves), eased. */
    private var wave = 0f
    private var phase = 0f
    private var lastFrame = 0L

    private var tinted: Bitmap? = null
    private var accent = Color.WHITE
    private var backdrop: Bitmap? = null

    private val frame = object : Runnable {
        override fun run() {
            if (!active) return
            val moving = draw()
            handler.postDelayed(this, if (moving) FRAME_MS else IDLE_MS)
        }
    }

    /** Asks the host for the surface; false where the app may not have one. */
    fun attach(): Boolean = runCatching { context.getCarService(AppManager::class.java).setSurfaceCallback(this) }
        .onFailure {
            Log.w(TAG, "No surface", it)
            com.taehagen.spotifygood.diagnostics.DiagnosticLogs.record(com.taehagen.spotifygood.diagnostics.DiagnosticLogs.Level.WARN, "car", "surface_refused", it.javaClass.simpleName)
        }.isSuccess

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        if (surface == null) com.taehagen.spotifygood.diagnostics.DiagnosticLogs.record(com.taehagen.spotifygood.diagnostics.DiagnosticLogs.Level.INFO, "car", "surface_ready", "${surfaceContainer.width}x${surfaceContainer.height}")
        surface = surfaceContainer.surface
        width = surfaceContainer.width
        height = surfaceContainer.height
        dp = max(0.75f, surfaceContainer.dpi / 160f)
        redraw()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        surface = null
        shown = false
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        inset = Rect(stableArea)
        redraw()
    }

    override fun onClick(x: Float, y: Float) {
        targets.lastOrNull { it.area.contains(x, y) }?.run?.invoke(x)
        redraw()
    }

    private fun redraw() {
        handler.removeCallbacks(frame)
        if (active) handler.post(frame)
    }

    private fun paint(color: Int, build: Paint.() -> Unit = {}) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; build() }

    private fun icon(canvas: Canvas, @DrawableRes res: Int, cx: Float, cy: Float, size: Float, color: Int) {
        val d = icons.getOrPut(res) { ContextCompat.getDrawable(context, res)!!.mutate() }
        val r = (size / 2).toInt()
        d.setBounds(cx.toInt() - r, cy.toInt() - r, cx.toInt() + r, cy.toInt() + r)
        d.setTint(color)
        d.draw(canvas)
    }

    /** The cover's own color, light enough for text and controls on a dark background, and its blur. */
    private fun tint(cover: Bitmap?) {
        if (cover === tinted && (cover != null || backdrop == null)) return
        tinted = cover
        if (cover == null) {
            accent = Color.WHITE
            backdrop = null
            return
        }
        val small = Bitmap.createScaledBitmap(cover, 16, 16, true)
        var best = Color.GRAY
        var bestScore = -1f
        val hsl = FloatArray(3)
        for (x in 0 until 16) for (y in 0 until 16) {
            ColorUtils.colorToHSL(small.getPixel(x, y), hsl)
            val score = hsl[1] * (1f - kotlin.math.abs(hsl[2] - 0.5f) * 1.6f)
            if (score > bestScore) {
                bestScore = score
                best = small.getPixel(x, y)
            }
        }
        ColorUtils.colorToHSL(best, hsl)
        hsl[1] = min(hsl[1], 0.9f) * if (bestScore < 0.12f) 0.2f else 1f
        hsl[2] = 0.82f
        accent = ColorUtils.HSLToColor(hsl)
        // Blown up from a few pixels: a blur without a blur pass.
        backdrop = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(cover, 5, 5, true), 80, 80, true)
    }

    /** Draws one frame; true while something moves. */
    private fun draw(): Boolean {
        val s = surface?.takeIf { it.isValid } ?: return false
        val canvas = runCatching { s.lockHardwareCanvas() }.getOrNull() ?: return false
        return try {
            render(canvas)
        } finally {
            runCatching { s.unlockCanvasAndPost(canvas) }
            if (!shown) {
                shown = true
                onShown()
            }
        }
    }

    private fun render(canvas: Canvas): Boolean {
        val player = library.browser
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastFrame).coerceIn(0, 100)
        lastFrame = now
        val playing = player?.isPlaying == true
        wave = if (playing) min(1f, wave + dt / 350f) else max(0f, wave - dt / 250f)
        phase = (phase + dt / 1000f * 2f * PI.toFloat() * 0.6f) % (2f * PI.toFloat())
        targets.clear()
        val cover = library.cover
        tint(cover)

        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(0xFF24262A.toInt())
        backdrop?.let {
            canvas.drawBitmap(it, null, RectF(0f, -(w - h) / 2, w, h + (w - h) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.drawColor(0xB3181A1D.toInt())
        }

        val left = max(inset.left.toFloat().takeIf { it < w / 3 } ?: 0f, 0f) + 32 * dp
        val right = w - 32 * dp
        val meta = player?.mediaMetadata

        // Header: Back, the logo, what's playing from.
        val headY = 48 * dp
        icon(canvas, R.drawable.pb_ic_auto_back, left + 8 * dp, headY, 28 * dp, Color.WHITE)
        targets += Target(RectF(0f, 0f, left + 44 * dp, headY * 2)) { onBack() }
        icon(canvas, R.drawable.pb_ic_auto_logo, left + 72 * dp, headY, 44 * dp, Color.WHITE)
        val head = TextPaint(paint(Color.WHITE) { textSize = 30 * dp })
        val title = library.playingFrom ?: context.getString(R.string.app_name)
        canvas.drawText(
            TextUtils.ellipsize(title, head, right - 88 * dp - (left + 108 * dp), TextUtils.TruncateAt.END).toString(),
            left + 108 * dp, headY + 10 * dp, head,
        )
        // The template needs a button, so Queue is also there, hiding after a while without touches
        // (and without telling us). Ours sits exactly under it, a little smaller: one button either way.
        canvas.drawCircle(w - 44 * dp, 44 * dp, 30 * dp, paint(0xFF24262A.toInt()))
        icon(canvas, R.drawable.pb_ic_auto_queue, w - 44 * dp, 44 * dp, 30 * dp, Color.WHITE)
        targets += Target(RectF(w - 84 * dp, 0f, w, headY * 2)) { onQueue() }

        // The cover, as large as fits beside the song.
        val rowY = h - 48 * dp
        val size = min(rowY - 44 * dp - 100 * dp, w * 0.34f).coerceAtLeast(80 * dp)
        // Right-aligned with the Queue button above it (Auto places that one: its circle ends 14 dp
        // from the edge, see the button drawn under it).
        val artRight = w - 14 * dp
        val art = RectF(artRight - size, rowY - 44 * dp - size, artRight, rowY - 44 * dp)
        if (cover != null) {
            val clip = Path().apply { addRoundRect(art, 14 * dp, 14 * dp, Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawBitmap(cover, null, art, Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.restore()
        }

        // The song and the bar.
        val textRight = art.left - 28 * dp
        val barY = art.bottom - 14 * dp
        val name = TextPaint(paint(Color.WHITE) { textSize = 31 * dp; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        val by = TextPaint(paint(0xFFC9CCD1.toInt()) { textSize = 24 * dp })
        fun line(text: CharSequence?, p: TextPaint, y: Float) {
            if (!text.isNullOrBlank()) canvas.drawText(TextUtils.ellipsize(text, p, textRight - left, TextUtils.TruncateAt.END).toString(), left, y, p)
        }
        line(meta?.title ?: "Nothing is playing", name, barY - 66 * dp)
        line(meta?.artist ?: meta?.subtitle, by, barY - 30 * dp)

        val duration = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val position = (player?.currentPosition ?: 0L).coerceIn(0L, max(duration, 0L))
        val time = TextPaint(paint(0xFFDADCE0.toInt()) { textSize = 22 * dp; fontFeatureSettings = "tnum" })
        val label = "${clock(position)} / ${clock(duration)}"
        val barRight = textRight - time.measureText(label) - 14 * dp
        canvas.drawText(label, barRight + 14 * dp, barY + 8 * dp, time)
        bar(canvas, left, barRight, barY, if (duration > 0) position.toFloat() / duration else 0f)
        if (duration > 0 && player?.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) == true) {
            targets += Target(RectF(left - 12 * dp, barY - 24 * dp, barRight + 12 * dp, barY + 22 * dp)) { x ->
                player.seekTo(((x - left) / (barRight - left)).coerceIn(0f, 1f).times(duration).toLong())
            }
        }

        // Controls.
        val pill = RectF(left, rowY - 32 * dp, left + 124 * dp, rowY + 32 * dp)
        canvas.drawRoundRect(pill, 32 * dp, 32 * dp, paint(accent))
        val wants = player?.playWhenReady == true && player.playbackState != Player.STATE_ENDED
        icon(canvas, if (wants) R.drawable.pb_ic_pause else R.drawable.pb_ic_play, pill.centerX(), rowY, 36 * dp, 0xFF16181B.toInt())
        targets += Target(pill) { player?.run { if (wants) pause() else { prepare(); play() } } }
        fun button(@DrawableRes res: Int, x: Float, on: Boolean, run: () -> Unit) {
            icon(canvas, res, x, rowY, 34 * dp, if (on) Color.WHITE else 0x80FFFFFF.toInt())
            targets += Target(RectF(x - 38 * dp, rowY - 40 * dp, x + 38 * dp, rowY + 40 * dp)) { run() }
        }
        button(R.drawable.pb_ic_auto_previous, pill.right + 48 * dp, true) { player?.seekToPrevious() }
        button(R.drawable.pb_ic_auto_next, pill.right + 128 * dp, true) { player?.seekToNext() }
        val liked = player?.mediaButtonPreferences?.any { it.sessionCommand?.customAction == PlaybackSessionCommands.ACTION_UNLIKE } == true
        fun command(action: String) {
            player?.sendCustomCommand(SessionCommand(action, android.os.Bundle.EMPTY), android.os.Bundle.EMPTY)
        }
        button(if (liked) R.drawable.pb_ic_auto_liked else R.drawable.pb_ic_auto_like, right - 192 * dp, true) {
            command(if (liked) PlaybackSessionCommands.ACTION_UNLIKE else PlaybackSessionCommands.ACTION_LIKE)
        }
        button(R.drawable.pb_ic_auto_shuffle, right - 112 * dp, player?.shuffleModeEnabled == true) { command(PlaybackSessionCommands.ACTION_CYCLE_SHUFFLE) }
        val repeat = player?.repeatMode ?: Player.REPEAT_MODE_OFF
        button(if (repeat == Player.REPEAT_MODE_ONE) R.drawable.pb_ic_auto_repeat_one else R.drawable.pb_ic_auto_repeat, right - 32 * dp, repeat != Player.REPEAT_MODE_OFF) {
            player?.repeatMode = when (repeat) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
        return playing || wave > 0f
    }

    /** The progress bar: waves up to the position (flat while paused), a handle, a straight rest. */
    private fun bar(canvas: Canvas, from: Float, to: Float, y: Float, progress: Float) {
        val at = from + (to - from) * progress.coerceIn(0f, 1f)
        val stroke = paint(accent) { style = Paint.Style.STROKE; strokeWidth = 5 * dp; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        val end = at - 8 * dp
        if (end > from) {
            val path = Path().apply { moveTo(from, y + height(0f, end - from)) }
            var x = 2 * dp
            while (x < end - from) {
                path.lineTo(from + x, y + height(x, end - from))
                x += 2 * dp
            }
            canvas.drawPath(path, stroke)
        }
        canvas.drawRoundRect(RectF(at - 2.5f * dp, y - 12 * dp, at + 2.5f * dp, y + 12 * dp), 3 * dp, 3 * dp, paint(accent))
        if (at + 8 * dp < to) canvas.drawLine(at + 8 * dp, y, to, y, paint(0x40FFFFFF) { style = Paint.Style.STROKE; strokeWidth = 5 * dp; strokeCap = Paint.Cap.ROUND })
    }

    /** The wave [x] along a bar [length] long: full height inside, easing to nothing at both ends. */
    private fun height(x: Float, length: Float): Float {
        val ends = min(1f, min(x, length - x) / (16 * dp)).coerceAtLeast(0f)
        return sin(x / (34 * dp) * 2f * PI.toFloat() - phase) * 4.5f * dp * wave * ends
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private companion object {
        const val TAG = "NowPlayingCanvas"
        const val FRAME_MS = 33L
        const val IDLE_MS = 500L
    }
}
