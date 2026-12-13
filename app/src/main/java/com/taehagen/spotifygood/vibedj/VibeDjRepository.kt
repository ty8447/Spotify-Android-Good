package com.taehagen.spotifygood.vibedj

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.taehagen.spotifygood.AppGraph
import com.taehagen.spotifygood.data.callOffMain
import com.taehagen.spotifygood.data.rpcArgs
import com.taehagen.spotifygood.model.ContextType
import com.taehagen.spotifygood.model.DownloadState
import com.taehagen.spotifygood.model.Track
import com.taehagen.spotifygood.ui.screens.library.explicitFilterFlow
import com.taehagen.spotifygood.download.CollectionType
import com.taehagen.spotifygood.data.SearchType
import com.taehagen.spotifygood.data.dataOrNull
import com.taehagen.spotifygood.data.Resource
import com.taehagen.spotifygood.model.best
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import java.util.concurrent.TimeUnit

/**
 * Vibe DJ and crossfade (native `dj.*`, docs §6.7): builds the pool of songs to mix from, keeps
 * the user's choices (in their own preferences file), and mirrors the native state for the UI.
 */
class VibeDjRepository(private val graph: AppGraph) {
    private val prefsFile = graph.app.getSharedPreferences("vibedj", Context.MODE_PRIVATE)
    private val json = graph.json

    private val _prefs = MutableStateFlow(
        prefsFile.getString(KEY_PREFS, null)?.let { runCatching { json.decodeFromString<DjPrefs>(it) }.getOrNull() } ?: DjPrefs()
    )
    val prefs: StateFlow<DjPrefs> = _prefs.asStateFlow()

    private val _source = MutableStateFlow(DjSource.entries.firstOrNull { it.id == prefsFile.getString(KEY_SOURCE, null) } ?: DjSource.CONTEXT)
    val source: StateFlow<DjSource> = _source.asStateFlow()

    private val _analyzeDownloads = MutableStateFlow(prefsFile.getBoolean(KEY_BACKGROUND, true))
    val analyzeDownloads: StateFlow<Boolean> = _analyzeDownloads.asStateFlow()

    /**
     * When "This playlist" is the source: top a short playlist or album up with similar songs from
     * Spotify. Off by default, so Vibe DJ stays within the chosen playlist/album and never pulls in
     * songs from elsewhere unless asked.
     */
    private val _fillContext = MutableStateFlow(prefsFile.getBoolean(KEY_FILL_CONTEXT, false))
    val fillContext: StateFlow<Boolean> = _fillContext.asStateFlow()

    fun setFillContext(on: Boolean) {
        _fillContext.value = on
        prefsFile.edit().putBoolean(KEY_FILL_CONTEXT, on).apply()
        if (state.value.active) graph.appScope.launch {
            runCatching {
                graph.rpc.callRaw("dj.setPool", rpcArgs { put("pool", json.encodeToJsonElement(buildPool(effectiveSource()))); put("append", false) })
            }
        }
    }

    /**
     * Playlists and albums (This playlist) or downloads (Downloads) chosen to mix from instead of
     * the playing playlist or every download; empty: those defaults.
     */
    private val _picks = MutableStateFlow(
        prefsFile.getString(KEY_PICKS, null)?.let { runCatching { json.decodeFromString<Map<String, List<DjPick>>>(it) }.getOrNull() } ?: emptyMap()
    )
    val picks: StateFlow<Map<String, List<DjPick>>> = _picks.asStateFlow()

    fun setPicks(source: DjSource, list: List<DjPick>) {
        _picks.value = _picks.value + (source.id to list)
        prefsFile.edit().putString(KEY_PICKS, json.encodeToString(_picks.value)).apply()
        if (list.isNotEmpty()) setSource(source)
    }

