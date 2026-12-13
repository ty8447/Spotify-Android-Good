package com.taehagen.spotifygood.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.taehagen.spotifygood.R
import com.taehagen.spotifygood.data.LibraryPin
import com.taehagen.spotifygood.data.libraryPin
import com.taehagen.spotifygood.data.isLikedSongsPin
import com.taehagen.spotifygood.data.settings.LibrarySort
import com.taehagen.spotifygood.data.settings.LibraryView
import com.taehagen.spotifygood.model.DownloadState
import com.taehagen.spotifygood.model.Episode
import com.taehagen.spotifygood.model.MediaType
import com.taehagen.spotifygood.model.User
import com.taehagen.spotifygood.ui.appViewModel
import com.taehagen.spotifygood.ui.components.CreateSheet
import com.taehagen.spotifygood.ui.components.DownloadIndicator
import com.taehagen.spotifygood.ui.components.EmptyState
import com.taehagen.spotifygood.ui.components.EpisodeRow
import com.taehagen.spotifygood.ui.components.ErrorState
import com.taehagen.spotifygood.ui.components.LoadingState
import com.taehagen.spotifygood.ui.components.MediaCard
import com.taehagen.spotifygood.ui.components.MediaRow
import com.taehagen.spotifygood.ui.components.OfflineBanner
import com.taehagen.spotifygood.ui.components.PartialContentNotice
import com.taehagen.spotifygood.ui.navigation.AppNavigator
import com.taehagen.spotifygood.ui.navigation.LocalAppNavigator
import com.taehagen.spotifygood.ui.navigation.MediaActionTarget
import com.taehagen.spotifygood.ui.navigation.PageBackHandler
import com.taehagen.spotifygood.ui.navigation.Route
import com.taehagen.spotifygood.ui.screens.menu.LocalProfileMenu
import com.taehagen.spotifygood.ui.screens.menu.UnreadProfileMenuButton
import kotlinx.coroutines.flow.Flow
import com.taehagen.spotifygood.ui.components.FastScroller
import com.taehagen.spotifygood.ui.components.fastScrollDate
import com.taehagen.spotifygood.ui.components.fastScrollLetter
import com.taehagen.spotifygood.ui.components.fastScrollPosition
import com.taehagen.spotifygood.ui.components.rememberFastScrollDatePattern
import com.taehagen.spotifygood.ui.screens.playlist.rememberReorderState
import com.taehagen.spotifygood.ui.screens.playlist.reorderHandle
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.taehagen.spotifygood.data.settings.PinsLayout
import com.taehagen.spotifygood.ui.components.rememberAppGraph

