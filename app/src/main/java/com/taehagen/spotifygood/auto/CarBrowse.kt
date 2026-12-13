package com.taehagen.spotifygood.auto

import androidx.annotation.OptIn
import android.support.v4.media.session.MediaSessionCompat
import androidx.car.app.media.MediaPlaybackManager
import android.content.ComponentName
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridSection
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.RowSection
import androidx.car.app.model.Section
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.model.Tab
import androidx.car.app.model.TabContents
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.SessionToken
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.taehagen.spotifygood.R
import com.taehagen.spotifygood.playback.LibraryTree
import com.taehagen.spotifygood.playback.PlaybackService
import java.util.concurrent.Executors

/**
 * The car session's browser of our media library (one for all its screens): the same tree Android
 * Auto's own media screens showed. Screens listen for what they draw.
 */
internal class CarLibrary(private val context: CarContext, owner: LifecycleOwner) {
    var browser: MediaBrowser? = null
        private set
    /** What's playing from ("Liked Songs", the playlist, album or artist): the session's queue title. */
    val playingFrom: String? get() = browser?.playlistMetadata?.title?.toString()?.takeIf { it.isNotBlank() }
    private val loader = Executors.newSingleThreadExecutor()
    private val onReady = mutableListOf<() -> Unit>()
    private val playerListeners = mutableSetOf<() -> Unit>()
    private val childListeners = mutableMapOf<String, MutableSet<() -> Unit>>()
    private val searches = mutableMapOf<String, (Int) -> Unit>()

    private val listener = object : MediaBrowser.Listener {
        override fun onChildrenChanged(browser: MediaBrowser, parentId: String, itemCount: Int, params: LibraryParams?) {
            childListeners[parentId]?.toList()?.forEach { it() }
        }

        override fun onSearchResultChanged(browser: MediaBrowser, query: String, itemCount: Int, params: LibraryParams?) {
            searches.remove(query)?.invoke(itemCount)
        }
    }

    init {
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
                // Our own hint: the service stages the last session, as for Android Auto's browser.
                val hints = Bundle().apply { putBoolean(PlaybackService.HINT_CAR, true) }
                val future = MediaBrowser.Builder(context, token).setConnectionHints(hints).setListener(listener).buildAsync()
                future.addListener({
                    val b = runCatching { future.get() }.onFailure { Log.w(TAG, "No media session", it) }.getOrNull() ?: return@addListener
                    if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return@addListener b.release()
                    browser = b
                    b.addListener(object : Player.Listener {
                        override fun onEvents(player: Player, events: Player.Events) {
                            if (events.containsAny(
                                    Player.EVENT_PLAYLIST_METADATA_CHANGED, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                                    Player.EVENT_MEDIA_METADATA_CHANGED,
                                )
                            ) {
                                sendToken()
                                loadCover()
                                playerListeners.toList().forEach { it() }
                            }
                        }
                    })
                    sendToken()
                    loadCover()
                    onReady.toList().forEach { it() }
                    onReady.clear()
                    playerListeners.toList().forEach { it() }
                }, ContextCompat.getMainExecutor(context))
            }

