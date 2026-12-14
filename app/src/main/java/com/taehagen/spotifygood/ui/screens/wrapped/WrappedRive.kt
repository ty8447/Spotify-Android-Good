package com.taehagen.spotifygood.ui.screens.wrapped

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import app.rive.runtime.kotlin.RiveAnimationView
import app.rive.runtime.kotlin.core.Alignment
import app.rive.runtime.kotlin.core.File as RiveFile
import app.rive.runtime.kotlin.core.Fit
import app.rive.runtime.kotlin.core.RiveRenderImage
import app.rive.runtime.kotlin.core.ViewModelInstance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "Wrapped"

/** The sound status picture at the size the official app shows it. */
private const val ICON_SCALE = 88f

/** Wrapped's animation files and pictures, kept in the cache folder (their names carry a hash). */
internal object WrappedAssets {
    suspend fun bytes(context: Context, url: String): ByteArray? = withContext(Dispatchers.IO) {
        val file = File(File(context.cacheDir, "wrapped").apply { mkdirs() }, "%08x-%s".format(url.hashCode(), url.substringAfterLast('/').substringBefore('?').takeLast(80)))
        if (file.length() > 0) return@withContext runCatching { file.readBytes() }.getOrNull()
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            val data = try {
                if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
            } finally {
                c.disconnect()
            }
            data?.also {
                // Through a temporary file: a half-written one must not pass for the asset.
                val part = File.createTempFile("part", null, file.parentFile)
                part.writeBytes(it)
                if (!part.renameTo(file)) part.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "asset failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Downloads what [animation] needs, so its card starts at once. */
    suspend fun prefetch(context: Context, animation: JsonObject?) = coroutineScope {
        assetsOf(animation).distinct().map { async { bytes(context, it) } }.awaitAll()
        Unit
    }
}

private class RiveInputs(val file: ByteArray, val stateMachine: String?, val images: Map<String, Bitmap>)

/** The Rive runtime loads native code: asked once, and cards go without animations when it can't. */
private object RiveRuntime {
    private var ready: Boolean? = null

    @Synchronized
    fun init(context: Context): Boolean = ready ?: runCatching {
        app.rive.runtime.kotlin.core.Rive.init(context.applicationContext)
        true
    }.onFailure { Log.w(TAG, "Rive unavailable", it) }.getOrDefault(false).also { ready = it }
}

/**
 * One of Wrapped's own Rive animations, with the pictures, texts and values its card sets. [beats]
 * (true = first of a bar) pulse the ones that move to the music. Draws nothing until loaded.
 */
@Composable
internal fun WrappedRive(animation: JsonObject, modifier: Modifier = Modifier, fit: Fit = Fit.COVER, beats: Flow<Boolean>? = null, bpm: Float = 0f) {
    val context = LocalContext.current
    val url = animation.str("url") ?: return
    var inputs by remember(animation) { mutableStateOf<RiveInputs?>(null) }
    LaunchedEffect(animation) {
        if (!RiveRuntime.init(context)) return@LaunchedEffect
        val bytes = WrappedAssets.bytes(context, url) ?: return@LaunchedEffect
        val images = coroutineScope {
            animation.list("onInitInputs").mapNotNull { i -> i.obj("value").str("imageUrl")?.let { (i.str("path") ?: return@let null) to it } }
                .map { (path, image) ->
                    async(Dispatchers.IO) { WrappedAssets.bytes(context, image)?.let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) }?.let { path to it } }
                }.awaitAll().filterNotNull().toMap()
        }
        val machine = withContext(Dispatchers.Default) {
            runCatching { RiveFile(bytes).let { f -> f.firstArtboard.stateMachineNames.firstOrNull().also { f.release() } } }
                .onFailure { Log.w(TAG, "bad animation", it) }
        }
        if (machine.isSuccess) inputs = RiveInputs(bytes, machine.getOrNull(), images)
    }
    val ready = inputs ?: return
    var model by remember(ready) { mutableStateOf<ViewModelInstance?>(null) }
    AndroidView(
        factory = { c ->
            RiveAnimationView(c, null).apply {
                runCatching {
                    setRiveBytes(ready.file, stateMachineName = ready.stateMachine, autoplay = true, autoBind = true, fit = fit, alignment = Alignment.CENTER)
                    controller.stateMachines.firstOrNull()?.viewModelInstance?.let { vm ->
                        apply(vm, animation, ready.images, bpm)
                        model = vm
                    }
                }.onFailure { Log.w(TAG, "animation failed", it) }
            }
        },
        modifier = modifier,
    )
    if (beats != null) {
        LaunchedEffect(model, beats) {
            val vm = model ?: return@LaunchedEffect
            val pulse = runCatching { vm.getTriggerProperty("beatPulse") }.getOrNull()
            val down = runCatching { vm.getTriggerProperty("downbeat") }.getOrNull()
            if (pulse == null && down == null) return@LaunchedEffect
            beats.collect { first ->
                runCatching {
                    pulse?.trigger()
                    if (first) down?.trigger()
                }
            }
        }
    }
}

/** Sets a card's inputs; one the file doesn't have is skipped. */
private fun apply(vm: ViewModelInstance, animation: JsonObject, images: Map<String, Bitmap>, bpm: Float) {
    if (bpm > 0) runCatching { vm.getNumberProperty("beatsPerMinute").value = bpm }
    // The client sizes this picture itself; the file leaves it at zero, which hides it.
    runCatching { vm.getNumberProperty("iconScale").let { if (it.value == 0f) it.value = ICON_SCALE } }
    animation.list("onInitInputs").forEach { input ->
        val path = input.str("path") ?: return@forEach
        val v = input.obj("value")
        runCatching {
            when {
                v == null -> Unit
                "imageUrl" in v -> images[path]?.let { vm.getImageProperty(path).set(RiveRenderImage.fromBitmap(it)) }
                "boolValue" in v -> vm.getBooleanProperty(path).value = v.bool("boolValue") == true
                "numberValue" in v -> vm.getNumberProperty(path).value = v.float("numberValue") ?: 0f
                "colorValue" in v -> vm.getColorProperty(path).value = wrappedColor(v.str("colorValue")).toArgb()
                "enumValue" in v -> vm.getEnumProperty(path).value = v.str("enumValue").orEmpty()
                "stringValue" in v -> vm.getStringProperty(path).value = v.str("stringValue").orEmpty()
            }
        }.onFailure { Log.d(TAG, "input $path: ${it.message}") }
    }
}