@Composable
fun LibraryScreen(contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val viewModel = appViewModel { graph -> LibraryViewModel(graph) }
    val fullState by viewModel.state.collectAsStateWithLifecycle()
    // Spotify's "Filter by" (Genres, Moods, Activities): only the items of the chosen tags.
    var tagFilter by remember { mutableStateOf<Set<LibraryTag>>(emptySet()) }
    var showTags by remember { mutableStateOf(false) }
    // Like Spotify: with filters on, sorted by relevance until another sort is picked.
    var byRelevance by remember { mutableStateOf(true) }
    val relevance = remember(tagFilter) {
        // Any chosen filter matches (their union); an item's relevance adds up over them (its rank when unscored).
        buildMap<String, Double> {
            tagFilter.forEach { t ->
                t.items.forEachIndexed { i, u ->
                    merge(u, t.scores.getOrNull(i)?.takeIf { it != 0.0 } ?: (1.0 - i.toDouble() / t.items.size), Double::plus)
                }
            }
        }
    }
    val state = if (tagFilter.isEmpty()) fullState else fullState.copy(
        items = fullState.items.filter { it.id in relevance }.let { l -> if (byRelevance) l.sortedByDescending { relevance[it.id] } else l },
        pinned = emptyList(),
        // Matching pins stay pinned at the top.
        shortcuts = fullState.shortcuts.filter { it.id in relevance },
    )
    // Spotify's "Library layout" sheet: List / Grid, and the Pins section with its own layout.
    val layoutGraph = rememberAppGraph()
    val appSettings by layoutGraph.settings.settings.collectAsStateWithLifecycle()
    val layoutScope = rememberCoroutineScope()
    var showLayout by remember { mutableStateOf(false) }
    if (showLayout) LibraryLayoutSheet(
        view = fullState.view,
        pinsShelf = appSettings.libraryPinsShelf,
        pinsLayout = appSettings.libraryPinsLayout,
        onDismiss = { showLayout = false },
        onChange = { change -> layoutScope.launch { layoutGraph.settings.update(change) } },
    )
    if (showTags) LibraryTagsSheet(tagFilter, onDismiss = { showTags = false }) { tagFilter = it; byRelevance = true; showTags = false }
    val navigator = LocalAppNavigator.current
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var reorderingPins by rememberSaveable { mutableStateOf(false) }
    // The Pins section shows at the library's top level (not in a folder or a search).
    val pinsSection = appSettings.libraryPinsLayout.takeIf {
        appSettings.libraryPinsShelf && state.folders.isEmpty() && !state.searchActive &&
            (state.shortcuts.isNotEmpty() || state.pinned.isNotEmpty())
    }
    val canReorderPins = state.filter == null && state.folders.isEmpty() &&
        !state.searchActive && !state.showEpisodes && state.shortcuts.size > 1
    LaunchedEffect(canReorderPins) { if (!canReorderPins) reorderingPins = false }

    PageBackHandler(enabled = reorderingPins || state.showEpisodes || state.folders.isNotEmpty() || state.searchActive) {
        if (reorderingPins) reorderingPins = false else viewModel.navigateUp()
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LibraryHeader(
            user = state.user,
            searchActive = state.searchActive,
            onProfile = LocalProfileMenu.current,
            onToggleSearch = { viewModel.setSearchActive(!state.searchActive) },
            onCreate = { showCreate = true },
        )
        if (state.searchActive) {
            LibrarySearchField(
                value = viewModel.searchText,
                onValueChange = viewModel::onSearchTextChange,
                onClose = { viewModel.setSearchActive(false) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { showTags = true }, modifier = Modifier.padding(start = 8.dp)) {
                Icon(
                    Icons.Rounded.Tune, contentDescription = "Filter by",
                    tint = if (tagFilter.isEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                )
            }
            ChipRow(
                options = LibraryFilter.entries,
                selected = state.filter,
                onSelect = viewModel::selectFilter,
                label = { libraryFilterLabel(it) },
                modifier = Modifier.padding(vertical = 4.dp).weight(1f),
                contentPadding = PaddingValues(start = 4.dp, end = 16.dp),
                // The chosen filters, tapped to drop them.
                chosen = tagFilter.map { t -> t.name to { tagFilter = tagFilter - t } },
            )
        }
        if (state.offline) OfflineBanner(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (!state.showEpisodes) {
            SortViewRow(
                sort = state.sort,
                view = state.view,
                onSort = { byRelevance = false; viewModel.setSort(it) },
                relevance = if (tagFilter.isEmpty()) null else byRelevance,
                onRelevance = { byRelevance = true },
                onToggleView = { showLayout = true },
                canReorderPins = canReorderPins,
                reorderingPins = reorderingPins,
                onReorderPins = { reorderingPins = !reorderingPins },
            )
        }
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            val error = state.error
            when {
                state.showEpisodes -> YourEpisodesList(
                    state = state,
                    contentPadding = contentPadding,
                    onBack = { viewModel.navigateUp() },
                    onPlay = viewModel::playEpisode,
                    onActions = { navigator.showActions(MediaActionTarget.EpisodeTarget(it)) },
                    onLoadMore = viewModel::loadMoreEpisodes,
                    onRetry = viewModel::openEpisodes,
                    onRetryPartial = viewModel::retryEpisodes,
                )
                state.isInitialLoading -> LoadingState()
                error != null && state.items.isEmpty() -> StateBox {
                    ErrorState(message = stringResource(error.messageRes()), onRetry = viewModel::retry)
                }
                reorderingPins && canReorderPins -> LibraryPinnedReorder(
                    pins = state.shortcuts,
                    contentPadding = contentPadding,
                    onMove = viewModel::movePin,
                )
                state.view == LibraryView.GRID -> LibraryGrid(
                    state = state,
                    contentPadding = contentPadding,
                    navigator = navigator,
                    onOpenFolder = viewModel::openFolder,
                    onBack = { viewModel.navigateUp() },
                    onOpenEpisodes = viewModel::openEpisodes,
                    downloadState = viewModel::downloadState,
                    onTogglePin = viewModel::togglePin,
                    onUnpin = viewModel::unpin,
                    onPinnedFolder = viewModel::openPinnedFolder,
                    pins = pinsSection,
                )
                else -> LibraryList(
                    state = state,
                    contentPadding = contentPadding,
                    navigator = navigator,
                    onOpenFolder = viewModel::openFolder,
                    onBack = { viewModel.navigateUp() },
                    onOpenEpisodes = viewModel::openEpisodes,
                    downloadState = viewModel::downloadState,
                    onTogglePin = viewModel::togglePin,
                    onUnpin = viewModel::unpin,
                    onPinnedFolder = viewModel::openPinnedFolder,
                    pins = pinsSection,
                )
            }
        }
    }

    if (showCreate) {
        CreateSheet(
            onDismiss = { showCreate = false },
            onPlaylistCreated = { uri ->
                showCreate = false
                navigator.navigate(Route.Playlist(uri))
            },
        )
    }
}

@Composable
fun LikedSongsScreen(contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    LikedSongsContent(contentPadding = contentPadding, modifier = modifier)
}

@Composable
fun DownloadsScreen(contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    DownloadsContent(contentPadding = contentPadding, modifier = modifier)
}

// ---------------------------------------------------------------------------------------------
// Header, search, chips, sort
// ---------------------------------------------------------------------------------------------

@Composable
private fun LibraryHeader(
    user: User?,
    searchActive: Boolean,
    onProfile: () -> Unit,
    onToggleSearch: () -> Unit,
    onCreate: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UnreadProfileMenuButton(user = user, onClick = onProfile)
        Text(
            text = stringResource(R.string.browse_library_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        IconButton(onClick = onToggleSearch) {
            Icon(
                imageVector = if (searchActive) Icons.Rounded.Close else Icons.Rounded.Search,
                contentDescription = stringResource(
                    if (searchActive) R.string.browse_library_close_search else R.string.browse_library_search,
                ),
            )
        }
        IconButton(onClick = onCreate) {
            Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.browse_library_create))
        }
    }
}

@Composable
private fun LibrarySearchField(value: String, onValueChange: (String) -> Unit, onClose: () -> Unit) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    TextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.browse_library_search), maxLines = 1) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.browse_library_close_search))
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        shape = RoundedCornerShape(8.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .focusRequester(focusRequester),
    )
}