            override fun onDestroy(owner: LifecycleOwner) {
                browser?.release()
                browser = null
                loader.shutdown()
            }
        })
    }

    var tokenSent = false
        private set

    /** Our media session for the host: its Now Playing button (the cover) and playback controls draw from it. */
    @OptIn(ExperimentalCarApi::class)
    fun sendToken() {
        if (tokenSent || context.carAppApiLevel < 8) return
        val token = PlaybackService.platformToken ?: return
        runCatching {
            context.getCarService(MediaPlaybackManager::class.java).registerMediaPlaybackToken(MediaSessionCompat.Token.fromToken(token))
        }.onSuccess { tokenSent = true }.onFailure {
            Log.w(TAG, "Media token not accepted", it)
            com.taehagen.spotifygood.diagnostics.DiagnosticLogs.record(com.taehagen.spotifygood.diagnostics.DiagnosticLogs.Level.WARN, "car", "token_refused", it.javaClass.simpleName)
        }
    }

    /** The playing song's cover, for our own Now Playing. */
    var cover: Bitmap? = null
        private set
    private var coverUri: Uri? = null

    private fun loadCover() {
        val uri = browser?.mediaMetadata?.artworkUri
        if (uri == coverUri) return
        coverUri = uri
        if (uri?.scheme != ContentResolver.SCHEME_CONTENT) {
            cover = null
            return
        }
        loader.execute {
            val image = runCatching { context.contentResolver.openInputStream(uri)?.use(BitmapFactory::decodeStream) }
                .onFailure { Log.w(TAG, "Cover not loaded", it) }.getOrNull()
            ContextCompat.getMainExecutor(context).execute {
                if (coverUri != uri) return@execute
                cover = image
                playerListeners.toList().forEach { it() }
            }
        }
    }

    private fun whenReady(block: (MediaBrowser) -> Unit) {
        browser?.let(block) ?: onReady.add { browser?.let(block) }
    }

    /** Calls [onChange] when the song, queue or playing context changes, while [screen] lives. */
    fun watchPlayer(screen: Screen, onChange: () -> Unit) {
        playerListeners += onChange
        screen.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                playerListeners -= onChange
            }
        })
    }

    /** Calls [onChange] when the children of [parentId] change, while [screen] lives. */
    fun watchChildren(screen: Screen, parentId: String, onChange: () -> Unit) {
        childListeners.getOrPut(parentId) { mutableSetOf() } += onChange
        whenReady { it.subscribe(parentId, null) }
        screen.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                val left = childListeners[parentId]?.apply { remove(onChange) }
                if (left.isNullOrEmpty()) {
                    childListeners -= parentId
                    browser?.unsubscribe(parentId)
                }
            }
        })
    }

    /** The first [limit] children of [parentId], or null when they can't be loaded now. */
    fun children(parentId: String, limit: Int, onResult: (List<MediaItem>?) -> Unit) = whenReady { b ->
        listen(b.getChildren(parentId, 0, limit, null), onResult)
    }

    fun search(query: String, limit: Int, onResult: (List<MediaItem>?) -> Unit) = whenReady { b ->
        searches.clear()
        searches[query] = { count ->
            if (count == 0) onResult(emptyList()) else listen(b.getSearchResult(query, 0, limit, null), onResult)
        }
        b.search(query, null)
    }

    private fun listen(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>, onResult: (List<MediaItem>?) -> Unit) {
        future.addListener({
            val result = runCatching { future.get() }.getOrNull()
            onResult(result?.value?.takeIf { result.resultCode == LibraryResult.RESULT_SUCCESS })
        }, ContextCompat.getMainExecutor(context))
    }

    /** Plays [item] as a tap in Android Auto's own lists does (the service resolves its media id). */
    fun play(item: MediaItem) {
        val b = browser ?: return
        b.setMediaItem(item)
        b.prepare()
        b.play()
    }
}

private fun CarContext.listLimit(): Int =
    runCatching { getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST) }.getOrDefault(25)

private fun CarContext.resIcon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(this, res)).build()

/** A cover or a tab icon: our artwork provider's `content://`, or one of our own drawables. */
private fun CarContext.icon(uri: Uri?): CarIcon? = when (uri?.scheme) {
    ContentResolver.SCHEME_CONTENT -> CarIcon.Builder(IconCompat.createWithContentUri(uri)).build()
    ContentResolver.SCHEME_ANDROID_RESOURCE -> uri.lastPathSegment?.toIntOrNull()?.let { resIcon(it) }
    else -> null
}

/** To Now Playing, going back to it when it's already open below. */
internal fun ScreenManager.showNowPlaying(context: CarContext, library: CarLibrary) {
    if (top is NowPlayingScreen) return
    if (screenStack.any { it is NowPlayingScreen }) popTo(NowPlayingScreen.MARKER) else push(NowPlayingScreen(context, library))
}

/** A folder's rows: loaded once, again when the service says they changed. */
private class Rows(private val screen: Screen, private val library: CarLibrary, val parentId: String) {
    var items: List<MediaItem>? = null
        private set
    var failed = false
        private set

    init {
        library.watchChildren(screen, parentId) { load() }
        load()
    }

    fun load() = library.children(parentId, screen.carContext.listLimit()) { result ->
        failed = result == null && items == null
        if (result != null) items = result
        screen.invalidate()
    }
}

