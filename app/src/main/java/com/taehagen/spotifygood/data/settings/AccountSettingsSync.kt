package com.taehagen.spotifygood.data.settings

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.taehagen.spotifygood.data.callOffMain
import com.taehagen.spotifygood.data.rpcArgs
import com.taehagen.spotifygood.nativebridge.NativeRpc
import com.taehagen.spotifygood.ui.screens.video.NowPlayingVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.put

/**
 * The settings Spotify keeps on the account, shared with its own apps: read when the session comes
 * online, when the app comes to the foreground (a change made in Spotify) and when Settings opens;
 * written when a switch changes here. The account's value wins, except over a change made here that
 * it doesn't have yet ([Settings.accountSwitchesPending]), which is sent first.
 */
class AccountSettingsSync(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rpc: NativeRpc,
    private val settings: SettingsRepository,
    private val online: () -> Boolean,
    /** Stores "Hide explicit content" and refreshes what depends on it. */
    private val hideExplicit: suspend (Boolean) -> Unit,
) {
    private val lock = Mutex()
    /** When an attribute was last written, so a read right after it can't bring the old value back. */
    private val written = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun start(onlineFlow: StateFlow<Boolean>, foreground: StateFlow<Boolean>) {
        scope.launch {
            var wasOnline = false
            combine(onlineFlow, foreground, ::Pair).collect { (isOnline, visible) ->
                if (isOnline && (visible || !wasOnline)) scope.launch { refresh() }
                wasOnline = isOnline
            }
        }
    }

    /** Sends what is pending, then takes over the account's values. */
    suspend fun refresh() {
        try {
            lock.withLock {
                val pending = settings.awaitLoaded().accountSwitchesPending
                val refused = pending.filterNot { push(it) }.toSet()
                val account = rpc.callOffMain<Map<String, Boolean>>("catalog.accountSwitches")
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "account: $account, pending: $pending")
                // Online, yet refused: the account's value stands.
                if (refused.isNotEmpty()) settings.update { it.copy(accountSwitchesPending = it.accountSwitchesPending - refused) }
                val now = SystemClock.elapsedRealtime()
                val waiting = settings.awaitLoaded().accountSwitchesPending
                for ((attribute, on) in account) {
                    if (attribute in waiting || now - (written[attribute] ?: Long.MIN_VALUE / 2) < SETTLE_MS) continue
                    if (local(attribute) != on) store(attribute, on)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Account settings not read: ${e.message}")
        }
    }

    /**
     * Changes a switch here and on the account. Offline the change is kept and sent later.
     * [onRefused]: Spotify didn't take it, and the switch went back to the account's value.
     */
    fun set(attribute: String, on: Boolean, onRefused: () -> Unit = {}) {
        scope.launch {
            settings.update { it.copy(accountSwitchesPending = it.accountSwitchesPending + attribute) }
            store(attribute, on)
            val sent = lock.withLock { push(attribute) }
            if (sent || !online()) return@launch
            refresh()
            if (local(attribute) != on) onRefused()
        }
    }

    /** Writes the value kept here to the account (once, whoever comes first). Called under [lock]. */
    private suspend fun push(attribute: String): Boolean {
        if (attribute !in settings.awaitLoaded().accountSwitchesPending) return true
        val value = local(attribute) ?: return true
        return try {
            rpc.callOffMain<Boolean>("catalog.setAccountSwitch", rpcArgs { put("key", attribute); put("on", value) })
            written[attribute] = SystemClock.elapsedRealtime()
            // Changed again meanwhile: that change sends itself.
            if (local(attribute) == value) settings.update { it.copy(accountSwitchesPending = it.accountSwitchesPending - attribute) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$attribute not saved to the account: ${e.message}")
            false
        }
    }

    private suspend fun local(attribute: String): Boolean? {
        val s = settings.awaitLoaded()
        return when (attribute) {
            EXPLICIT -> s.hideExplicit
            AUTOPLAY -> s.autoplay
            FRIEND_ACTIVITY -> s.showFriendActivity
            LISTENING_ACTIVITY -> s.listeningActivity
            else -> videoSwitch(attribute)?.first?.value ?: s.accountSwitches[attribute]
        }
    }

    private suspend fun store(attribute: String, on: Boolean) {
        val video = videoSwitch(attribute)
        when {
            video != null -> NowPlayingVideo.set(video.first, video.second, on)
            attribute == EXPLICIT -> hideExplicit(on)
            attribute == AUTOPLAY -> settings.update { it.copy(autoplay = on) }
            attribute == FRIEND_ACTIVITY -> settings.update { it.copy(showFriendActivity = on) }
            attribute == LISTENING_ACTIVITY -> settings.update { it.copy(listeningActivity = on) }
            else -> settings.update { it.copy(accountSwitches = it.accountSwitches + (attribute to on)) }
        }
    }

    private fun videoSwitch(attribute: String) = when (attribute) {
        MUSIC_VIDEOS -> NowPlayingVideo.musicVideos to "musicVideos"
        CANVAS -> NowPlayingVideo.canvas to "canvas"
        OTHER_VIDEOS -> NowPlayingVideo.otherVideos to "otherVideos"
        else -> null
    }?.also { NowPlayingVideo.load(context) }

    companion object {
        private const val TAG = "AccountSettings"
        private const val SETTLE_MS = 5_000L
        const val EXPLICIT = "filter-explicit-content"
        const val AUTOPLAY = "autoplay"
        const val FRIEND_ACTIVITY = "view-listening-activity"
        const val LISTENING_ACTIVITY = "share-listening-activity"
        const val MUSIC_VIDEOS = "music-video-disabled"
        const val CANVAS = "canvas-disabled"
        const val OTHER_VIDEOS = "other-video-disabled"
    }
}