@Composable
private fun libraryFilterLabel(filter: LibraryFilter): String = stringResource(
    when (filter) {
        LibraryFilter.PLAYLISTS -> R.string.browse_library_filter_playlists
        LibraryFilter.ALBUMS -> R.string.browse_library_filter_albums
        LibraryFilter.ARTISTS -> R.string.browse_library_filter_artists
        LibraryFilter.PODCASTS -> R.string.browse_library_filter_podcasts
        LibraryFilter.DOWNLOADED -> R.string.browse_library_filter_downloaded
    },
)

@Composable
private fun sortLabel(sort: LibrarySort): String = stringResource(
    when (sort) {
        LibrarySort.RECENT -> R.string.browse_library_sort_recent
        LibrarySort.RECENTLY_ADDED -> R.string.browse_library_sort_recently_added
        LibrarySort.ALPHABETICAL -> R.string.browse_library_sort_alphabetical
        LibrarySort.CREATOR -> R.string.browse_library_sort_creator
    },
)

@Composable
private fun SortViewRow(
    sort: LibrarySort,
    view: LibraryView,
    onSort: (LibrarySort) -> Unit,
    onToggleView: () -> Unit,
    canReorderPins: Boolean,
    reorderingPins: Boolean,
    onReorderPins: () -> Unit,
    /** With library filters on: whether sorted by relevance (null: filters off, no such sort). */
    relevance: Boolean? = null,
    onRelevance: () -> Unit = {},
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            TextButton(onClick = { menuOpen = true }) {
                Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(
                    text = if (relevance == true) "Relevance" else sortLabel(sort),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                Text(
                    text = stringResource(R.string.browse_library_sort_by),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                if (relevance != null) {
                    DropdownMenuItem(
                        text = { Text("Relevance") },
                        onClick = { menuOpen = false; onRelevance() },
                        trailingIcon = if (relevance) {
                            { Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else null,
                    )
                }
                LibrarySort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(sortLabel(option)) },
                        onClick = {
                            menuOpen = false
                            onSort(option)
                        },
                        trailingIcon = if (option == sort && relevance != true) {
                            { Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (canReorderPins || reorderingPins) {
            TextButton(onClick = onReorderPins) {
                Text(stringResource(if (reorderingPins) R.string.browse_library_reorder_done else R.string.browse_library_reorder_pins))
            }
        }
        IconButton(onClick = onToggleView, enabled = !reorderingPins) {
            Icon(
                imageVector = if (view == LibraryView.LIST) Icons.Rounded.GridView else Icons.AutoMirrored.Rounded.ViewList,
                contentDescription = stringResource(
                    if (view == LibraryView.LIST) R.string.browse_library_show_grid else R.string.browse_library_show_list,
                ),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// List / grid
// ---------------------------------------------------------------------------------------------

private fun AppNavigator.openLibraryItem(item: LibraryItem) = open(item.toMediaRef())

/**
 * The fast scroller's bubble for the library item at [index] of [count]: the first letter of the
 * name (or creator) it is sorted by, the month it was added, else its position.
 */
internal fun libraryScrollLabel(item: LibraryItem?, index: Int, count: Int, sort: LibrarySort, datePattern: String): String? = when (sort) {
    LibrarySort.ALPHABETICAL -> fastScrollLetter(item?.name)
    LibrarySort.CREATOR -> fastScrollLetter(item?.creator?.takeIf { it.isNotBlank() } ?: item?.name)
    LibrarySort.RECENTLY_ADDED -> item?.addedAt?.let { fastScrollDate(it, datePattern) } ?: fastScrollPosition(index, count)
    LibrarySort.RECENT -> fastScrollPosition(index, count)
}

@Composable
private fun LibraryList(
    state: LibraryUiState,
    contentPadding: PaddingValues,
    navigator: AppNavigator,
    onOpenFolder: (LibraryItem) -> Unit,
    onBack: () -> Unit,
    onOpenEpisodes: () -> Unit,
    downloadState: (String) -> Flow<DownloadState?>,
    onTogglePin: (LibraryItem) -> Unit,
    onUnpin: (LibraryPin) -> Unit,
    onPinnedFolder: (LibraryPin) -> Unit,
    /** The Pins section's layout; null: the section is off (pins on top of the list). */
    pins: PinsLayout? = null,
) {
    val listState = rememberLazyListState()
    ScrollToTopOnChange("${state.folders.lastOrNull()?.id}|${state.filter}") { listState.scrollToItem(0) }

    // Before the items: the folder's back row and the pinned rows.
    val itemsStart = (if (state.folders.isNotEmpty()) 1 else 0) + when (pins) {
        null -> state.pinned.size + state.shortcuts.size
        PinsLayout.LIST -> 1 + state.pinned.size + state.shortcuts.size
        else -> 2
    }
    val datePattern = rememberFastScrollDatePattern()
    // Prompted / mixed playlists by URI (pins carry no format).
    val formats = remember(state.tree) {
        buildMap { fun walk(l: List<LibraryItem>) { l.forEach { i -> i.format?.let { put(i.id, it) }; walk(i.children) } }; walk(state.tree) }
    }
    val me = state.user?.let { it.displayName ?: it.username }
    val items = state.items
    val sort = state.sort
    val label: (Int) -> String? = remember(items, sort, datePattern) {
        { index -> libraryScrollLabel(items.getOrNull(index), index, items.size, sort, datePattern) }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, contentPadding = contentPaddingWith(contentPadding), modifier = Modifier.fillMaxSize()) {
            state.folders.lastOrNull()?.let { folder ->
                item(key = "back", contentType = "back") {
                    BackRow(title = folder.name, onClick = onBack) {
                        FolderHeaderActions(folder, state.tree, onGone = onBack, onOpenPlaylist = { navigator.navigate(Route.Playlist(it)) })
                    }
                }
            }
            if (pins != null) {
                item(key = "pins-header", contentType = "pins-header") { PinsHeader() }
            }
            if (pins == null || pins == PinsLayout.LIST) {
                items(state.shortcuts, key = { "shortcut:${it.kind}:${it.id}" }, contentType = { "shortcut" }) { pin ->
                    ShortcutRow(pin, state, formats, me, navigator, onPinnedFolder)
                }
                items(state.pinned, key = { it.key }, contentType = { "pinned" }) { entry ->
                    PinnedRow(entry = entry, onClick = { onPinnedClick(entry, navigator, onOpenEpisodes) })
                }
            } else {
                item(key = "pins-shelf", contentType = "pins-shelf") {
                    PinsShelfRow(state, pins, formats, me, navigator, onPinnedFolder, onOpenEpisodes)
                }
            }
            items(state.items, key = { it.key }, contentType = { if (it.kind == LibraryItemKind.FOLDER) "folder" else "item" }) { item ->
                if (item.kind == LibraryItemKind.FOLDER) {
                    FolderRow(item = item, onClick = { onOpenFolder(item) },
                        onLongClick = { navigator.showActions(itemPinActions(item, state.user?.username)) })
                } else {
                    val ref = remember(item) { item.toMediaRef() }
                    MediaRow(
                        ref = ref,
                        onClick = { navigator.openLibraryItem(item) },
                        subtitle = typedSubtitle(ref.type, item.creator, item.format, me),
                        badge = formatBadge(item.format),
                        onLongClick = { navigator.showActions(itemPinActions(item, state.user?.username)) },
                        trailing = {
                            if (item.id in state.downloaded) CollectionDownloadBadge(item.id, downloadState)
                        },
                    )
                }
            }
            if (state.items.isEmpty() && state.pinned.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    LibraryEmpty(state, Modifier.fillParentMaxHeight(0.7f))
                }
            }
        }
        FastScroller(
            listState = listState,
            contentStart = itemsStart,
            contentCount = items.size,
            bottomPadding = contentPadding.calculateBottomPadding(),
            label = label,
        )
    }
}

@Composable
private fun LibraryGrid(
    state: LibraryUiState,
    contentPadding: PaddingValues,
    navigator: AppNavigator,
    onOpenFolder: (LibraryItem) -> Unit,
    onBack: () -> Unit,
    onOpenEpisodes: () -> Unit,
    downloadState: (String) -> Flow<DownloadState?>,
    onTogglePin: (LibraryItem) -> Unit,
    onUnpin: (LibraryPin) -> Unit,
    onPinnedFolder: (LibraryPin) -> Unit,
    pins: PinsLayout? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val horizontal = 16.dp
        val spacing = 12.dp
        val columns = ((maxWidth - horizontal * 2 + spacing) / (MIN_GRID_CELL + spacing)).toInt().coerceAtLeast(2)
        val cell: Dp = (maxWidth - horizontal * 2 - spacing * (columns - 1)) / columns
        val gridState = rememberLazyGridState()
        ScrollToTopOnChange("${state.folders.lastOrNull()?.id}|${state.filter}") { gridState.scrollToItem(0) }
        // Mixed / prompted playlists: the list view's "∞ Mixed Playlist • owner" on the tiles too.
        val formats = remember(state.tree) {
            buildMap { fun walk(l: List<LibraryItem>) { l.forEach { i -> i.format?.let { put(i.id, it) }; walk(i.children) } }; walk(state.tree) }
        }
        val me = state.user?.let { it.displayName ?: it.username }

        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(columns),
            contentPadding = contentPaddingWith(contentPadding, horizontal = horizontal),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            state.folders.lastOrNull()?.let { folder ->
                item(key = "back", span = { GridItemSpan(maxLineSpan) }, contentType = "back") {
                    BackRow(title = folder.name, onClick = onBack) {
                        FolderHeaderActions(folder, state.tree, onGone = onBack, onOpenPlaylist = { navigator.navigate(Route.Playlist(it)) })
                    }
                }
            }
            if (pins != null) {
                item(key = "pins-header", span = { GridItemSpan(maxLineSpan) }, contentType = "pins-header") { PinsHeader(Modifier.padding(horizontal = 0.dp)) }
            }
            when (pins) {
                null -> {
                    items(state.shortcuts, key = { "shortcut:${it.kind}:${it.id}" }, contentType = { "shortcut" }) { pin ->
                        ShortcutTile(pin, state, cell, formats, me, navigator, onPinnedFolder)
                    }
                    items(state.pinned, key = { it.key }, contentType = { "pinned" }) { entry ->
                        PinnedGridTile(entry = entry, size = cell, onClick = { onPinnedClick(entry, navigator, onOpenEpisodes) })
                    }
                }
                PinsLayout.LIST -> {
                    items(state.shortcuts, key = { "shortcut:${it.kind}:${it.id}" }, span = { GridItemSpan(maxLineSpan) }, contentType = { "shortcut-row" }) { pin ->
                        ShortcutRow(pin, state, formats, me, navigator, onPinnedFolder)
                    }
                    items(state.pinned, key = { it.key }, span = { GridItemSpan(maxLineSpan) }, contentType = { "pinned-row" }) { entry ->
                        PinnedRow(entry = entry, onClick = { onPinnedClick(entry, navigator, onOpenEpisodes) })
                    }
                }
                else -> item(key = "pins-shelf", span = { GridItemSpan(maxLineSpan) }, contentType = "pins-shelf") {
                    PinsShelfRow(state, pins, formats, me, navigator, onPinnedFolder, onOpenEpisodes, edge = 0.dp)
                }
            }
            items(state.items, key = { it.key }, contentType = { if (it.kind == LibraryItemKind.FOLDER) "folder" else "item" }) { item ->
                if (item.kind == LibraryItemKind.FOLDER) {
                    FolderGridTile(item = item, size = cell, onClick = { onOpenFolder(item) },
                        onLongClick = { navigator.showActions(itemPinActions(item, state.user?.username)) })
                } else {
                    val ref = remember(item) { item.toMediaRef() }
                    Box {
                        MediaCard(
                            ref = ref,
                            onClick = { navigator.openLibraryItem(item) },
                            size = cell,
                            onLongClick = { navigator.showActions(itemPinActions(item, state.user?.username)) },
                            subtitle = item.format?.let { typedSubtitle(ref.type, item.creator, it, me) },
                            badge = formatBadge(item.format),
                        )
                        if (item.id in state.downloaded) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                            ) {
                                Box(Modifier.padding(4.dp)) { CollectionDownloadBadge(item.id, downloadState) }
                            }
                        }
                    }
                }
            }
            if (state.items.isEmpty() && state.pinned.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                    LibraryEmpty(state, Modifier.padding(top = 64.dp))
                }
            }
        }
    }
}

private val MIN_GRID_CELL = 104.dp

// ---------------------------------------------------------------------------------------------
// Pins section (Spotify's "Library layout" › Pins section)
// ---------------------------------------------------------------------------------------------

@Composable
private fun PinsHeader(modifier: Modifier = Modifier.padding(horizontal = 16.dp)) {
    Text("Pins", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
        modifier = modifier.padding(top = 8.dp, bottom = 8.dp))
}

/** A pinned item as a list row. */
@Composable
private fun ShortcutRow(pin: LibraryPin, state: LibraryUiState, formats: Map<String, String>, me: String?,
    navigator: AppNavigator, onPinnedFolder: (LibraryPin) -> Unit) {
    val ref = remember(pin) { pin.ref() }
    if (pin.isLikedSongsPin()) {
        PinnedRow(PinnedEntry.LikedSongs(state.likedSongCount, state.likedSongsDownloaded),
            onClick = { navigator.navigate(Route.LikedSongs) },
            onLongClick = { navigator.showActions(pinActions(pin, state.user?.username)) }, pinned = true)
    } else if (pin.kind == "FOLDER") {
        LibraryRowLayout(onClick = { onPinnedFolder(pin) },
            onLongClick = { navigator.showActions(pinActions(pin, state.user?.username)) },
            leading = { GradientTile(BrowsePalette.folder, Icons.Rounded.Folder, Modifier.size(56.dp), iconSize = 26.dp) },
            title = pin.name, subtitle = "Pinned folder", pinned = true)
    } else if (ref != null) {
        MediaRow(ref = ref, onClick = { navigator.open(ref) },
            subtitle = typedSubtitle(ref.type, pin.creator, formats[pin.id], me), pinned = true,
            badge = formatBadge(formats[pin.id]),
            onLongClick = { navigator.showActions(pinActions(pin, state.user?.username)) })
    } else {
        // Keep unknown server pin types visible instead of silently losing them.
        LibraryRowLayout(onClick = { navigator.openUri(pin.id) },
            onLongClick = { navigator.showActions(pinActions(pin, state.user?.username)) },
            leading = { GradientTile(BrowsePalette.folder, Icons.AutoMirrored.Rounded.LibraryBooks,
                Modifier.size(56.dp), iconSize = 26.dp) },
            title = pin.name, subtitle = "Pinned item", pinned = true)
    }
}

/** A pinned item as a tile of [cell] width; [details]: its subtitle line (off in the compact shelf). */
@Composable
private fun ShortcutTile(pin: LibraryPin, state: LibraryUiState, cell: Dp, formats: Map<String, String>, me: String?,
    navigator: AppNavigator, onPinnedFolder: (LibraryPin) -> Unit, details: Boolean = true) {
    Box {
        val ref = remember(pin) { pin.ref() }
        if (pin.isLikedSongsPin()) {
            PinnedGridTile(PinnedEntry.LikedSongs(state.likedSongCount, state.likedSongsDownloaded),
                size = cell, onClick = { navigator.navigate(Route.LikedSongs) },
                onLongClick = { navigator.showActions(pinActions(pin, state.user?.username)) }, pinned = true)
        } else if (pin.kind == "FOLDER") {
            GridTileLayout(onClick = { onPinnedFolder(pin) },
                onLongClick = { navigator.showActions(pinActions(pin, state.user?.username)) },
                artwork = { GradientTile(BrowsePalette.folder, Icons.Rounded.Folder,
                    Modifier.size(cell), shape = RoundedCornerShape(6.dp), iconSize = cell / 3) },
                title = pin.name, subtitle = if (details) "Pinned folder" else "", pinned = details)
        } else if (ref != null) {
            val format = formats[pin.id]
            MediaCard(ref = ref, onClick = { navigator.open(ref) }, size = cell, pinned = details,
                onLongClick = { navigator.showActions(pinActions(pin, state.user?.username)) },
                subtitle = if (!details) "" else format?.let { typedSubtitle(ref.type, pin.creator, it, me) },
                badge = formatBadge(format).takeIf { details })
        } else {
            GridTileLayout(onClick = { navigator.openUri(pin.id) },
                onLongClick = { navigator.showActions(pinActions(pin, state.user?.username)) },
                artwork = { GradientTile(BrowsePalette.folder, Icons.AutoMirrored.Rounded.LibraryBooks,
                    Modifier.size(cell), shape = RoundedCornerShape(6.dp), iconSize = cell / 3) },
                title = pin.name, subtitle = if (details) "Pinned item" else "", pinned = details)
        }
    }
}

/**
 * The Pins shelf: every pinned item as a tile, wrapped onto as many lines as needed so they all
 * show (Grid: 4 across; Compact: 5 smaller ones, titles only).
 */
@Composable
private fun PinsShelfRow(state: LibraryUiState, layout: PinsLayout, formats: Map<String, String>, me: String?,
    navigator: AppNavigator, onPinnedFolder: (LibraryPin) -> Unit, onOpenEpisodes: () -> Unit, edge: Dp = 16.dp) {
    val compact = layout == PinsLayout.COMPACT
    val columns = if (compact) 5 else 4
    val gap = if (compact) 8.dp else 12.dp
    val tiles: List<@Composable (Dp) -> Unit> =
        state.shortcuts.map { pin -> @Composable { cell: Dp -> ShortcutTile(pin, state, cell, formats, me, navigator, onPinnedFolder, details = !compact) } } +
            state.pinned.map { entry -> @Composable { cell: Dp -> PinnedGridTile(entry = entry, size = cell, onClick = { onPinnedClick(entry, navigator, onOpenEpisodes) }) } }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = edge).padding(bottom = 12.dp)) {
        val cell = (maxWidth - gap * (columns - 1)) / columns
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            tiles.chunked(columns).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    line.forEach { tile -> Box(Modifier.width(cell)) { tile(cell) } }
                }
            }
        }
    }
}