@OptIn(ExperimentalCarApi::class)
private abstract class BrowseScreen(context: CarContext, val library: CarLibrary) : Screen(context) {
    private val context: CarContext get() = carContext

    fun open(item: MediaItem) {
        val meta = item.mediaMetadata
        // An album or playlist opens its songs; a song plays.
        if (meta.isBrowsable == true) {
            screenManager.push(FolderScreen(context, library, item.mediaId, meta.title?.toString().orEmpty()))
            return
        }
        library.play(item)
        if (!LibraryTree.isPauseId(item.mediaId) && !item.mediaId.startsWith(LibraryTree.ADD_TO_PREFIX)) {
            screenManager.showNowPlaying(context, library)
        }
    }

    fun row(item: MediaItem): Row {
        val meta = item.mediaMetadata
        val builder = Row.Builder().setTitle(meta.title?.toString()?.takeIf { it.isNotBlank() } ?: " ")
        (meta.subtitle ?: meta.artist)?.toString()?.takeIf { it.isNotBlank() }?.let(builder::addText)
        context.icon(meta.artworkUri)?.let {
            val own = meta.artworkUri?.scheme == ContentResolver.SCHEME_ANDROID_RESOURCE
            builder.setImage(it, if (own) Row.IMAGE_TYPE_ICON else Row.IMAGE_TYPE_LARGE)
        }
        if (meta.isBrowsable == true) builder.setBrowsable(true)
        return builder.setOnClickListener { open(item) }.build()
    }

    /** [items] in their groups ("Recently played", "Songs"): covers as a grid, the rest as rows. */
    private fun sections(items: List<MediaItem>): List<Section<*>> {
        val groups = mutableListOf<Pair<String?, MutableList<MediaItem>>>()
        items.forEach { item ->
            val title = item.mediaMetadata.extras?.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE)?.takeIf { it.isNotBlank() }
            val last = groups.lastOrNull()
            if (last != null && last.first == title) last.second += item else groups += title to mutableListOf(item)
        }
        return groups.map { (title, of) ->
            val covers = of.all { it.mediaMetadata.isBrowsable == true } &&
                of.count { it.mediaMetadata.artworkUri?.scheme == ContentResolver.SCHEME_CONTENT } * 2 > of.size
            if (covers) {
                GridSection.Builder().setItemSize(GridSection.ITEM_SIZE_LARGE).setTitle(title).setItems(of.map(::tile)).build()
            } else {
                RowSection.Builder().setTitle(title).setItems(of.map(::row)).build()
            }
        }
    }

    /** A cover and its name, as Spotify's Home draws them. */
    private fun tile(item: MediaItem): GridItem {
        val meta = item.mediaMetadata
        val builder = GridItem.Builder().setTitle(meta.title?.toString()?.takeIf { it.isNotBlank() } ?: " ")
            .setImage(context.icon(meta.artworkUri) ?: context.resIcon(R.drawable.pb_ic_auto_library), GridItem.IMAGE_TYPE_LARGE)
        (meta.subtitle ?: meta.artist)?.toString()?.takeIf { it.isNotBlank() }?.let(builder::setText)
        return builder.setOnClickListener { open(item) }.build()
    }

    /** Floating buttons, as Spotify's: Now Playing (the playing song's cover, at the bottom) and Search. */
    private fun floating(): List<Action> = buildList {
        // Newer hosts add their own Now Playing button (filled with the cover, from [CarLibrary.sendToken]).
        if (playing && context.carAppApiLevel < 9) {
            add(Action.Builder(Action.MEDIA_PLAYBACK).setOnClickListener { screenManager.showNowPlaying(context, library) }.build())
        }
        add(
            Action.Builder().setIcon(context.resIcon(R.drawable.pb_ic_auto_browse)).setBackgroundColor(BUTTON)
                .setOnClickListener { screenManager.push(SearchScreen(context, library)) }.build(),
        )
    }

    fun content(rows: Rows, header: Header? = null): Template {
        wasPlaying = playing
        val template = SectionedItemTemplate.Builder()
        header?.let(template::setHeader)
        val items = rows.items
        if (items == null && !rows.failed) return template.setLoading(true).build()
        if (items.isNullOrEmpty()) {
            template.addSection(RowSection.Builder().setNoItemsMessage(if (items == null) "Can't load this right now" else "Nothing here yet").build())
        } else {
            sections(items).forEach(template::addSection)
        }
        floating().forEach(template::addAction)
        return template.build()
    }


    /** Redraws the Now Playing button when its cover changes. */
    fun watchCover() = library.watchPlayer(this) { if (playing != wasPlaying) invalidate() }

    private var wasPlaying = false
    private val playing: Boolean get() = (library.browser?.mediaItemCount ?: 0) > 0
}

