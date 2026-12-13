package com.taehagen.spotifygood.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Models shared by the native engine contract (docs/ARCHITECTURE.md §5, §6) and the UI.
// Keep field names in sync with native/spotcore (serde camelCase).

// ---------------------------------------------------------------------------------------------
// Catalog
// ---------------------------------------------------------------------------------------------

@Serializable
data class Image(val url: String, val width: Int? = null, val height: Int? = null)

/** Picks the smallest image that is at least [minPx] wide, else the largest available. */
fun List<Image>.best(minPx: Int = 300): String? {
    if (isEmpty()) return null
    val sized = filter { it.width != null }.sortedBy { it.width }
    return (sized.firstOrNull { (it.width ?: 0) >= minPx } ?: sized.lastOrNull() ?: first()).url
}

@Serializable
data class ArtistRef(
    val uri: String,
    val name: String,
    val images: List<Image> = emptyList(),
)

@Serializable
enum class AlbumType {
    @SerialName("album") ALBUM,
    @SerialName("single") SINGLE,
    @SerialName("compilation") COMPILATION,
    @SerialName("ep") EP,
}

@Serializable
data class AlbumRef(
    val uri: String,
    val name: String,
    val images: List<Image> = emptyList(),
    val artists: List<ArtistRef> = emptyList(),
    val releaseDate: String? = null,
    val albumType: AlbumType? = null,
    val totalTracks: Int? = null,
)

@Serializable
data class Track(
    val uri: String,
    val name: String,
    val artists: List<ArtistRef> = emptyList(),
    val album: AlbumRef? = null,
    val durationMs: Long = 0,
    val explicit: Boolean = false,
    val playable: Boolean = true,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val popularity: Int? = null,
    val hasLyrics: Boolean? = null,
)

@Serializable
data class ShowRef(
    val uri: String,
    val name: String,
    val publisher: String? = null,
    val images: List<Image> = emptyList(),
)

@Serializable
data class Episode(
    val uri: String,
    val name: String,
    val show: ShowRef? = null,
    val description: String = "",
    val durationMs: Long = 0,
    val releaseDate: String? = null,
    val images: List<Image> = emptyList(),
    val explicit: Boolean = false,
    val playable: Boolean = true,
    val resumePositionMs: Long? = null,
    val fullyPlayed: Boolean? = null,
    /** A video episode's own thumbnail (often wider than tall), shown in place of the show's cover. */
    val thumbnail: List<Image> = emptyList(),
)

@Serializable
data class Album(
    val uri: String,
    val name: String,
    val images: List<Image> = emptyList(),
    val artists: List<ArtistRef> = emptyList(),
    val releaseDate: String? = null,
    val releaseDatePrecision: String? = null,
    val albumType: AlbumType? = null,
    val totalTracks: Int? = null,
    val label: String? = null,
    val copyrights: List<String> = emptyList(),
    val tracks: List<Track> = emptyList(),
    /** Some track metadata failed to load; those tracks are uri-only placeholders (docs §6.5). */
    val partial: Boolean = false,
) {
    fun toRef() = AlbumRef(uri, name, images, artists, releaseDate, albumType, totalTracks)
}

@Serializable
data class Artist(
    val uri: String,
    val name: String,
    val images: List<Image> = emptyList(),
    val headerImages: List<Image> = emptyList(),
    val biography: String? = null,
    val topTracks: List<Track> = emptyList(),
    val albums: List<AlbumRef> = emptyList(),
    val singles: List<AlbumRef> = emptyList(),
    val compilations: List<AlbumRef> = emptyList(),
    val appearsOn: List<AlbumRef> = emptyList(),
    val related: List<ArtistRef> = emptyList(),
    val following: Boolean? = null,
    /** Some top tracks, releases or related artists failed to load (docs §6.5). */
    val partial: Boolean = false,
)

@Serializable
data class PlaylistOwner(val username: String, val displayName: String? = null)