private fun onPinnedClick(entry: PinnedEntry, navigator: AppNavigator, onOpenEpisodes: () -> Unit) {
    when (entry) {
        is PinnedEntry.LikedSongs -> navigator.navigate(Route.LikedSongs)
        is PinnedEntry.Downloads -> navigator.navigate(Route.Downloads)
        PinnedEntry.YourEpisodes -> onOpenEpisodes()
    }
}

@Composable
private fun CollectionDownloadBadge(uri: String, downloadState: (String) -> Flow<DownloadState?>) {
    val flow = remember(uri) { downloadState(uri) }
    val state by flow.collectAsStateWithLifecycle(initialValue = DownloadState.COMPLETED)
    DownloadIndicator(state)
}

private data class PinnedVisual(val colors: List<Color>, val icon: ImageVector)

private fun PinnedEntry.visual(): PinnedVisual = when (this) {
    is PinnedEntry.LikedSongs -> PinnedVisual(BrowsePalette.likedSongs, Icons.Rounded.Favorite)
    PinnedEntry.YourEpisodes -> PinnedVisual(BrowsePalette.episodes, Icons.Rounded.Podcasts)
    is PinnedEntry.Downloads -> PinnedVisual(BrowsePalette.downloads, Icons.Rounded.DownloadForOffline)
}