/** Home: the tree's tabs (Home, Library, Downloads, Browse). */
internal fun carHomeScreen(context: CarContext, library: CarLibrary): Screen = TabsScreen(context, library)

@OptIn(ExperimentalCarApi::class)
private class TabsScreen(context: CarContext, library: CarLibrary) : BrowseScreen(context, library) {
    private val root = Rows(this, library, LibraryTree.ROOT)
    private val tabs = mutableMapOf<String, Rows>()
    private var active: String? = null

    init {
        watchCover()
    }

    override fun onGetTemplate(): Template {
        val entries = root.items?.filter { carContext.icon(it.mediaMetadata.artworkUri) != null }?.take(4).orEmpty()
        val app = carContext.getString(R.string.app_name)
        if (entries.size < 2) {
            val header = Header.Builder().setTitle(app).setStartHeaderAction(Action.APP_ICON).build()
            if (!root.failed) return ListTemplate.Builder().setHeader(header).setLoading(true).build()
            return MessageTemplate.Builder("Can't load your library. Open $app on your phone.")
                .setHeader(header)
                .addAction(Action.Builder().setTitle("Try again").setOnClickListener { root.load() }.build())
                .build()
        }
        val shown = entries.firstOrNull { it.mediaId == active }?.mediaId ?: entries.first().mediaId
        active = shown
        val rows = tabs.getOrPut(shown) { Rows(this, library, shown) }
        val template = TabTemplate.Builder(object : TabTemplate.TabCallback {
            override fun onTabSelected(tabContentId: String) {
                active = tabContentId
                invalidate()
            }
        }).setHeaderAction(Action.APP_ICON).setTabContents(TabContents.Builder(content(rows)).build()).setActiveTabContentId(shown)
        entries.forEach {
            template.addTab(
                Tab.Builder().setContentId(it.mediaId).setTitle(it.mediaMetadata.title?.toString() ?: app)
                    .setIcon(requireNotNull(carContext.icon(it.mediaMetadata.artworkUri))).build(),
            )
        }
        return template.build()
    }
}

/** A folder, playlist, album or artist: its rows (its Play / Pause and Shuffle rows first). */
private class FolderScreen(context: CarContext, library: CarLibrary, id: String, private val title: String) : BrowseScreen(context, library) {
    private val rows = Rows(this, library, id)

    init {
        watchCover()
    }

    override fun onGetTemplate(): Template = content(
        rows,
        Header.Builder().setTitle(title.ifBlank { carContext.getString(R.string.app_name) }).setStartHeaderAction(Action.BACK).build(),
    )
}

private class SearchScreen(context: CarContext, library: CarLibrary) : BrowseScreen(context, library) {
    private var results: List<MediaItem>? = emptyList()
    private var query = ""

    private fun run(text: String) {
        val wanted = text.trim()
        if (wanted == query) return
        query = wanted
        if (wanted.length < 2) {
            results = emptyList()
            return invalidate()
        }
        results = null
        invalidate()
        library.search(wanted, carContext.listLimit()) { found ->
            if (query == wanted) {
                results = found.orEmpty()
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val template = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchSubmitted(searchText: String) = run(searchText)
        }).setHeaderAction(Action.BACK).setSearchHint("What do you want to play?")
        val found = results
        if (found == null) {
            template.setLoading(true)
        } else {
            template.setItemList(
                ItemList.Builder().setNoItemsMessage(if (query.isBlank()) "Search songs, artists and playlists" else "No results for \"$query\"")
                    .apply { found.forEach { addItem(row(it)) } }.build(),
            )
        }
        return template.build()
    }
}

/** The floating buttons' dark gray (a floating button must name a color). */
private val BUTTON = CarColor.createCustom(0xFF3C3C3C.toInt(), 0xFF3C3C3C.toInt())

private const val TAG = "CarBrowse"
