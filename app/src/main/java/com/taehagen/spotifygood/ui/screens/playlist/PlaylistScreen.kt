package com.taehagen.spotifygood.ui.screens.playlist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.taehagen.spotifygood.data.callOffMain
import com.taehagen.spotifygood.R
import com.taehagen.spotifygood.model.transitionInto
import com.taehagen.spotifygood.model.MixTransition
import com.taehagen.spotifygood.model.Playlist
import com.taehagen.spotifygood.model.PlaylistItem
import com.taehagen.spotifygood.model.PlaylistOwner
import com.taehagen.spotifygood.model.best
import com.taehagen.spotifygood.ui.appViewModel
import com.taehagen.spotifygood.data.MOSAIC_SCAN
import com.taehagen.spotifygood.data.MOSAIC_TILES
import com.taehagen.spotifygood.data.mosaicCovers
import com.taehagen.spotifygood.ui.components.DetailHeader
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import com.taehagen.spotifygood.ui.components.EmptyState
import com.taehagen.spotifygood.ui.components.EpisodeRow
import com.taehagen.spotifygood.ui.components.FastScroller
import com.taehagen.spotifygood.ui.components.PlaceholderTrackRow
import com.taehagen.spotifygood.ui.components.VisibleRowsEffect
import com.taehagen.spotifygood.ui.components.fastScrollDate
import com.taehagen.spotifygood.ui.components.fastScrollLetter
import com.taehagen.spotifygood.ui.components.fastScrollPosition
import com.taehagen.spotifygood.ui.components.rememberFastScrollDatePattern
import com.taehagen.spotifygood.ui.components.PartialContentNotice
import com.taehagen.spotifygood.ui.components.PlayFab
import com.taehagen.spotifygood.ui.components.TrackRow
import com.taehagen.spotifygood.ui.navigation.AppNavigator
import com.taehagen.spotifygood.ui.navigation.LocalAppNavigator
import com.taehagen.spotifygood.ui.navigation.MainNavigator
import com.taehagen.spotifygood.ui.navigation.MediaActionTarget
import com.taehagen.spotifygood.ui.navigation.PageBackHandler
import com.taehagen.spotifygood.ui.navigation.Route
import com.taehagen.spotifygood.ui.screens.album.AddedButton
import com.taehagen.spotifygood.ui.screens.album.CollectionDownloadButton
import com.taehagen.spotifygood.ui.screens.album.DetailActionRow
import com.taehagen.spotifygood.ui.screens.album.DetailScaffold
import com.taehagen.spotifygood.ui.screens.album.DownloadedCopyNotice
import com.taehagen.spotifygood.ui.screens.album.ExpandableText
import com.taehagen.spotifygood.ui.screens.album.HeaderMetaText
import com.taehagen.spotifygood.ui.screens.library.TrackSortButton
import com.taehagen.spotifygood.ui.screens.library.TrackSort
import com.taehagen.spotifygood.ui.screens.library.sortKey
import com.taehagen.spotifygood.ui.screens.library.LoadingAllProgress
import com.taehagen.spotifygood.ui.screens.album.LoadStateContent
import com.taehagen.spotifygood.ui.screens.album.MoreButton
import com.taehagen.spotifygood.ui.screens.album.PeopleLine
import com.taehagen.spotifygood.ui.screens.album.Person
import com.taehagen.spotifygood.ui.screens.album.PagingFooter
import com.taehagen.spotifygood.ui.screens.album.ShuffleButton
import com.taehagen.spotifygood.ui.screens.album.canStartNow
import com.taehagen.spotifygood.ui.screens.album.dataOrNull
import com.taehagen.spotifygood.ui.screens.album.detailTopInset
import com.taehagen.spotifygood.ui.screens.album.isRefreshing
import com.taehagen.spotifygood.ui.screens.album.rememberRichText
import com.taehagen.spotifygood.ui.screens.album.songsAndDuration