    /** Each source and what it would mix from right now (null: it can't, grayed out). */
    val sources: StateFlow<Map<DjSource, String?>> = combine(
        graph.events.playback, graph.engine.isOnline, graph.database.downloads().observeListRows(), _picks,
    ) { snap, online, rows, picks ->
        val offline = snap.offline || !online
        val ctx = snap.context
        val downloads = rows.count { it.state == DownloadState.COMPLETED && it.uri.startsWith("spotify:track:") }
        val queued = snap.nextTracks.count { !it.isEpisode }
        val chosen = { s: DjSource -> picks[s.id].orEmpty().takeIf { it.isNotEmpty() }?.let { names(it) } }
        mapOf(
            DjSource.CONTEXT to (chosen(DjSource.CONTEXT)?.takeIf { !offline || downloads > 0 } ?: ctx?.takeIf { it.type == ContextType.PLAYLIST || it.type == ContextType.ALBUM || (offline && it.type == ContextType.COLLECTION) }
                ?.let { "Songs from ${it.name ?: "this ${it.type.name.lowercase()}"}" }),
            DjSource.QUEUE to queued.takeIf { it > 0 }?.let { "The ${it + 1} songs in your queue" },
            DjSource.DOWNLOADS to downloads.takeIf { it > 0 }?.let { chosen(DjSource.DOWNLOADS) ?: "Your $it downloaded songs" },
            DjSource.RADIO to snap.track?.takeIf { !offline && !it.isEpisode }?.let { "Songs like ${it.name ?: "this one"}" },
        )
    }.stateIn(graph.appScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** The chosen source when it can mix now, else the first that can. */
    fun effectiveSource(): DjSource {
        val m = sources.value
        return _source.value.takeIf { m.isEmpty() || m[it] != null } ?: DjSource.entries.firstOrNull { m[it] != null } ?: _source.value
    }

    private val meta: MutableMap<String, Track> = java.util.concurrent.ConcurrentHashMap()

    /** Names and covers of these songs (kept; downloaded ones from their stored data). */
    suspend fun tracks(uris: List<String>): Map<String, Track> {
        val missing = uris.filter { it.startsWith("spotify:track:") && it !in meta }.distinct()
        if (missing.isNotEmpty()) {
            val stored = downloaded(hidden = false)
            missing.forEach { u -> stored[u]?.let { meta[u] = it } }
            missing.filter { it !in meta }.takeIf { it.isNotEmpty() }?.let { rest ->
                runCatching { graph.catalog.tracks(rest) }.getOrNull()?.forEach { meta[it.uri] = it }
            }
        }
        return uris.mapNotNull { u -> meta[u]?.let { u to it } }.toMap()
    }

    val state: StateFlow<DjState> get() = graph.events.djState
    val plan: StateFlow<DjPlan?> get() = graph.events.djPlan

    private val _starting = MutableStateFlow(false)
    val starting: StateFlow<Boolean> = _starting.asStateFlow()

    init {
        // Settings' Crossfade and Automix, sent again whenever a session (re)starts (the native side
        // keeps them in memory only).
        graph.appScope.launch {
            combine(graph.settings.settings, graph.events.session.distinctUntilChangedBy { it.state }) { s, _ ->
                s.crossfadeSeconds to s.automix
            }.collect { (seconds, automix) ->
                // Automix alone blends on the beat over up to 6 s; with a crossfade it uses that length.
                val length = if (seconds > 0) seconds else if (automix) 6 else 0
                graph.rpc.fire("dj.crossfade", rpcArgs { put("seconds", length); put("smart", automix) })
            }
        }
        // Hide explicit content (or the account's filter) changed mid-session, or the phone went
        // offline / came back: a new pool (without explicit songs; offline, downloaded ones only).
        graph.appScope.launch {
            kotlinx.coroutines.flow.combine(graph.explicitFilterFlow(), graph.engine.isOnline) { e, o -> e to o }.distinctUntilChanged().drop(1).collect {
                if (state.value.active) runCatching {
                    graph.rpc.callRaw("dj.setPool", rpcArgs { put("pool", json.encodeToJsonElement(buildPool(effectiveSource()))); put("append", false) })
                }
            }
        }
        scheduleBackgroundAnalysis()
    }

    fun setPrefs(p: DjPrefs) {
        _prefs.value = p
        prefsFile.edit().putString(KEY_PREFS, json.encodeToString(DjPrefs.serializer(), p)).apply()
        if (state.value.active) graph.rpc.fire("dj.setPrefs", json.encodeToJsonElement(p) as kotlinx.serialization.json.JsonObject)
    }

    fun setSource(s: DjSource) {
        _source.value = s
        prefsFile.edit().putString(KEY_SOURCE, s.id).apply()
    }

    fun setAnalyzeDownloads(on: Boolean) {
        _analyzeDownloads.value = on
        prefsFile.edit().putBoolean(KEY_BACKGROUND, on).apply()
        scheduleBackgroundAnalysis()
    }

    /** "Songs from A, B and 3 more". */
    private fun names(list: List<DjPick>) =
        "Songs from " + list.take(2).joinToString(", ") { it.name } + if (list.size > 2) " and ${list.size - 2} more" else ""

    suspend fun start() {
        _starting.value = true
        try {
            val source = effectiveSource()
            // A slow lookup (the network waking up after the app sat a while) never holds Start.
            val pool = withTimeoutOrNull(20_000) { buildPool(source) } ?: buildPool(DjSource.QUEUE)
            // Nothing playing (or a podcast): it starts the set itself from the chosen songs.
            val now = graph.events.playback.value.track
            if (now == null || now.isEpisode) {
                val first = pool.shuffled().take(50).map { it.uri }.ifEmpty { return }
                graph.player.playTracks(first)
                withTimeoutOrNull(8_000) { while (graph.events.playback.value.track?.uri !in first) delay(200) } ?: return
            }
            graph.rpc.callRaw("dj.start", rpcArgs {
                put("pool", json.encodeToJsonElement(pool))
                put("source", rpcArgs { put("kind", source.id); put("name", sources.value[source] ?: source.label) })
                put("prefs", json.encodeToJsonElement(_prefs.value))
            })
        } finally {
            _starting.value = false
        }
    }

    /** Ends the set; its chosen playlists and downloads are cleared, so the next one doesn't take them in unasked. */
    fun stop() {
        graph.rpc.fire("dj.stop")
        _picks.value = emptyMap()
        prefsFile.edit().remove(KEY_PICKS).apply()
    }

    @Serializable
    private data class History(val uris: List<String> = emptyList())

    /** The set so far, in order (the playing song last). */
    suspend fun history(): List<String> =
        runCatching { graph.rpc.callOffMain<History>("dj.history").uris }.getOrDefault(emptyList())

    /** Saves the set so far as a new playlist; its uri, or null when there's nothing to save. */
    suspend fun saveSet(name: String): String? = history().takeIf { it.isNotEmpty() }?.let { graph.playlists.create(name, "Mixed by Vibe DJ", initialUris = it) }

    /** Your library's playlists, saved albums and Liked Songs, for the playlist picker. */
    suspend fun libraryPicks(): List<DjPick> {
        val playlists = withTimeoutOrNull(10_000) { graph.library.playlists().first { it !is Resource.Loading || it.cached != null }.dataOrNull }
        val albums = withTimeoutOrNull(10_000) { graph.library.albums().first { it !is Resource.Loading || it.cached != null }.dataOrNull }
        return listOf(DjPick("spotify:collection", "Liked Songs", "collection")) +
            playlists?.flatPlaylists().orEmpty().mapNotNull { e -> e.uri?.let { DjPick(it, e.name, "playlist", e.images.best(120), e.owner?.displayName) } } +
            albums.orEmpty().map { a -> DjPick(a.album.uri, a.album.name, "album", a.album.images.best(120), a.album.artists.firstOrNull()?.name) }
    }

    /** Playlists and albums matching [query], for the playlist picker. */
    suspend fun searchPicks(query: String): List<DjPick> = runCatching {
        val r = graph.search.search(query, setOf(SearchType.PLAYLIST, SearchType.ALBUM), limit = 20)
        r.playlists.map { DjPick(it.uri, it.name, "playlist", it.images.best(120), it.owner?.displayName) } +
            r.albums.map { DjPick(it.uri, it.name, "album", it.images.best(120), it.artists.firstOrNull()?.name) }
    }.getOrDefault(emptyList())

    /** The songs of a playlist, album or Liked Songs for the picker (the downloaded ones only for
     *  [downloadsOnly]), each marked as coming from it. */
    suspend fun listSongs(list: DjPick, downloadsOnly: Boolean): List<DjPick> {
        val stored = downloaded(hidden = false)
        val uris = picked(listOf(list), downloadsOnly).let { u -> if (downloadsOnly) u.filter { it in stored } else u }
        val metas = uris.filter { it !in stored }.chunked(50).flatMap { tracks(it).entries }.associate { it.key to it.value }
        return uris.map { u ->
            val t = stored[u] ?: metas[u]
            DjPick(u, t?.name ?: "…", "track", t?.album?.images?.best(120), t?.artists?.firstOrNull()?.name, from = list.uri)
        }
    }

    /** The songs of the lists among [chosen] (downloaded ones), to gray out songs they already include. */
    suspend fun coveredBy(chosen: List<DjPick>): Set<String> =
        chosen.filter { it.kind != "track" }.flatMap { picked(listOf(it), true) }.toSet()

    @Serializable
    data class VibeCounts(val counts: Map<String, Int> = emptyMap(), val analyzed: Int = 0, val total: Int = 0)

    /** How many songs suit each event: the running set's pool, or what Start would mix from. */
    suspend fun vibeCounts(active: Boolean): VibeCounts? = runCatching {
        val uris = if (active) null else poolTracks().map { it.uri }
        graph.rpc.callOffMain<VibeCounts>("dj.vibes", rpcArgs { uris?.let { put("uris", json.encodeToJsonElement(it)) } })
    }.getOrNull()

    /** Downloaded playlists, albums and Liked Songs, then every downloaded song, for the downloads picker. */
    suspend fun downloadPicks(): List<DjPick> {
        val lists = graph.database.collections().getAll().filter { it.type != CollectionType.SHOW.wire }.sortedByDescending { it.addedAt }.map { c ->
            val n = runCatching { json.decodeFromString<List<String>>(c.itemUrisJson).size }.getOrDefault(0)
            DjPick(c.uri, c.name, c.type, c.imageUrl, "$n songs")
        }
        val songs = downloaded().mapNotNull { (uri, t) -> t?.let { DjPick(uri, it.name, "track", it.album?.images?.best(120), it.artists.firstOrNull()?.name) } }
        return lists + songs
    }

    /** The songs of chosen playlists and albums (or downloads), taken in turn so a long first one
     *  doesn't crowd out the rest of the pool. */
    private suspend fun picked(list: List<DjPick>, offline: Boolean): List<String> {
        val dao = graph.database.collections()
        suspend fun stored(uri: String) = dao.get(uri)?.let { c -> runCatching { json.decodeFromString<List<String>>(c.itemUrisJson) }.getOrNull() }
        val lists = list.map { p ->
            when {
                p.kind == "track" -> listOf(p.uri)
                offline -> stored(p.uri).orEmpty()
                p.kind == "playlist" -> runCatching { graph.catalog.playlistItemUris(p.uri) }.getOrNull() ?: stored(p.uri).orEmpty()
                p.kind == "album" -> runCatching { graph.rpc.callOffMain<com.taehagen.spotifygood.model.Album>("catalog.album", rpcArgs { put("uri", p.uri) }).tracks.map { it.uri } }.getOrNull() ?: stored(p.uri).orEmpty()
                else -> runCatching { graph.library.allLikedTrackUris() }.getOrNull() ?: stored(p.uri).orEmpty()
            }
        }
        return buildList { for (i in 0 until (lists.maxOfOrNull { it.size } ?: 0)) lists.forEach { l -> l.getOrNull(i)?.let(::add) } }.distinct()
    }

    fun lockNext(uri: String?) = graph.rpc.fire("dj.lockNext", rpcArgs { put("uri", uri) })

    fun swapNext() = graph.rpc.fire("dj.swapNext")

    fun mixNow() = graph.rpc.fire("dj.mixNow")

    fun setTarget(track: DjPoolTrack?, asap: Boolean) = graph.rpc.fire("dj.setTarget", rpcArgs {
        put("uri", track?.uri)
        put("asap", asap)
        put("name", track?.name)
        put("artist", track?.artist)
    })

    /** More songs for the pool (Spotify radio from the playing song). */
    suspend fun refillFromRadio() {
        val seed = graph.events.playback.value.track?.uri ?: return
        val pool = radioPool(seed, downloaded().keys)
        if (pool.isNotEmpty()) {
            graph.rpc.callRaw("dj.setPool", rpcArgs { put("pool", json.encodeToJsonElement(pool)); put("append", true) })
        }
    }

    /** The songs of the pool, for the "Get to a song" picker. */
    suspend fun poolTracks(): List<DjPoolTrack> = buildPool(effectiveSource())

    suspend fun trackInfo(uri: String): DjTrack? =
        runCatching { graph.rpc.callOffMain<DjTrack?>("dj.trackInfo", rpcArgs { put("uri", uri) }) }.getOrNull()

    suspend fun cacheInfo(): DjCacheInfo = runCatching { graph.rpc.callOffMain<DjCacheInfo>("dj.cacheInfo") }.getOrDefault(DjCacheInfo())

    suspend fun clearCache() = runCatching { graph.rpc.callRaw("dj.clearCache") }

    /** Analyses up to [limit] downloaded songs (for the background worker). */
    suspend fun analyzeDownloads(limit: Int = 200): Int {
        val uris = downloaded(hidden = false).keys.take(limit)
        var done = 0
        for (batch in uris.chunked(20)) {
            val result = graph.rpc.callOffMain<AnalyzeResult>("dj.analyze", rpcArgs {
                put("uris", JsonArray(batch.map { JsonPrimitive(it) }))
                put("background", true)
            })
            done += result.analyzed
        }
        return done
    }

    @Serializable
    private data class AnalyzeResult(val analyzed: Int = 0, val failed: Int = 0)

    @Serializable
    private data class Radio(val contextUri: String? = null, val trackUris: List<String> = emptyList())

    private suspend fun hideExplicit() = graph.explicitFilterFlow().first()

    /** Downloaded songs (newest first) with their stored metadata; explicit ones left out while filtered. */
    private suspend fun downloaded(hidden: Boolean? = null): Map<String, Track?> {
        val hide = hidden ?: hideExplicit()
        return runCatching { graph.database.downloads().observeListRows().first() }.getOrDefault(emptyList())
            .filter { it.state == DownloadState.COMPLETED && it.uri.startsWith("spotify:track:") }
            .asReversed()
            .associate { r -> r.uri to r.metadataJson?.let { runCatching { json.decodeFromString<Track>(it) }.getOrNull() } }
            .filterValues { !(hide && it?.explicit == true) }
    }

    /** Whether a song may be mixed in: playable here and not hidden as explicit. */
    private fun Track.mixable(hidden: Boolean) = playable && !(hidden && explicit)

    private suspend fun named(uris: List<String>, local: Set<String>): List<DjPoolTrack> {
        val tracks = uris.distinct().filter { it.startsWith("spotify:track:") }
        val meta = mutableMapOf<String, Track>()
        for (chunk in tracks.chunked(50)) {
            runCatching { graph.catalog.tracks(chunk) }.getOrNull()?.forEach { meta[it.uri] = it; this.meta[it.uri] = it }
        }
        val hidden = hideExplicit()
        return tracks.filter { meta[it]?.mixable(hidden) != false }.map { uri ->
            val t = meta[uri]
            DjPoolTrack(uri, t?.name.orEmpty(), t?.artists?.firstOrNull()?.name.orEmpty(), uri in local)
        }
    }

    private suspend fun radioPool(seed: String, local: Set<String>): List<DjPoolTrack> {
        val radio = runCatching { graph.rpc.callOffMain<Radio>("catalog.radio", rpcArgs { put("uri", seed) }) }.getOrNull()
            ?: return emptyList()
        val uris = radio.contextUri?.let { runCatching { graph.catalog.playlistItemUris(it) }.getOrNull() } ?: radio.trackUris
        return named(uris.take(MAX_POOL), local)
    }

    /** The songs Vibe DJ may pick from. Offline it keeps only downloaded songs. */
    private suspend fun buildPool(source: DjSource): List<DjPoolTrack> {
        val hidden = hideExplicit()
        val stored = downloaded(hidden)
        val local = stored.keys
        val snap = graph.events.playback.value
        val offline = snap.offline || !graph.engine.isOnline.value
        val queue = (listOfNotNull(snap.track) + snap.nextTracks).filter { !it.isEpisode && (it == snap.track || !(hidden && it.explicit)) }
        val picks = _picks.value[source.id].orEmpty()
        val uris: List<String> = when (source) {
            DjSource.DOWNLOADS -> if (picks.isEmpty()) local.toList() else picked(picks, true).filter { it in local }
            DjSource.QUEUE -> queue.map { it.uri }
            DjSource.RADIO -> if (offline) local.toList() else return radioPool(snap.track?.uri ?: return emptyList(), local)
            DjSource.CONTEXT -> if (picks.isNotEmpty()) picked(picks, offline) else {
                val ctx = snap.context
                val all = when {
                    // Offline: a downloaded playlist or album's own songs, in its order (Liked Songs too).
                    offline -> ctx?.uri?.let { uri ->
                        val dao = graph.database.collections()
                        (dao.get(uri) ?: dao.getAll().firstOrNull { uri.endsWith(":collection") && it.type == CollectionType.LIKED_SONGS.wire })
                            ?.let { c -> runCatching { json.decodeFromString<List<String>>(c.itemUrisJson) }.getOrNull() }
                    }
                    ctx?.type == ContextType.PLAYLIST -> runCatching { graph.catalog.playlistItemUris(ctx.uri) }.getOrNull()
                    // "This album": its songs, topped up with similar ones (an album is short).
                    ctx?.type == ContextType.ALBUM -> runCatching {
                        graph.rpc.callOffMain<com.taehagen.spotifygood.model.Album>("catalog.album", rpcArgs { put("uri", ctx.uri) }).tracks.map { it.uri }
                    }.getOrNull()
                    else -> null
                }
                // A short (or unresolved) context is topped up with songs Spotify matches to the
                // playing one — but only when the user has asked for it. By default Vibe DJ stays
                // within the chosen playlist or album and pulls in nothing from elsewhere.
                if (!offline && _fillContext.value && (all == null || all.size < MIN_CONTEXT_POOL)) {
                    val seed = snap.track?.uri ?: return emptyList()
                    val radio = radioPool(seed, local)
                    val own = named(all.orEmpty(), local)
                    return (own + radio).distinctBy { it.uri }.take(MAX_POOL)
                }
                all ?: (snap.prevTracks.map { it.uri } + queue.map { it.uri })
            }
        }
        val chosen = (if (offline) uris.filter { it in local } else uris).take(MAX_POOL)
        if (offline) return chosen.map { DjPoolTrack(it, stored[it]?.name.orEmpty(), stored[it]?.artists?.firstOrNull()?.name.orEmpty(), true) }
        // Names for the queue's songs are already known.
        val known = queue.associateBy { it.uri }
        val missing = chosen.filter { it !in known }
        val named = named(missing, local).associateBy { it.uri }
        return chosen.mapNotNull { uri ->
            known[uri]?.let { DjPoolTrack(uri, it.name.orEmpty(), it.artists.firstOrNull()?.name.orEmpty(), uri in local) } ?: named[uri]
        }
    }

    private fun scheduleBackgroundAnalysis() {
        val wm = WorkManager.getInstance(graph.app)
        if (!_analyzeDownloads.value) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<VibeDjAnalysisWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true).setRequiresStorageNotLow(true).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    companion object {
        // v2: new defaults (no key lock, no cuts, longer blends) replace the first ones.
        private const val KEY_PREFS = "prefs2"
        private const val KEY_SOURCE = "source"
        private const val KEY_PICKS = "picks"
        /** Below this many songs, the context is topped up with Spotify radio. */
        private const val MIN_CONTEXT_POOL = 25
        private const val KEY_BACKGROUND = "analyzeDownloads"
        private const val KEY_FILL_CONTEXT = "fillContext"
        private const val WORK_NAME = "vibedj-analysis"
        private const val MAX_POOL = 400
    }
}