@Composable
private fun pinnedTitle(entry: PinnedEntry): String = stringResource(
    when (entry) {
        is PinnedEntry.LikedSongs -> R.string.browse_liked_songs
        PinnedEntry.YourEpisodes -> R.string.browse_library_your_episodes
        is PinnedEntry.Downloads -> R.string.browse_library_downloads
    },
)

@Composable
private fun pinnedSubtitle(entry: PinnedEntry): String = when (entry) {
    is PinnedEntry.LikedSongs -> typedSubtitle(
        MediaType.PLAYLIST,
        entry.count?.let { pluralStringResource(R.plurals.browse_song_count, it, it) },
    )
    PinnedEntry.YourEpisodes -> stringResource(R.string.browse_library_your_episodes_subtitle)
    is PinnedEntry.Downloads -> pluralStringResource(R.plurals.browse_download_count, entry.count, entry.count)
}

@Composable
private fun PinnedRow(entry: PinnedEntry, onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null, pinned: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    val visual = entry.visual()
    LibraryRowLayout(
        onClick = onClick,
        onLongClick = onLongClick,
        pinned = pinned,
        leading = { GradientTile(visual.colors, visual.icon, Modifier.size(56.dp), iconSize = 26.dp) },
        title = pinnedTitle(entry),
        subtitle = pinnedSubtitle(entry),
        trailing = trailing ?: if (entry is PinnedEntry.LikedSongs && entry.downloaded) {
            { DownloadIndicator(DownloadState.COMPLETED) }
        } else {
            null
        },
    )
}