@Composable
fun PlaylistScreen(uri: String, contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val viewModel = appViewModel(key = uri) { graph -> PlaylistViewModel(graph, uri) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val navigator = LocalAppNavigator.current
    val listState = rememberLazyListState()
    val showTitle by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    var query by rememberSaveable { mutableStateOf("") }
    var showAddSongs by rememberSaveable { mutableStateOf(false) }
    var showEditDetails by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val data = state.load.dataOrNull()

    // The query survives process death (saveable) but a recreated ViewModel starts unfiltered.
    LaunchedEffect(viewModel) { if (query.isNotEmpty()) viewModel.setFilter(query) }
    // Changes made elsewhere show while the page is on screen (and are checked for when it starts).
    LifecycleStartEffect(viewModel) {
        viewModel.onScreenStarted()
        onStopOrDispose { viewModel.onScreenStopped() }
    }
    LaunchedEffect(viewModel, navigator) {
        viewModel.events.collect { event ->
            when (event) {
                // The "deleted" message comes from the ViewModel (also when the page is gone).
                PlaylistEvent.Deleted -> if (navigator is MainNavigator) navigator.leavePlaylist(uri) else navigator.back()
            }
        }
    }
    val exitEditMode = {
        viewModel.setEditMode(false)
    }
    PageBackHandler(enabled = state.editMode, onBack = exitEditMode)
    val actions = remember(viewModel) {
        PlaylistActions(
            onPlay = viewModel::playContext,
            onShuffle = viewModel::shuffleContext,
            onRetryPartial = viewModel::retryPartial,
            onRetry = viewModel::retry,
            onTransitionSaved = viewModel::transitionSaved,
            onReordered = viewModel::reordered,
            onSort = viewModel::setSort,
            onToggleFollow = viewModel::toggleFollow,
            onDownload = viewModel::download,
            onRemoveDownload = { viewModel.removeCollectionDownload() },
            onPlayItem = viewModel::playItem,
            onRetryPage = viewModel::retryPage,
            onAddSongs = { showAddSongs = true },
            onEditDetails = { showEditDetails = true },
            onEdit = { viewModel.setEditMode(true) },
            onDelete = { confirmDelete = true },
            onSetPublic = viewModel::setPublic,
            onSetCollaborative = viewModel::setCollaborative,
            onRemoveItem = viewModel::removeItem,
            onMoveItem = viewModel::moveItem,
            onDragStart = viewModel::beginDrag,
            onDragMove = viewModel::previewMove,
            onDragEnd = viewModel::endDrag,
            onRowsVisible = viewModel::onRowsVisible,
            onRowsHidden = viewModel::onRowsHidden,
        )
    }

    DetailScaffold(
        title = data?.meta?.name.orEmpty(),
        showTitle = showTitle || state.editMode,
        onBack = { if (state.editMode) exitEditMode() else navigator.back() },
        refreshing = state.load.isRefreshing,
        modifier = modifier,
        actions = {
            when {
                state.editMode -> TextButton(onClick = exitEditMode) {
                    Text(stringResource(R.string.detail_done), fontWeight = FontWeight.Bold)
                }
                // Rows from the download are read-only (setEditMode refuses them).
                data?.meta?.canEdit == true && !data.downloadedCopy -> IconButton(
                    onClick = {
                        query = ""
                        viewModel.setEditMode(true)
                    },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color.Black.copy(alpha = if (showTitle) 0f else 0.4f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.detail_edit_playlist))
                }
            }
        },
    ) {
        LoadStateContent(state.load, offline = state.offline, onRetry = viewModel::retry) { playlist ->
            PlaylistList(
                uri = uri,
                playlist = playlist,
                state = state,
                query = query,
                onQueryChange = {
                    query = it
                    viewModel.setFilter(it)
                },
                listState = listState,
                contentPadding = contentPadding,
                navigator = navigator,
                actions = actions,
            )
        }
    }

    if (showAddSongs) {
        val addState by viewModel.addSongs.collectAsStateWithLifecycle()
        AddSongsSheet(
            state = addState,
            onQueryChange = viewModel::setAddQuery,
            onAdd = { viewModel.addTracks(listOf(it)) },
            onDismiss = {
                showAddSongs = false
                viewModel.setAddQuery("")
            },
        )
    }
    if (showEditDetails && data != null) {
        EditDetailsDialog(
            initialName = data.meta.name,
            initialDescription = data.description.text,
            onSave = { name, description ->
                showEditDetails = false
                viewModel.updateDetails(name, description)
            },
            onDismiss = { showEditDetails = false },
        )
    }
    if (confirmDelete && data != null) {
        DeletePlaylistDialog(
            name = data.meta.name,
            onConfirm = {
                confirmDelete = false
                viewModel.delete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** Callbacks of the playlist page (stable holder to keep parameter lists short). */
private class PlaylistActions(
    val onPlay: () -> Unit,
    val onShuffle: () -> Unit,
    val onRetryPartial: () -> Unit,
    /** Fetches the playlist again (e.g. to replace the downloaded copy). */
    val onRetry: () -> Unit,
    val onTransitionSaved: (String?, MixTransition?) -> Unit,
    val onReordered: () -> Unit,
    val onSort: (TrackSort) -> Unit,
    val onToggleFollow: () -> Unit,
    val onDownload: () -> Unit,
    val onRemoveDownload: () -> Unit,
    val onPlayItem: (VisibleRow) -> Unit,
    val onRetryPage: () -> Unit,
    val onAddSongs: () -> Unit,
    val onEditDetails: () -> Unit,
    val onEdit: () -> Unit,
    val onDelete: () -> Unit,
    val onSetPublic: (Boolean) -> Unit,
    val onSetCollaborative: (Boolean) -> Unit,
    val onRemoveItem: (String) -> Unit,
    val onMoveItem: (Int, Int) -> Unit,
    val onDragStart: () -> Unit,
    val onDragMove: (Int, Int) -> Unit,
    val onDragEnd: (Int, Int) -> Unit,
    /** Rows on screen (positions in the shown list): the next page or windows load for them. */
    val onRowsVisible: (Int, Int) -> Unit,
    /** The list left the screen: window loads stop. */
    val onRowsHidden: () -> Unit,
)

@Composable
private fun PlaylistList(
    uri: String,
    playlist: PlaylistData,
    state: PlaylistUiState,
    query: String,
    onQueryChange: (String) -> Unit,
    listState: LazyListState,
    contentPadding: PaddingValues,
    navigator: AppNavigator,
    actions: PlaylistActions,
) {
    val meta = playlist.meta
    val rows = state.list.rows
    val currentRows by rememberUpdatedState(playlist.rows)
    val reorderState = rememberReorderState(
        listState = listState,
        indexOfKey = { key -> currentRows.indexOfFirst { it.key == key }.takeIf { it >= 0 } },
        onStart = actions.onDragStart,
        onMove = actions.onDragMove,
        onEnd = actions.onDragEnd,
        edgeTop = detailTopInset(),
        edgeBottom = contentPadding.calculateBottomPadding() +
            WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
    )

    // Lazy items before the rows (header, notices, filter) and the rows: the loaded ones, then
    // placeholders to the end of the playlist, loaded by window as they come on screen.
    val headerItems = 1 +
        (if (playlist.downloadedCopy) 1 else 0) +
        (if (playlist.partial && !state.editMode) 1 else 0) +
        (if (!state.editMode && playlist.total > 0) 1 else 0)
    val placeholders = playlistPlaceholders(playlist, rows.size, state.list, state.editMode, state.offline)
    val rowCount = rows.size + placeholders
    VisibleRowsEffect(listState, contentStart = headerItems, contentCount = rowCount, onHidden = actions.onRowsHidden, onVisible = actions.onRowsVisible)
    val datePattern = rememberFastScrollDatePattern()
    val shownSort = if (state.list.sortActive) state.sort else TrackSort.CUSTOM
    val windows = state.windows
    val loadedRows = playlist.rows
    // Past the shown rows (own order only) the loaded rows may be ahead of them for a frame.
    val rowAt: (Int) -> PlaylistRow? = { index -> rows.getOrNull(index)?.row ?: loadedRows.getOrNull(index) ?: windows[index] }
    val label: (Int) -> String? = remember(rows, loadedRows, windows, shownSort, rowCount, datePattern) {
        { index -> playlistScrollLabel(rowAt(index)?.item, index, rowCount, shownSort, datePattern) }
    }

    // An owned playlist's "Recommended Songs"; a mixed playlist's BPM and key on every song.
    val graph = com.taehagen.spotifygood.ui.components.rememberAppGraph()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val owned = meta.isOwnedByMe && !playlist.downloadedCopy && !state.editMode
    val recommended = remember(uri) { RecommendedSongsState(graph, uri) }
    val trackUris = loadedRows.mapNotNull { it.item.track?.uri }
    androidx.compose.runtime.LaunchedEffect(uri, owned, loadedRows.isNotEmpty()) { if (owned) recommended.load(meta.name, trackUris) }
    val attrs = rememberAudioAttributes(graph, trackUris + recommended.songs.map { it.uri }, meta.mixed)
    var editingTransition by remember { mutableStateOf<TransitionPair?>(null) }
    var smartReorder by remember { mutableStateOf(false) }
    editingTransition?.let { pair ->
        TransitionEditor(
            pair = pair,
            onDismiss = { editingTransition = null },
            onSaved = { actions.onTransitionSaved(pair.a.uid, it) },
            onAddToPlaylist = { uris -> navigator.addToPlaylist(uris, uri) },
        )
    }
    if (smartReorder) {
        SmartReorderFlow(uri, loadedRows.map { it.item }, attrs) { applied ->
            smartReorder = false
            if (applied) actions.onReordered()
        }
    }
    var showNotes by androidx.compose.runtime.saveable.rememberSaveable(uri) { androidx.compose.runtime.mutableStateOf(true) }
    val changes = rememberPlaylistChanges(graph, uri, actions.onRetry)
    // "Video": the app-wide switch to music videos (as Spotify's chip); covers become video thumbnails.
    val videoOn by com.taehagen.spotifygood.ui.screens.video.NowPlayingVideo.enabled.collectAsStateWithLifecycle()
    // Rows loaded by window count too, so scrolling a long playlist finds its videos.
    val videoUris = remember(trackUris, windows) { trackUris + windows.pages.values.flatten().mapNotNull { it.item.track?.uri } }
    val thumbs = rememberVideoThumbs(graph, videoUris, videoOn)
    // "Select": checked rows (row key → item URI, in the order checked).
    var selecting by rememberSaveable(uri) { mutableStateOf(false) }
    var selected by remember(uri) { mutableStateOf<Map<String, String>>(emptyMap()) }
    val endSelection = {
        selecting = false
        selected = emptyMap()
    }
    PageBackHandler(enabled = selecting, onBack = endSelection)
    androidx.compose.runtime.LaunchedEffect(state.editMode) { if (state.editMode) endSelection() }
    val toggleSelect: (PlaylistRow) -> Unit = { row ->
        val itemUri = row.item.uri
        if (itemUri != null) selected = if (row.key in selected) selected - row.key else selected + (row.key to itemUri)
    }
    val rowSelection: (PlaylistRow) -> RowSelection = { row ->
        RowSelection(
            selecting = selecting,
            selected = row.key in selected,
            onToggle = { toggleSelect(row) },
            artworkUrl = row.item.uri?.let { thumbs[it] },
        )
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item(key = "header", contentType = "header") {
                Column {
                    PlaylistHeader(playlist, state, navigator, actions, changes, onSmartReorder = { smartReorder = true })
                    val prompt = meta.prompt
                    if (prompt != null && !state.editMode) {
                        PromptedPlaylistBar(prompt, meta.mixed, meta.canEdit && !playlist.downloadedCopy, showNotes,
                            onToggleNotes = { showNotes = !showNotes }, changes = changes,
                            onAdd = actions.onAddSongs, onEdit = actions.onEdit, onDetails = actions.onEditDetails)
                    }
                    if (!state.editMode && playlist.total > 0) {
                        PlaylistViewRow(
                            videoOn = videoOn,
                            selecting = selecting,
                            onVideo = {
                                val v = com.taehagen.spotifygood.ui.screens.video.NowPlayingVideo
                                v.set(v.enabled, "videoOn", !videoOn)
                            },
                            onSelect = { if (selecting) endSelection() else selecting = true },
                            // Any playlist can be mixed (smooth transitions), like Spotify's "Mix".
                            mix = if (!playlist.downloadedCopy && prompt == null) { { MixChip(meta.mixed, changes) } } else null,
                        )
                    } else if (!state.editMode && !playlist.downloadedCopy && prompt == null) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { MixChip(meta.mixed, changes) }
                    }
                }
            }
            if (playlist.downloadedCopy) {
                item(key = "downloaded", contentType = "notice") {
                    DownloadedCopyNotice(
                        stringResource(R.string.detail_showing_downloaded_tracks),
                        onRetry = actions.onRetry.takeUnless { state.offline },
                    )
                }
            }
            if (playlist.partial && !state.editMode) {
                // Some rows are placeholders (their metadata failed right now).
                item(key = "partial", contentType = "notice") { PartialContentNotice(onRetry = actions.onRetryPartial) }
            }
            if (!state.editMode && playlist.total > 0) {
                item(key = "filter", contentType = "filter") {
                    Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SearchField(
                                value = query,
                                onValueChange = onQueryChange,
                                placeholder = stringResource(R.string.detail_find_in_playlist),
                                modifier = Modifier.weight(1f),
                            )
                            TrackSortButton(sort = state.sort, options = TrackSort.PLAYLIST, onSort = actions.onSort)
                        }
                        if (state.paging.loadingAll) {
                            LoadingAllProgress(
                                loaded = playlist.rows.size,
                                total = playlist.total,
                                modifier = Modifier.padding(top = 8.dp, end = 12.dp),
                            )
                        }
                    }
                }
            }
            items(
                rows,
                key = { it.row.key },
                contentType = { if (it.row.item.episode != null) "episode" else "track" },
            ) { visible ->
                // Video mode lists only the songs with a music video, as Spotify does.
                if (videoOn && !state.editMode && visible.row.item.uri !in thumbs) return@items
                if (state.editMode) {
                    val dragging = reorderState.draggingKey == visible.row.key
                    val mixedRow = meta.mixed && visible.row.item.track != null
                    EditableRow(
                        row = visible,
                        count = playlist.rows.size,
                        reorderState = reorderState,
                        onRemove = { actions.onRemoveItem(visible.row.key) },
                        onMove = actions.onMoveItem,
                        trailing = if (mixedRow) { { BpmKeyBadge(attrs[visible.row.item.uri], visible.row.item.track?.durationMs) } } else null,
                        below = if (mixedRow && visible.index < playlist.rows.size - 1) { { TransitionChip(visible.row.item.transitionInto(playlist.rows.getOrNull(visible.index + 1)?.item), onClick = null) } } else null,
                        modifier = Modifier
                            // The dragged item follows the finger; everything else animates into place.
                            .then(if (dragging) Modifier else Modifier.animateItem())
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer { translationY = reorderState.translationFor(visible.row.key) }
                            .then(
                                if (dragging) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest) else Modifier,
                            ),
                    )
                } else {
                    Column(Modifier.animateItem()) {
                        PlaylistItemRow(
                            uri = uri,
                            visible = visible,
                            playlist = playlist,
                            state = state,
                            navigator = navigator,
                            onPlay = actions.onPlayItem,
                            attr = attrs[visible.row.item.uri],
                            selection = rowSelection(visible.row),
                        )
                        if (showNotes) visible.row.item.note?.let { SongNote(it) }
                        // A mixed playlist: how this song goes into the next ("Fade", "Rise", "Auto"); a
                        // tap opens Spotify's transition editor.
                        if (meta.mixed && !videoOn && visible.row.item.track != null && visible.index < playlist.total - 1) {
                            val next = loadedRows.getOrNull(visible.index + 1)?.item
                            TransitionChip(visible.row.item.transitionInto(next), onClick = next?.takeIf { it.track != null }?.let { b ->
                                {
                                    editingTransition = TransitionPair(
                                        uri, visible.row.item.copy(transition = visible.row.item.transitionInto(b)), b, attrs[visible.row.item.uri], attrs[b.uri],
                                        canEdit = meta.canEdit && !playlist.downloadedCopy,
                                    )
                                }
                            })
                        }
                    }
                }
            }
            if (placeholders > 0) {
                val loaded = rows.size
                // Keyed by position: a row keeps its slot when its window (or the next page) arrives.
                items(count = placeholders, key = { "pos:${loaded + it}" }, contentType = { "track" }) { offset ->
                    val index = loaded + offset
                    val row = loadedRows.getOrNull(index) ?: windows[index]
                    if (videoOn && (row == null || row.item.uri !in thumbs)) return@items
                    if (row != null) {
                        PlaylistItemRow(
                            uri = uri,
                            visible = VisibleRow(index, row),
                            playlist = playlist,
                            state = state,
                            navigator = navigator,
                            onPlay = actions.onPlayItem,
                            attr = attrs[row.item.uri],
                            selection = rowSelection(row),
                        )
                    } else {
                        PlaceholderTrackRow()
                    }
                }
            }
            item(key = "footer", contentType = "footer") {
                when {
                    playlist.total == 0 && playlist.rows.isEmpty() -> EmptyState(
                        title = stringResource(R.string.detail_playlist_empty),
                        message = if (meta.canEdit) stringResource(R.string.detail_playlist_empty_owned) else null,
                        action = if (meta.canEdit) {
                            {
                                Button(onClick = actions.onAddSongs) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.detail_add_songs))
                                }
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.padding(vertical = 32.dp),
                    )
                    state.list.filterActive && rows.isEmpty() && !state.paging.loadingAll -> EmptyState(
                        title = stringResource(R.string.detail_no_matches, query.trim()),
                        message = stringResource(R.string.detail_no_matches_message),
                        modifier = Modifier.padding(vertical = 32.dp),
                    )
                    else -> PagingFooter(
                        loading = state.paging.loading,
                        failed = state.paging.failed,
                        onRetry = actions.onRetryPage,
                    )
                }
            }
            if (owned && !state.list.filterActive) recommendedSongs(
                recommended, attrs, meta.mixed,
                onPlay = { graph.player.play(com.taehagen.spotifygood.playback.PlayRequest(trackUris = listOf(it.uri))) },
                onAdd = { song -> scope.launch { recommended.add(song) } },
                onRefresh = { scope.launch { recommended.load(meta.name, trackUris) } },
            )
        }
        // Edit mode drags rows by their handle on the same edge: no fast scroller there.
        FastScroller(
            listState = listState,
            contentStart = headerItems,
            contentCount = rowCount,
            enabled = !state.editMode,
            topPadding = detailTopInset(),
            bottomPadding = contentPadding.calculateBottomPadding(),
            label = label,
        )
        androidx.compose.animation.AnimatedVisibility(
            visible = selecting && selected.isNotEmpty(),
            enter = androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 12.dp),
        ) {
            SelectionBar(
                count = selected.size,
                onCancel = endSelection,
                onAddToPlaylist = {
                    navigator.addToPlaylist(selected.values.toList(), excludeUri = uri)
                    endSelection()
                },
                onAddToQueue = {
                    val uris = selected.values.toList()
                    graph.player.addToQueue(uris)
                    navigator.showMessage(if (uris.size == 1) "Added to queue" else "Added ${uris.size} songs to queue")
                    endSelection()
                },
            )
        }
    }
}

