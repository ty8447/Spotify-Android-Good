package com.taehagen.spotifygood.data.settings

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.taehagen.spotifygood.model.Bitrate
import com.taehagen.spotifygood.model.EngineSettings
import com.taehagen.spotifygood.model.NormalizePregain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException

@Serializable
enum class ThemeMode { SYSTEM, DARK, LIGHT }

@Serializable
enum class LibraryView { LIST, GRID }

/** How Your Library's "Pins" shelf shows its items (with the shelf on). */
@Serializable
enum class PinsLayout { LIST, GRID, COMPACT }

@Serializable
enum class LibrarySort { RECENT, RECENTLY_ADDED, ALPHABETICAL, CREATOR }

@Serializable
enum class DataSaver { AUTO, ON, OFF }

@Serializable
data class Settings(
    val streamingQuality: Bitrate = Bitrate.HIGH,
    /** Quality used on metered networks (data saver). */
    val cellularQuality: Bitrate = Bitrate.NORMAL,
    val downloadQuality: Bitrate = Bitrate.HIGH,
    val normalize: Boolean = true,
    val normalizePregain: NormalizePregain = NormalizePregain.NORMAL,
    val autoplay: Boolean = true,
    val gapless: Boolean = true,
    val automix: Boolean = false,
    val crossfadeSeconds: Int = 0,
    /** The navigation bar's fourth button: "downloads" or "create" (Settings › Display). */
    val navButton: String = "downloads",
    /** Songs that can't be played are listed grayed out (true) or hidden. */
    val showUnplayable: Boolean = true,
    val monoAudio: Boolean = false,
    val hideExplicit: Boolean = false,
    val downloadOverCellular: Boolean = false,
    /**
     * Where new downloads go: a removable volume's UUID (an SD card,
     * [com.taehagen.spotifygood.download.DownloadLocation.id]), or empty for internal storage.
     * Existing downloads move there when it changes.
     */
    val downloadLocation: String = "",
    /** Spotify Connect device name; empty = device model. */
    val deviceName: String = "",
    /** Keep the phone visible to Spotify Connect while idle (connectedDevice FGS; battery cost). */
    val connectPresence: Boolean = false,
    val offlineMode: Boolean = false,
    val dataSaver: DataSaver = DataSaver.AUTO,
    /** Spotify's private session (Connect `is_private_session`); ends 6 hours after [privateSessionStartedAt]. */
    val privateSession: Boolean = false,
    val privateSessionStartedAt: Long = 0L,
    /** Spotify's "Listening activity" (share what you play with followers); locked off in a private session. */
    val listeningActivity: Boolean = true,
    val streamingCacheMb: Int = 1024,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val libraryView: LibraryView = LibraryView.LIST,
    /** Spotify's "Pins section": pinned items in their own shelf above the rest (off: on top of the list). */
    val libraryPinsShelf: Boolean = false,
    val libraryPinsLayout: PinsLayout = PinsLayout.GRID,
    val librarySort: LibrarySort = LibrarySort.RECENT,
    val showLyricsOnNowPlaying: Boolean = true,
    /** Settings › Reduce animations: autoplaying and moving animations finish at once. */
    val reduceAnimations: Boolean = false,
    /** Settings › Device broadcast status: other apps on this phone see what's playing (Spotify's broadcasts). */
    val deviceBroadcast: Boolean = false,
    /** Settings › Include Smart Shuffle in play modes (the shuffle button's third state). */
    val smartShuffleMode: Boolean = true,
    /** Settings › Shuffle: "Fewer repeats" (songs heard lately come after the rest) or standard. */
    val shuffleFewerRepeats: Boolean = false,
    /** Settings › Actions next to play button: episode and audiobook actions beside its play button. */
    val trailingActions: Boolean = false,
    /** Settings › See what others are playing: friends' and groups' listening in the side menu. */
    val showFriendActivity: Boolean = true,
    /**
     * Not a user setting: the account's own explicit filter (Spotify's parental setting) as an
     * online session last reported it, for a start without a network
     * ([com.taehagen.spotifygood.engine.accountExplicitFilter]). Cleared on logout and when another
     * account's data is removed.
     */
    val accountExplicitFilter: Boolean = false,
    /** Account switches without a setting of their own here, by attribute ([AccountSettingsSync]). */
    val accountSwitches: Map<String, Boolean> = emptyMap(),
    /** Not a user setting: attributes changed here that the account doesn't have yet (changed offline). */
    val accountSwitchesPending: Set<String> = emptySet(),
)