@Composable
private fun FolderRow(item: LibraryItem, onClick: () -> Unit, onLongClick: (() -> Unit)? = null) {
    val count = item.playlistCount()
    LibraryRowLayout(
        onClick = onClick,
        onLongClick = onLongClick,
        leading = { GradientTile(BrowsePalette.folder, Icons.Rounded.Folder, Modifier.size(56.dp), iconSize = 26.dp) },
        title = item.name,
        subtitle = stringResource(
            R.string.browse_subtitle_separator,
            stringResource(R.string.browse_library_folder),
            pluralStringResource(R.plurals.browse_playlist_count, count, count),
        ),
    )
}

@Composable
internal fun LibraryRowLayout(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    leading: @Composable () -> Unit,
    title: String,
    subtitle: String,
    pinned: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onLongClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick) else Modifier.clickable(onClick = onClick))
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pinned) {
                    Icon(Icons.Rounded.PushPin, contentDescription = "Pinned",
                        tint = Color(0xFF1ED760), modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke()
    }
}

@Composable
private fun PinnedGridTile(entry: PinnedEntry, size: Dp, onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null, pinned: Boolean = false) {
    val visual = entry.visual()
    GridTileLayout(
        onClick = onClick,
        onLongClick = onLongClick,
        pinned = pinned,
        artwork = { GradientTile(visual.colors, visual.icon, Modifier.size(size), shape = RoundedCornerShape(6.dp), iconSize = size / 3) },
        title = pinnedTitle(entry),
        subtitle = pinnedSubtitle(entry),
    )
}