@Serializable
data class PlaylistRef(
    val uri: String,
    val name: String,
    val description: String? = null,
    val images: List<Image> = emptyList(),
    val owner: PlaylistOwner? = null,
    val totalTracks: Int? = null,
)

@Serializable
data class PlaylistItem(
    val uid: String? = null,
    val addedAt: Long? = null,
    val addedBy: String? = null,
    val track: Track? = null,
    val episode: Episode? = null,
    /** A prompted playlist's note on the song. */
    val note: String? = null,
    /** A mixed playlist's transition from this song into the next (Spotify's stored mix). */
    val transition: MixTransition? = null,
) {
    val uri: String? get() = track?.uri ?: episode?.uri
}

@Serializable
data class Playlist(
    val uri: String,
    val name: String,
    val description: String? = null,
    val images: List<Image> = emptyList(),
    val owner: PlaylistOwner? = null,
    val contributors: List<User> = emptyList(),
    val totalTracks: Int? = null,
    val collaborative: Boolean = false,
    val isOwnedByMe: Boolean = false,
    val canEdit: Boolean = false,
    val revision: String? = null,
    val offset: Int = 0,
    val total: Int = 0,
    val items: List<PlaylistItem> = emptyList(),
    val following: Boolean? = null,
    /** Shown on the user's profile; null when unknown (not in the user's library). */
    val isPublic: Boolean? = null,
    /** Some item metadata failed to load; those items are uri-only placeholders (docs §6.5). */
    val partial: Boolean = false,
    /** A mixed playlist (smooth transitions): its songs show their BPM and key. */
    val mixed: Boolean = false,
    /** A prompted playlist's prompt (null for other playlists). */
    val prompt: String? = null,
    /** Who prompted it (username); the list itself is Spotify's. */
    val promptedBy: String? = null,
) {
    fun toRef() = PlaylistRef(uri, name, description, images, owner, total)
}

@Serializable
data class Show(
    val uri: String,
    val name: String,
    val publisher: String? = null,
    val images: List<Image> = emptyList(),
    val description: String = "",
    val episodes: List<Episode> = emptyList(),
    val total: Int = 0,
    val offset: Int = 0,
    val following: Boolean? = null,
    /** Some episode metadata failed to load; those episodes are uri-only placeholders (docs §6.5). */
    val partial: Boolean = false,
) {
    fun toRef() = ShowRef(uri, name, publisher, images)
}

@Serializable
enum class MediaType {
    @SerialName("track") TRACK,
    @SerialName("album") ALBUM,
    @SerialName("artist") ARTIST,
    @SerialName("playlist") PLAYLIST,
    @SerialName("show") SHOW,
    @SerialName("episode") EPISODE,
    @SerialName("collection") COLLECTION,
}

/** A generic tile/row reference used by home, search top result and recently played. */
@Serializable
data class MediaRef(
    val type: MediaType,
    val uri: String,
    val name: String,
    val subtitle: String? = null,
    val images: List<Image> = emptyList(),
)

/** What a friend listens to (or last listened to): `catalog.friendActivity`. */
@Serializable
data class FriendActivity(
    val username: String,
    val name: String,
    val image: String? = null,
    val track: MediaRef,
    val contextUri: String? = null,
    val contextName: String? = null,
    val timestampMs: Long = 0,
    val isActive: Boolean? = null,
)

@Serializable
data class SearchResults(
    val tracks: List<Track> = emptyList(),
    val artists: List<ArtistRef> = emptyList(),
    val albums: List<AlbumRef> = emptyList(),
    val playlists: List<PlaylistRef> = emptyList(),
    val shows: List<ShowRef> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val topResult: MediaRef? = null,
    /** Server-side result counts by list key ("tracks", "albums", …), when known (docs §6.3). */
    val totals: Map<String, Int> = emptyMap(),
    /** Some requested types are missing because their source failed: not the full answer (docs §6.3). */
    val partial: Boolean = false,
) {
    val isEmpty: Boolean
        get() = tracks.isEmpty() && artists.isEmpty() && albums.isEmpty() &&
            playlists.isEmpty() && shows.isEmpty() && episodes.isEmpty()
}