/**
 * Engine settings for these app settings: the bitrate depends on whether the current network is
 * [metered] (data saver quality), a blank device name falls back to [defaultDeviceName].
 */
fun Settings.toEngineSettings(metered: Boolean, defaultDeviceName: String): EngineSettings = EngineSettings(
    bitrate = (if (dataSaver == DataSaver.ON || (dataSaver == DataSaver.AUTO && metered)) cellularQuality else streamingQuality).kbps,
    normalize = normalize,
    normalizePregain = normalizePregain,
    autoplay = autoplay,
    gapless = gapless,
    deviceName = deviceName.trim().ifBlank { defaultDeviceName },
    streamingCacheMb = streamingCacheMb,
    offline = offlineMode,
    filterExplicit = hideExplicit,
    accountFilterExplicit = accountExplicitFilter,
    mono = monoAudio,
)

/**
 * JSON codec of the persisted [Settings]. Lenient on purpose: unknown keys (settings removed in a
 * later version) are ignored and invalid values fall back to their defaults, so a settings file
 * can never brick the app.
 */
internal object SettingsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        // Persist every value, so a future change of a default never silently changes a choice
        // the user made.
        encodeDefaults = true
    }

    fun decode(raw: String?): Settings {
        if (raw.isNullOrBlank()) return Settings()
        return try {
            json.decodeFromString<Settings>(raw)
        } catch (e: SerializationException) {
            Settings()
        } catch (e: IllegalArgumentException) {
            Settings()
        }
    }

    fun encode(settings: Settings): String = json.encodeToString(Settings.serializer(), settings)
}

/** DataStore-backed settings. [settings] is hot (always has a value; defaults until loaded). */
class SettingsRepository(context: Context, scope: CoroutineScope) {
    private val appContext = context.applicationContext

    // The factory does no I/O; the file is produced lazily on the DataStore's own IO scope.
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { e ->
            Log.w(TAG, "Settings file corrupt, resetting to defaults", e)
            emptyPreferences()
        },
        produceFile = { appContext.preferencesDataStoreFile(FILE_NAME) },
    )

    /** Settings as stored on disk (never the pre-load placeholder). Cold; DataStore caches reads. */
    val persisted: Flow<Settings> = dataStore.data
        .catch { e ->
            if (e !is IOException) throw e
            Log.w(TAG, "Reading settings failed, using defaults", e)
            emit(emptyPreferences())
        }
        .map { prefs -> SettingsCodec.decode(prefs[KEY_SETTINGS]) }
        .distinctUntilChanged()

    val settings: StateFlow<Settings> = persisted.stateIn(scope, SharingStarted.Eagerly, Settings())

    /** Suspends until the settings have been read from disk once and returns them. */
    suspend fun awaitLoaded(): Settings = persisted.first()

    suspend fun update(transform: (Settings) -> Settings) {
        try {
            dataStore.edit { prefs ->
                val current = SettingsCodec.decode(prefs[KEY_SETTINGS])
                val next = transform(current)
                if (next != current) prefs[KEY_SETTINGS] = SettingsCodec.encode(next)
            }
        } catch (e: IOException) {
            Log.e(TAG, "Writing settings failed", e)
        }
    }

    /** Logout: back to the defaults. Throws when the settings file can't be written. */
    suspend fun reset() {
        dataStore.edit { it.clear() }
    }

    /** Engine settings for the current network type. */
    fun engineSettings(metered: Boolean, defaultDeviceName: String): EngineSettings =
        settings.value.toEngineSettings(metered, defaultDeviceName)

    private companion object {
        const val TAG = "SettingsRepository"
        const val FILE_NAME = "settings"
        val KEY_SETTINGS = stringPreferencesKey("settings_json")
    }
}