@Composable
private fun FolderGridTile(item: LibraryItem, size: Dp, onClick: () -> Unit, onLongClick: (() -> Unit)? = null) {
    val count = item.playlistCount()
    GridTileLayout(
        onClick = onClick,
        onLongClick = onLongClick,
        artwork = { GradientTile(BrowsePalette.folder, Icons.Rounded.Folder, Modifier.size(size), shape = RoundedCornerShape(6.dp), iconSize = size / 3) },
        title = item.name,
        subtitle = pluralStringResource(R.plurals.browse_playlist_count, count, count),
    )
}

@Composable
private fun GridTileLayout(onClick: () -> Unit, artwork: @Composable () -> Unit, title: String, subtitle: String,
    onLongClick: (() -> Unit)? = null, pinned: Boolean = false) {
    Column(Modifier.clip(RoundedCornerShape(6.dp)).then(if (onLongClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick) else Modifier.clickable(onClick = onClick))) {
        artwork()
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (pinned) {
                Icon(Icons.Rounded.PushPin, contentDescription = "Pinned",
                    tint = Color(0xFF1ED760), modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun BackRow(title: String, onClick: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.browse_back), onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.browse_back))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp).weight(1f),
        )
        actions()
    }
}

@Composable
private fun LibraryEmpty(state: LibraryUiState, modifier: Modifier = Modifier) {
    when {
        state.query.isNotBlank() -> EmptyState(
            title = stringResource(R.string.browse_library_no_match_title, state.query),
            message = stringResource(R.string.browse_library_no_match_message),
            icon = Icons.Rounded.Search,
            modifier = modifier,
        )
        state.offline || state.filter == LibraryFilter.DOWNLOADED -> EmptyState(
            title = stringResource(R.string.browse_library_offline_empty_title),
            message = stringResource(R.string.browse_library_offline_empty_message),
            icon = if (state.offline) Icons.Rounded.CloudOff else Icons.Rounded.DownloadForOffline,
            modifier = modifier,
        )
        state.folders.isNotEmpty() -> EmptyState(
            title = stringResource(R.string.browse_library_folder_empty),
            icon = Icons.Rounded.Folder,
            modifier = modifier,
        )
        state.filter != null -> EmptyState(
            title = stringResource(R.string.browse_library_filter_empty),
            icon = Icons.AutoMirrored.Rounded.LibraryBooks,
            modifier = modifier,
        )
        else -> EmptyState(
            title = stringResource(R.string.browse_library_empty_title),
            message = stringResource(R.string.browse_library_empty_message),
            icon = Icons.AutoMirrored.Rounded.LibraryBooks,
            modifier = modifier,
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Your Episodes
// ---------------------------------------------------------------------------------------------

@Composable
private fun YourEpisodesList(
    state: LibraryUiState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onPlay: (Episode) -> Unit,
    onActions: (Episode) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onRetryPartial: () -> Unit,
) {
    val listState = rememberLazyListState()
    val episodes = state.episodes
    LoadMoreEffect(listState, enabled = episodes.canLoadMore && episodes.items.isNotEmpty(), onLoadMore = onLoadMore)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, contentPadding = contentPaddingWith(contentPadding), modifier = Modifier.fillMaxSize()) {
            item(key = "back", contentType = "back") {
                BackRow(title = stringResource(R.string.browse_library_your_episodes), onClick = onBack)
            }
            if (state.episodesPartial) {
                item(key = "partial", contentType = "notice") { PartialContentNotice(onRetry = onRetryPartial) }
            }
            items(episodes.items, key = { "episode:${it.uri}" }, contentType = { "episode" }) { episode ->
                EpisodeRow(
                    episode = episode,
                    onClick = { onPlay(episode) },
                    isCurrent = state.nowPlaying.isCurrent(episode.uri),
                    isPlaying = state.nowPlaying.isPlaying,
                    // Which ones play offline (a tap of another says it isn't available offline).
                    downloadState = DownloadState.COMPLETED.takeIf { episode.uri in state.downloadedUris },
                    onLongClick = { onActions(episode) },
                    onMoreClick = { onActions(episode) },
                )
            }
            when {
                episodes.isLoading -> item(key = "loading", contentType = "footer") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(32.dp))
                    }
                }
                episodes.error != null -> item(key = "error", contentType = "footer") {
                    ErrorState(
                        message = stringResource(episodes.error.toBrowseError().messageRes()),
                        onRetry = onRetry,
                        modifier = if (episodes.items.isEmpty()) Modifier.fillParentMaxHeight(0.6f) else Modifier,
                    )
                }
                episodes.items.isEmpty() && episodes.endReached -> item(key = "empty", contentType = "footer") {
                    EmptyState(
                        title = stringResource(R.string.browse_library_episodes_empty_title),
                        message = stringResource(R.string.browse_library_episodes_empty_message),
                        icon = Icons.Rounded.Podcasts,
                        modifier = Modifier.fillParentMaxHeight(0.6f),
                    )
                }
            }
        }
        // The rows: the episodes after the back row (and the notice); the footer is measured apart.
        FastScroller(
            listState,
            contentStart = 1 + (if (state.episodesPartial) 1 else 0),
            contentCount = episodes.items.size,
            bottomPadding = contentPadding.calculateBottomPadding(),
        )
    }
}