@Serializable
data class HomeSection(val id: String, val title: String, val items: List<MediaRef> = emptyList())

@Serializable
data class HomeFeed(
    val sections: List<HomeSection> = emptyList(),
    /** Part of the (local) feed failed to load; its sections are missing (docs §6.3). */
    val partial: Boolean = false,
)

@Serializable
enum class RootlistEntryType {
    @SerialName("playlist") PLAYLIST,
    @SerialName("folder") FOLDER,
}

@Serializable
data class RootlistEntry(
    val type: RootlistEntryType,
    val uri: String? = null,
    val name: String,
    val images: List<Image> = emptyList(),
    val owner: PlaylistOwner? = null,
    val children: List<RootlistEntry> = emptyList(),
    val collaborative: Boolean = false,
    /** True when the logged-in user may add/remove items (owner or collaborative). */
    val canEdit: Boolean = false,
    /** Playlists: shown on the user's profile (null for folders). */
    val isPublic: Boolean? = null,
    /** "prompted" or "mixed": the library's "Prompted Playlist" / "Mixed Playlist". */
    val format: String? = null,
    /** Playlists: the playlist's current revision, when the rootlist gives it (its mosaic is kept per revision). */
    val revision: String? = null,
)

/** `library.playlists`; [partial]: some playlist names could not be looked up right now and are missing. */
@Serializable
data class Rootlist(val items: List<RootlistEntry> = emptyList(), val partial: Boolean = false) {
    /** All playlists, folders flattened (depth first). */
    fun flatPlaylists(): List<RootlistEntry> = buildList {
        fun walk(entries: List<RootlistEntry>) {
            entries.forEach { if (it.type == RootlistEntryType.FOLDER) walk(it.children) else add(it) }
        }
        walk(items)
    }
}

/**
 * A `library.*` page: one item per slot of the window (`items.size == min(limit, total - offset)`).
 * [partial]: some item metadata failed to load; those items are uri-only placeholders (docs §6.3).
 */
@Serializable
data class Page<T>(val total: Int = 0, val items: List<T> = emptyList(), val partial: Boolean = false)

@Serializable
data class SavedTrack(val addedAt: Long? = null, val track: Track)

@Serializable
data class SavedAlbum(val addedAt: Long? = null, val album: AlbumRef)

@Serializable
data class SavedArtist(val addedAt: Long? = null, val artist: ArtistRef)

@Serializable
data class SavedShow(val addedAt: Long? = null, val show: ShowRef)

@Serializable
data class SavedEpisode(val addedAt: Long? = null, val episode: Episode)

@Serializable
enum class LyricsSyncType {
    @SerialName("LINE_SYNCED") LINE_SYNCED,
    @SerialName("UNSYNCED") UNSYNCED,
    @SerialName("SYLLABLE_SYNCED") SYLLABLE_SYNCED,
}

@Serializable
data class LyricsLine(val startTimeMs: Long = 0, val words: String = "")

@Serializable
data class LyricsColors(val background: Int? = null, val text: Int? = null, val highlightText: Int? = null)

@Serializable
data class Lyrics(
    val syncType: LyricsSyncType = LyricsSyncType.UNSYNCED,
    val lines: List<LyricsLine> = emptyList(),
    val provider: String? = null,
    val colors: LyricsColors? = null,
)

@Serializable
data class PublicProfileArtist(
    val uri: String,
    val name: String,
    val images: List<Image> = emptyList(),
    val followersCount: Long? = null,
)

