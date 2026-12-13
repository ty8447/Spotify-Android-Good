package com.taehagen.spotifygood.auto

import com.taehagen.spotifygood.diagnostics.DiagnosticLogs
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.media.model.MediaPlaybackTemplate
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.Timeline
import com.taehagen.spotifygood.R
import com.taehagen.spotifygood.playback.PlaybackService

/**
 * The app in Android Auto, as a Car App Library media app like Spotify's: Android Auto's own Now
 * Playing shows no "playing from" title, this one has it in its header. Android Auto uses an app's
 * own Now Playing only when the whole app is a templated one, so browsing is drawn here too
 * ([carHomeScreen]), from [PlaybackService]'s media tree. The playback controls stay Android
 * Auto's, drawn from our media session ([CarLibrary.sendToken]).
 */
class NowPlayingCarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()
        }

    override fun onCreateSession(): Session = object : Session() {
        private val library by lazy { CarLibrary(carContext, this) }

        override fun onCreateScreen(intent: Intent): Screen {
            val host = carContext.hostInfo
            com.taehagen.spotifygood.diagnostics.DiagnosticLogs.record(com.taehagen.spotifygood.diagnostics.DiagnosticLogs.Level.INFO, "car", "session_start",
                "api=${carContext.carAppApiLevel}, host=${host?.packageName}, playback=${intent.showsPlayback()}")
            val home = carHomeScreen(carContext, library)
            if (!intent.showsPlayback()) return home
            // Opened for Now Playing: Back goes to browsing.
            carContext.getCarService(ScreenManager::class.java).push(home)
            return NowPlayingScreen(carContext, library)
        }

        override fun onNewIntent(intent: Intent) {
            if (intent.showsPlayback()) carContext.getCarService(ScreenManager::class.java).showNowPlaying(carContext, library)
        }
    }

    private fun Intent.showsPlayback() = action?.let { it.endsWith("SHOW_PLAYBACK_VIEW") || it.endsWith("SHOW_MEDIA_PLAYBACK") } == true
}

@OptIn(ExperimentalCarApi::class)
internal class NowPlayingScreen(context: CarContext, private val library: CarLibrary) : Screen(context) {
    private var shownTitle: String? = null
    private var surfaced = false
    private val canvas = NowPlayingCanvas(
        context, library,
        onBack = { screenManager.pop() },
        onQueue = { screenManager.push(QueueScreen(carContext, library)) },
        onShown = { surfaced = true },
    )

    /** Drawn by us ([NowPlayingCanvas]: logo, title and the wavy bar) rather than by Android Auto. */
    private var drawn = (context.carAppApiLevel >= 5 && canvas.attach()).also {
        DiagnosticLogs.record(DiagnosticLogs.Level.INFO, "car", "now_playing_open", "api=${context.carAppApiLevel}, surface_asked=$it")
    }

    init {
        marker = MARKER
        library.watchPlayer(this) { if (!drawn && (!library.tokenSent || title() != shownTitle)) invalidate() }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                canvas.active = true
            }

            override fun onStop(owner: LifecycleOwner) {
                canvas.active = false
            }
        })
        // No surface in time (a host that gives media apps none): Android Auto's own playback template.
        if (drawn) {
            Handler(Looper.getMainLooper()).postDelayed({
                if (!surfaced && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    DiagnosticLogs.record(DiagnosticLogs.Level.WARN, "car", "no_surface_fallback")
                    drawn = false
                    invalidate()
                }
            }, SURFACE_WAIT_MS)
        }
    }

    private fun title(): String? = library.playingFrom

    override fun onGetTemplate(): Template {
        library.sendToken()
        val app = carContext.getString(R.string.app_name)
        if (carContext.carAppApiLevel < 8 || !library.tokenSent) {
            DiagnosticLogs.record(DiagnosticLogs.Level.WARN, "car", "message_template", "api=${carContext.carAppApiLevel}, token=${library.tokenSent}")
            return MessageTemplate.Builder(if (library.tokenSent) app else "Nothing is playing")
                .setHeader(Header.Builder().setTitle(app).setStartHeaderAction(Action.BACK).build())
                .build()
        }
        if (drawn) {
            // The surface shows behind a navigation template only; it must have one button.
            return NavigationTemplate.Builder()
                .setBackgroundColor(CarColor.SECONDARY)
                .setActionStrip(
                    ActionStrip.Builder().addAction(
                        Action.Builder()
                            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.pb_ic_auto_queue)).build())
                            .setOnClickListener { screenManager.push(QueueScreen(carContext, library)) }.build(),
                    ).build(),
                )
                .build()
        }
        shownTitle = title()
        val title = shownTitle ?: app
        val queue = Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.pb_ic_auto_queue)).build())
            .setOnClickListener { screenManager.push(QueueScreen(carContext, library)) }
            .build()
        return MediaPlaybackTemplate.Builder()
            .setHeader(Header.Builder().setTitle(title).setStartHeaderAction(Action.BACK).addEndHeaderAction(queue).build())
            .build()
    }

    companion object {
        const val MARKER = "nowPlaying"
        private const val SURFACE_WAIT_MS = 2_500L
    }
}

/** Up next (the session's queue window): a tap plays that song. */
private class QueueScreen(context: CarContext, private val library: CarLibrary) : Screen(context) {
    init {
        library.watchPlayer(this) { invalidate() }
    }

    override fun onGetTemplate(): Template {
        val header = Header.Builder().setTitle(library.playingFrom ?: "Queue").setStartHeaderAction(Action.BACK).build()
        val c = library.browser ?: return ListTemplate.Builder().setHeader(header).setLoading(true).build()
        val limit = runCatching {
            carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(25)
        val items = ItemList.Builder().setNoItemsMessage("Nothing up next")
        val window = Timeline.Window()
        val start = c.currentMediaItemIndex + 1
        for (i in start until minOf(c.currentTimeline.windowCount, start + limit)) {
            val meta = c.currentTimeline.getWindow(i, window).mediaItem.mediaMetadata
            val row = Row.Builder().setTitle(meta.title?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown")
            meta.artist?.toString()?.takeIf { it.isNotBlank() }?.let(row::addText)
            row.setOnClickListener {
                c.seekToDefaultPosition(i)
                c.play()
                screenManager.pop()
            }
            items.addItem(row.build())
        }
        return ListTemplate.Builder().setHeader(header).setSingleList(items.build()).build()
    }
}

private const val TAG = "NowPlayingCar"