private fun pinActions(pin: LibraryPin, myUsername: String?): MediaActionTarget =
    MediaActionTarget.LibraryPinTarget(
        pin,
        LibraryItem(
            kind = LibraryItemKind.entries.firstOrNull { it.name == pin.kind } ?: LibraryItemKind.FOLDER,
            id = pin.id, name = pin.name, creator = pin.creator,
            images = pin.images, ownerUsername = pin.ownerUsername,
        ).actionTarget(myUsername),
    )

private fun itemPinActions(item: LibraryItem, myUsername: String?) =
    MediaActionTarget.LibraryPinTarget(item.libraryPin(), item.actionTarget(myUsername))

/** Pin/unpin now belongs to the standard long-press action sheet. */
/** Explicit, accessible reordering surface; edits are saved per Spotify account. */
@Composable
private fun LibraryPinnedReorder(
    pins: List<LibraryPin>,
    contentPadding: PaddingValues,
    onMove: (Int, Int) -> Unit,
) {
    val listState = rememberLazyListState()
    val currentPins by rememberUpdatedState(pins)
    val reorder = rememberReorderState(
        listState = listState,
        indexOfKey = { key -> currentPins.indexOfFirst { "shortcut:${it.kind}:${it.id}" == key }.takeIf { it >= 0 } },
        onStart = {},
        onMove = onMove,
        onEnd = { _, _ -> },
        edgeTop = 0.dp,
        edgeBottom = contentPadding.calculateBottomPadding(),
    )
    LazyColumn(state = listState, contentPadding = contentPaddingWith(contentPadding)) {
        item(key = "reorder-hint") {
            Text(
                text = stringResource(R.string.browse_library_reorder_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        items(pins, key = { "shortcut:${it.kind}:${it.id}" }) { pin ->
            val key = "shortcut:${pin.kind}:${pin.id}"
            val dragging = reorder.draggingKey == key
            val dragModifier = Modifier
                .fillMaxWidth()
                .then(if (dragging) Modifier else Modifier.animateItem())
                .zIndex(if (dragging) 1f else 0f)
                .graphicsLayer { translationY = reorder.translationFor(key) }
                .then(if (dragging) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest) else Modifier)
            val handle: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val index = currentPins.indexOfFirst { it.kind == pin.kind && it.id == pin.id }
                    IconButton(onClick = { onMove(index, index - 1) }, enabled = index > 0) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = stringResource(R.string.browse_library_move_pin_up))
                    }
                    IconButton(onClick = { onMove(index, index + 1) }, enabled = index >= 0 && index < currentPins.lastIndex) {
                        Icon(Icons.Rounded.ArrowDownward, contentDescription = stringResource(R.string.browse_library_move_pin_down))
                    }
                    Icon(
                        Icons.Rounded.DragHandle,
                        contentDescription = stringResource(R.string.browse_library_reorder_pins),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(48.dp).reorderHandle(reorder, key).padding(12.dp),
                    )
                }
            }
            val ref = remember(pin) { pin.ref() }
            if (pin.isLikedSongsPin()) {
                Box(dragModifier) {
                    PinnedRow(PinnedEntry.LikedSongs(null, false), onClick = {}, pinned = true, trailing = handle)
                }
            } else if (pin.kind == "FOLDER") {
                Box(dragModifier) {
                    LibraryRowLayout(
                        onClick = {},
                        leading = { GradientTile(BrowsePalette.folder, Icons.Rounded.Folder, Modifier.size(56.dp), iconSize = 26.dp) },
                        title = pin.name,
                        subtitle = stringResource(R.string.browse_type_playlist),
                        pinned = true, trailing = handle,
                    )
                }
            } else if (ref != null) {
                Box(dragModifier) {
                    MediaRow(ref = ref, onClick = {}, subtitle = typedSubtitle(ref.type, pin.creator), pinned = true, trailing = handle)
                }
            } else {
                Box(dragModifier) {
                    LibraryRowLayout(onClick = {},
                        leading = { GradientTile(BrowsePalette.folder, Icons.AutoMirrored.Rounded.LibraryBooks,
                            Modifier.size(56.dp), iconSize = 26.dp) },
                        title = pin.name, subtitle = "Pinned item", pinned = true, trailing = handle)
                }
            }
        }
    }
}