/** A row's part in "Select" mode, and its video thumbnail in video mode. */
internal class RowSelection(
    val selecting: Boolean,
    val selected: Boolean,
    val onToggle: () -> Unit,
    val artworkUrl: String?,
)

/**
 * The fast scroller's bubble for the row at [index] of [count] ([item] null: not loaded yet): the
 * first letter of what [sort] orders by, the month it was added for Recently added, else its
 * position.
 */
internal fun playlistScrollLabel(item: PlaylistItem?, index: Int, count: Int, sort: TrackSort, datePattern: String): String? {
    val key = item?.sortKey()
    return when (sort) {
        TrackSort.TITLE -> fastScrollLetter(key?.title)
        TrackSort.ARTIST -> fastScrollLetter(key?.artist)
        TrackSort.ALBUM -> fastScrollLetter(key?.album)
        TrackSort.RECENTLY_ADDED -> key?.addedAt?.let { fastScrollDate(it, datePattern) } ?: fastScrollPosition(index, count)
        TrackSort.CUSTOM -> fastScrollPosition(index, count)
    }
}

@Composable
private fun PlaylistHeader(
    playlist: PlaylistData,
    state: PlaylistUiState,
    navigator: AppNavigator,
    actions: PlaylistActions,
    changes: PlaylistChanges,
    onSmartReorder: () -> Unit = {},
) {
    val meta = playlist.meta
    val description = rememberRichText(playlist.description)
    val isContext = state.playback.isContext(meta.uri)
    // Without an image of its own: the mosaic of its first songs, also for the lists (docs §9.8).
    val ownImage = meta.images.best(640)
    val firstItems = playlist.rows.take(MOSAIC_SCAN).map { it.item }
    val covers = remember(ownImage, firstItems) { if (ownImage == null) mosaicCovers(firstItems) else emptyList() }
    val mosaics = rememberAppGraph().playlistMosaics
    LaunchedEffect(meta.uri, playlist.revision, covers) {
        if (ownImage == null && !playlist.partial && !playlist.downloadedCopy) mosaics.record(meta.uri, playlist.revision, firstItems)
    }
    DetailHeader(
        title = meta.name,
        imageUrl = ownImage ?: covers.singleOrNull()?.url(640),
        mosaic = if (covers.size == MOSAIC_TILES) covers.map { it.url(320).orEmpty() } else emptyList(),
        modifier = Modifier.fillMaxWidth(),
        actions = {
            Column(Modifier.fillMaxWidth()) {
                if (!playlist.description.isEmpty) {
                    ExpandableText(text = description, collapsedLines = 2)
                }
                // Spotify's list, but "Prompted by" whoever prompted it (their picture too); the user's
                // own when Spotify doesn't say and it's theirs to edit.
                val me by rememberAppGraph().engine.user.collectAsStateWithLifecycle()
                val prompter = meta.promptedBy ?: me?.username?.takeIf { meta.prompt != null && meta.canEdit }
                if (meta.prompt != null && prompter != null) {
                    PromptedByLine(rememberAppGraph(), prompter) { navigator.navigate(Route.Profile(prompter)) }
                } else if (meta.contributors.isNotEmpty()) {
                    PeopleLine(
                        meta.contributors.map { Person(it.displayName?.takeIf(String::isNotBlank) ?: it.username, it.images.best(64)) },
                        stringResource(R.string.detail_contributors),
                        { navigator.navigate(Route.Profile(meta.contributors[it].username)) },
                    )
                } else meta.owner?.let { owner ->
                    if (meta.mixed) {
                        // "Mixed by" its owner, with their picture.
                        PromptedByLine(rememberAppGraph(), owner.username, prefix = "Mixed by") { navigator.navigate(Route.Profile(owner.username)) }
                    } else {
                        OwnerLine(
                            owner = owner,
                            collaborative = meta.collaborative,
                            onClick = { navigator.navigate(Route.Profile(owner.username)) },
                        )
                    }
                }
                val stats = rememberPlaylistStats(meta.uri, playlist.revision, state.offline)
                // Public: "6 saves • 🌐 • 50 songs, 45h 15min", as Spotify lays it out. A playlist of
                // someone else's is public unless collaborative (Your Library's "public" flag on it only
                // says whether it shows on the user's profile); the user's own one says itself.
                val public = !meta.collaborative &&
                    (if (meta.isOwnedByMe) meta.isPublic == true else meta.isPublic == true || stats.followers != null || meta.owner != null)
                val privacy = privacyLabel(meta).takeUnless { public }
                val songs = songsAndDuration(playlist.total, state.list.totalDurationMs ?: stats.totalDurationMs)
                val saves = stats.followers?.takeIf { public }?.let { n ->
                    if (n == 1L) "1 save" else "${java.text.NumberFormat.getIntegerInstance().format(n)} saves"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (public) {
                        if (saves != null) HeaderMetaText("$saves • ")
                        Icon(
                            Icons.Rounded.Public,
                            contentDescription = stringResource(R.string.detail_playlist_public),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        HeaderMetaText(" • $songs")
                    } else {
                        HeaderMetaText(listOfNotNull(privacy, songs).joinToString(" • "))
                    }
                    if (meta.prompt != null && meta.canEdit && !state.editMode) UpdatePromptedButton(changes)
                }
                if (state.editMode) {
                    EditToolbar(
                        isOwned = meta.isOwnedByMe,
                        onAddSongs = actions.onAddSongs,
                        onEditDetails = actions.onEditDetails,
                        onDelete = actions.onDelete,
                        isPublic = meta.isPublic,
                        collaborative = meta.collaborative,
                        onSetPublic = actions.onSetPublic,
                        onSetCollaborative = actions.onSetCollaborative,
                        onSmartReorder = if (meta.mixed) onSmartReorder else null,
                    )
                } else {
                    DetailActionRow(
                        leading = {
                            if (!meta.isOwnedByMe) {
                                AddedButton(
                                    added = state.following,
                                    onClick = actions.onToggleFollow,
                                    addDescription = R.string.detail_save_playlist,
                                    removeDescription = R.string.detail_remove_playlist,
                                )
                            }
                            CollectionDownloadButton(
                                ui = state.download,
                                onDownload = actions.onDownload,
                                onRemove = actions.onRemoveDownload,
                            )
                            MoreButton(
                                onClick = {
                                    navigator.showActions(MediaActionTarget.PlaylistTarget(meta.toRef(), isOwned = meta.isOwnedByMe))
                                },
                                label = meta.name,
                            )
                        },
                        trailing = {
                            // Shared Now Playing tri-state mode; this tap never starts music.
                            ShuffleButton(
                                shuffle = state.playback.shuffle,
                                smart = state.playback.smartShuffle,
                                onClick = actions.onShuffle,
                            )
                            PlayFab(
                                isPlaying = state.playback.isPlayingContext(meta.uri) || (state.listIsCurrent && state.playback.isPlaying),
                                onClick = actions.onPlay,
                                busy = state.playPending,
                            )
                        },
                    )
                }
            }
        },
    )
}

/** "Public / Private / Collaborative playlist" for an owned playlist whose state is known. */
@Composable
private fun privacyLabel(meta: Playlist): String? = when {
    !meta.isOwnedByMe -> null
    meta.collaborative -> stringResource(R.string.detail_playlist_collaborative)
    meta.isPublic == true -> stringResource(R.string.detail_playlist_public)
    meta.isPublic == false -> stringResource(R.string.detail_playlist_private)
    else -> null
}

@Composable
private fun OwnerLine(owner: PlaylistOwner, collaborative: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.detail_open_profile), onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Person,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        val name = owner.displayName?.takeIf { it.isNotBlank() } ?: owner.username
        Text(
            if (collaborative) stringResource(R.string.detail_owner_collaborative, name) else name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PlaylistItemRow(
    uri: String,
    visible: VisibleRow,
    playlist: PlaylistData,
    state: PlaylistUiState,
    navigator: AppNavigator,
    onPlay: (VisibleRow) -> Unit,
    modifier: Modifier = Modifier,
    attr: AudioAttr? = null,
    selection: RowSelection? = null,
) {
    val item = visible.row.item
    val track = item.track
    val episode = item.episode
    val itemUri = item.uri ?: return
    val downloadState = state.rowDownloads[itemUri]
    // Unplayable (or not downloaded while the session isn't online): dimmed, actions still in the overflow.
    val playable = canStartNow(
        playable = track?.playable ?: episode?.playable ?: false,
        online = state.online,
        downloadState = downloadState,
        explicit = track?.explicit ?: episode?.explicit ?: false,
        filterExplicit = state.filterExplicit,
    )
    val selecting = selection?.selecting == true
    val onClick = { if (selecting) selection!!.onToggle() else onPlay(visible) }
    val checkbox: (@Composable () -> Unit)? = if (selecting) {
        {
            androidx.compose.material3.Checkbox(
                checked = selection!!.selected,
                onCheckedChange = { selection.onToggle() },
                modifier = Modifier.padding(end = 4.dp),
            )
        }
    } else null
    val editable = playlist.meta.canEdit && !playlist.downloadedCopy
    when {
        track != null -> {
            val showActions = {
                navigator.showActions(
                    MediaActionTarget.TrackTarget(
                        track = track,
                        contextUri = uri,
                        // Positional "remove from playlist" only with server rows (not the download's).
                        playlistUri = uri.takeIf { editable },
                        playlistIndex = visible.index.takeIf { editable },
                        playlistRevision = playlist.revision.takeIf { editable },
                    ),
                )
            }
            TrackRow(
                track = track,
                onClick = onClick,
                modifier = modifier,
                isCurrent = state.playback.isCurrent(itemUri),
                isPlaying = state.playback.isPlayingItem(itemUri),
                showArtwork = true,
                downloadState = downloadState,
                onMoreClick = showActions,
                onLongClick = showActions,
                // Selecting works on any song (adding to a playlist needs no playback).
                enabled = playable || selecting,
                swipeToQueue = !selecting,
                artworkUrl = selection?.artworkUrl,
                leading = checkbox,
                trailing = if (playlist.meta.mixed) { { BpmKeyBadge(attr, track.durationMs) } } else null,
            )
        }
        episode != null -> {
            val showActions = { navigator.showActions(MediaActionTarget.EpisodeTarget(episode)) }
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            if (checkbox != null) Box(Modifier.padding(start = 12.dp)) { checkbox() }
            EpisodeRow(
                episode = episode,
                onClick = onClick,
                modifier = Modifier.weight(1f),
                isCurrent = state.playback.isCurrent(itemUri),
                isPlaying = state.playback.isPlayingItem(itemUri),
                downloadState = downloadState,
                onLongClick = showActions,
                enabled = playable || selecting,
                onMoreClick = showActions,
            )
            }
        }
    }
}

@kotlinx.serialization.Serializable
internal data class PlaylistStats(val followers: Long? = null, val totalDurationMs: Long? = null)

/** The playlist's saves and full play time (asked again when it changes); empty offline or until known. */
@Composable
private fun rememberPlaylistStats(uri: String, revision: String?, offline: Boolean): PlaylistStats {
    val graph = rememberAppGraph()
    var stats by remember(uri) { mutableStateOf(PlaylistStats()) }
    LaunchedEffect(uri, revision, offline) {
        if (offline) return@LaunchedEffect
        runCatching {
            graph.rpc.callOffMain<PlaylistStats>("playlist.stats", kotlinx.serialization.json.buildJsonObject {
                put("uri", kotlinx.serialization.json.JsonPrimitive(uri))
            })
        }.getOrNull()?.let { stats = it }
    }
    return stats
}