@Serializable
data class User(
    val username: String,
    val displayName: String? = null,
    val images: List<Image> = emptyList(),
    val product: String? = null,
    val planType: String? = null,
    val followersCount: Int? = null,
    val followingCount: Int? = null,
    val country: String? = null,
    val explicitFilter: Boolean = false,
    /** Another user's public playlists (`catalog.user {username}`); empty for me (use the rootlist). */
    val publicPlaylists: List<PlaylistRef> = emptyList(),
    /** Save counts supplied by the public profile endpoint, keyed by playlist URI. */
    val publicPlaylistSaves: Map<String, Long> = emptyMap(),
    /** Included only by the public-profile API. Never infer this from private play history. */
    val recentlyPlayedArtists: List<PublicProfileArtist> = emptyList(),
    /** Whether followers/following are visible to visitors; absent means unspecified. */
    val showFollows: Boolean? = null,
    /** Only when the public profile explicitly reports the logged-in user's relationship. */
    val isFollowing: Boolean? = null,
    val followsYou: Boolean? = null,
) {
    val isPremium: Boolean get() = product == null || product == "premium"
}

// ---------------------------------------------------------------------------------------------
// Playback / Connect
// ---------------------------------------------------------------------------------------------

@Serializable
enum class PlaybackSource {
    @SerialName("local") LOCAL,
    @SerialName("remote") REMOTE,
    @SerialName("none") NONE,
}

@Serializable
enum class PlaybackStatus {
    @SerialName("stopped") STOPPED,
    @SerialName("loading") LOADING,
    @SerialName("playing") PLAYING,
    @SerialName("paused") PAUSED,
}

@Serializable
enum class RepeatMode {
    @SerialName("off") OFF,
    @SerialName("context") CONTEXT,
    @SerialName("track") TRACK,
}

@Serializable
enum class TrackProvider {
    @SerialName("context") CONTEXT,
    @SerialName("queue") QUEUE,
    @SerialName("autoplay") AUTOPLAY,
    @SerialName("suggestion") SUGGESTION,
    @SerialName("unavailable") UNAVAILABLE,
}

@Serializable
data class ActiveDeviceRef(val id: String, val name: String, val type: DeviceType = DeviceType.UNKNOWN)

@Serializable
enum class ContextType {
    @SerialName("playlist") PLAYLIST,
    @SerialName("album") ALBUM,
    @SerialName("artist") ARTIST,
    @SerialName("collection") COLLECTION,
    @SerialName("search") SEARCH,
    @SerialName("show") SHOW,
    @SerialName("station") STATION,
    @SerialName("tracks") TRACKS,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
data class PlaybackContext(val uri: String, val name: String? = null, val type: ContextType = ContextType.UNKNOWN)

@Serializable
data class PlaybackTrack(
    val uri: String,
    val uid: String = "",
    val provider: TrackProvider = TrackProvider.CONTEXT,
    val name: String? = null,
    val artists: List<ArtistRef> = emptyList(),
    val album: AlbumRef? = null,
    val durationMs: Long? = null,
    val explicit: Boolean = false,
    val isEpisode: Boolean = false,
    val show: ShowRef? = null,
) {
    val artistLine: String get() = if (isEpisode) show?.name.orEmpty() else artists.joinToString { it.name }
    val imageUrl: String? get() = (album?.images ?: show?.images)?.best(300)
}

@Serializable
data class PlaybackRestrictions(
    val canSkipPrev: Boolean = true,
    val canSkipNext: Boolean = true,
    val canSeek: Boolean = true,
    val canToggleShuffle: Boolean = true,
    val canToggleRepeat: Boolean = true,
    val canPause: Boolean = true,
)

@Serializable
data class PlaybackSnapshot(
    val source: PlaybackSource = PlaybackSource.NONE,
    val offline: Boolean = false,
    val activeDevice: ActiveDeviceRef? = null,
    val status: PlaybackStatus = PlaybackStatus.STOPPED,
    /**
     * The item is still loading: [status] LOADING, or a paused load (PAUSED). Its position and
     * duration aren't settled yet (a seek may not land).
     */
    val loading: Boolean = false,
    val positionMs: Long = 0,
    val positionTimestampMs: Long = 0,
    val playbackSpeed: Double = 1.0,
    val durationMs: Long = 0,
    val context: PlaybackContext? = null,
    val track: PlaybackTrack? = null,
    val prevTracks: List<PlaybackTrack> = emptyList(),
    val nextTracks: List<PlaybackTrack> = emptyList(),
    val shuffle: Boolean = false,
    val smartShuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val isPlayingAutoplay: Boolean = false,
    val restrictions: PlaybackRestrictions = PlaybackRestrictions(),
    val volume: Int = 0,
    val lastError: String? = null,
) {
    val isPlaying: Boolean get() = status == PlaybackStatus.PLAYING
    val isActive: Boolean get() = track != null && status != PlaybackStatus.STOPPED

    /** Current position extrapolated to [nowMs] (wall clock). */
    fun positionAt(nowMs: Long = System.currentTimeMillis()): Long {
        if (track == null) return 0
        val base = if (status == PlaybackStatus.PLAYING && positionTimestampMs > 0) {
            positionMs + ((nowMs - positionTimestampMs).coerceAtLeast(0) * playbackSpeed).toLong()
        } else {
            positionMs
        }
        return if (durationMs > 0) base.coerceIn(0, durationMs) else base.coerceAtLeast(0)
    }

    companion object {
        val EMPTY = PlaybackSnapshot()
    }
}

@Serializable
enum class DeviceType {
    @SerialName("smartphone") SMARTPHONE,
    @SerialName("computer") COMPUTER,
    @SerialName("tablet") TABLET,
    @SerialName("speaker") SPEAKER,
    @SerialName("tv") TV,
    @SerialName("avr") AVR,
    @SerialName("stb") STB,
    @SerialName("audio_dongle") AUDIO_DONGLE,
    @SerialName("game_console") GAME_CONSOLE,
    @SerialName("cast_audio") CAST_AUDIO,
    @SerialName("cast_video") CAST_VIDEO,
    @SerialName("automobile") AUTOMOBILE,
    @SerialName("smartwatch") SMARTWATCH,
    @SerialName("chromebook") CHROMEBOOK,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
enum class AudioOutputType {
    @SerialName("speaker") SPEAKER,
    @SerialName("bluetooth") BLUETOOTH,
    @SerialName("line_out") LINE_OUT,
    @SerialName("airplay") AIRPLAY,
    @SerialName("car") CAR,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
data class AudioOutputInfo(val type: AudioOutputType = AudioOutputType.UNKNOWN, val name: String? = null)

@Serializable
data class ConnectDevice(
    val id: String,
    val name: String,
    val type: DeviceType = DeviceType.UNKNOWN,
    val volume: Int = 0,
    val supportsVolume: Boolean = true,
    val isActive: Boolean = false,
    val isThisDevice: Boolean = false,
    val isGroup: Boolean = false,
    val canPlay: Boolean = true,
    val brand: String? = null,
    val model: String? = null,
    val audioOutput: AudioOutputInfo? = null,
)

@Serializable
data class DeviceList(
    val activeDeviceId: String? = null,
    val thisDeviceId: String? = null,
    val devices: List<ConnectDevice> = emptyList(),
) {
    val activeDevice: ConnectDevice? get() = devices.firstOrNull { it.id == activeDeviceId }
    val others: List<ConnectDevice> get() = devices.filter { !it.isThisDevice }
}

// ---------------------------------------------------------------------------------------------
// Session / engine
// ---------------------------------------------------------------------------------------------

@Serializable
enum class SessionState {
    @SerialName("stopped") STOPPED,
    @SerialName("connecting") CONNECTING,
    @SerialName("online") ONLINE,
    @SerialName("reconnecting") RECONNECTING,
    @SerialName("offline") OFFLINE,
    @SerialName("error") ERROR,
}

@Serializable
data class NativeErrorInfo(
    val code: String = "INTERNAL",
    val message: String = "",
    val retryAfterMs: Long? = null,
    val context: String? = null,
)

@Serializable
data class SessionEvent(
    val state: SessionState = SessionState.STOPPED,
    val error: NativeErrorInfo? = null,
    val user: User? = null,
    val deviceId: String? = null,
    val nextRetryMs: Long? = null,
)

/** Reusable librespot credentials (never logged, stored encrypted). */
@Serializable
data class StoredCredentials(val username: String, val authType: Int, val authData: String)

@Serializable
enum class Bitrate(val kbps: Int) {
    @SerialName("96") LOW(96),
    @SerialName("160") NORMAL(160),
    @SerialName("320") HIGH(320),
}

@Serializable
enum class NormalizePregain {
    @SerialName("quiet") QUIET,
    @SerialName("normal") NORMAL,
    @SerialName("loud") LOUD,
}

/** Settings the native engine needs (subset of app settings). */
@Serializable
data class EngineSettings(
    val bitrate: Int = 160,
    val normalize: Boolean = true,
    val normalizePregain: NormalizePregain = NormalizePregain.NORMAL,
    val autoplay: Boolean = true,
    val gapless: Boolean = true,
    val deviceName: String = "Android",
    val streamingCacheMb: Int = 1024,
    val offline: Boolean = false,
    /** "Hide explicit content": OR-ed natively into the account's own explicit filter. */
    val filterExplicit: Boolean = false,
    /**
     * The account's own explicit filter as last reported online (persisted): the offline session,
     * which no server tells, applies it (docs §4.3).
     */
    val accountFilterExplicit: Boolean = false,
    /** Listed as a Spotify Connect target (Spirc runs); set by [com.taehagen.spotifygood.engine.SpotifyEngine]. */
    val connectVisible: Boolean = true,
    /** Settings › Mono audio: both channels play their average. */
    val mono: Boolean = false,
)

// ---------------------------------------------------------------------------------------------
// Downloads
// ---------------------------------------------------------------------------------------------

@Serializable
enum class DownloadState {
    @SerialName("queued") QUEUED,
    @SerialName("preparing") PREPARING,
    @SerialName("downloading") DOWNLOADING,
    @SerialName("completed") COMPLETED,
    @SerialName("failed") FAILED,
    @SerialName("cancelled") CANCELLED,
}

@Serializable
data class DownloadProgress(
    val uri: String,
    val state: DownloadState,
    val bytes: Long = 0,
    val totalBytes: Long = 0,
    val error: NativeErrorInfo? = null,
)

@Serializable
data class Normalisation(
    val trackGainDb: Float = 0f,
    val trackPeak: Float = 1f,
    val albumGainDb: Float = 0f,
    val albumPeak: Float = 1f,
)

/** Everything needed to play a download offline (docs/ARCHITECTURE.md §6.4). */
@Serializable
data class OfflineTrackRecord(
    val uri: String,
    val playedUri: String? = null,
    val fileId: String,
    val format: String,
    val keyHex: String,
    val path: String,
    val sizeBytes: Long,
    val normalisation: Normalisation = Normalisation(),
    val track: Track? = null,
    val episode: Episode? = null,
    val imagePath: String? = null,
)

// ---------------------------------------------------------------------------------------------
// Library changes made elsewhere (events `playlistChanged`, `rootlistChanged`, `collectionChanged`)
// ---------------------------------------------------------------------------------------------

/** A change of the user's library that Spotify pushed (docs/ARCHITECTURE.md §5). */
sealed interface LibraryPush

/** Playlist [uri] (`spotify:playlist:<id>`) changed; [revision]: its revision since (hex), when told. */
@Serializable
data class PlaylistChangedPush(val uri: String, val revision: String? = null) : LibraryPush

/** The rootlist (the user's playlists and folders) changed. */
@Serializable
data class RootlistChangedPush(val revision: String? = null) : LibraryPush

/** One item of a [CollectionChangedPush]: added to the set, or [removed]. */
@Serializable
data class CollectionChangeItem(val uri: String, val removed: Boolean = false)

/**
 * The library set [set] changed (`collection`: Liked Songs and saved albums; `artist`, `show`,
 * `listenlater`). [items]: what changed, when the push said so; empty: unknown (reload the set).
 */
@Serializable
data class CollectionChangedPush(val set: String, val items: List<CollectionChangeItem> = emptyList()) : LibraryPush

/** This song's stored transition, when it's into [next] (a reordered playlist keeps the old ones: they no longer play). */
fun PlaylistItem.transitionInto(next: PlaylistItem?): MixTransition? =
    transition?.takeIf { next != null && (it.bUri.isEmpty() || it.bUri == next.uri || it.bUri == next.track?.uri) }

/** A mixed playlist's stored transition between two songs (Spotify's `automix` recipe). */
@Serializable
data class MixTransition(
    val aUri: String = "",
    val bUri: String = "",
    val startAMs: Double = 0.0,
    val startBMs: Double = 0.0,
    val durationMs: Double = 0.0,
    val speedA: Double = 1.0,
    val speedB: Double = 1.0,
    val bpmA: Float = 0f,
    val bpmB: Float = 0f,
    val beatmatched: Boolean = false,
    /** fade | cut | beatmatchedFade | beatmatchedCut */
    val preset: String = "fade",
    /** Spotify's transition style (`Preset.id`): 1 Fade, 2 Blend, 3 Rise, 11 Slam, … ([name]). */
    val presetId: Int = 0,
    /** The transition as stored (base64), sent back when it's edited. */
    val raw: String = "",
    /** Edited by someone (not Spotify's Auto). */
    val custom: Boolean = false,
    /** Overlap length in bars. */
    val bars: Int = 0,
    /** The layers playing (volume, EQ, filter, effects, looping style ids). */
    val styles: MixStyles = MixStyles(),
) {
    /** The name Spotify shows between the two songs: Auto, the preset picked, or Custom with a layer changed. */
    val name: String get() = when {
        !custom -> "Auto"
        raw.isNotBlank() && styles != presetStyles(presetId) -> "Custom"
        else -> presetName(presetId)
    }

    companion object {
        /** A preset's own layers (as `preset_styles` in the core's mix.rs). */
        fun presetStyles(id: Int): MixStyles = when (id) {
            0 -> MixStyles(0, 0, 0, 0, 0)
            2 -> MixStyles(7, 1, 0, 0, 0)
            3 -> MixStyles(7, 10, 13, 0, 0)
            4 -> MixStyles(5, 4, 7, 0, 0)
            11 -> MixStyles(1, 0, 0, 0, 0)
            17 -> MixStyles(7, 4, 11, 0, 0)
            20 -> MixStyles(9, 10, 14, 5, 0)
            21 -> MixStyles(9, 10, 14, 3, 0)
            22 -> MixStyles(6, 4, 0, 1, 0)
            else -> MixStyles(6, 4, 0, 0, 0)
        }

        fun presetName(id: Int): String = when (id) {
            0 -> "No transition"
            1 -> "Fade"
            2 -> "Blend"
            3 -> "Rise"
            4 -> "Melt"
            11 -> "Slam"
            17 -> "Wave"
            20 -> "Dissolve"
            21 -> "Surge"
            22 -> "Afterglow"
            else -> "Custom"
        }
    }
}

/** A transition's layers, as Spotify's editor lists them (style ids; 0 = None). */
@Serializable
data class MixStyles(val volume: Int = 0, val eq: Int = 0, val filter: Int = 0, val fx: Int = 0, val looping: Int = 0)
