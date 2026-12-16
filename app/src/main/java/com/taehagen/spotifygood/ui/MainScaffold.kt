package com.taehagen.spotifygood.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.ShortNavigationBarDefaults
import androidx.compose.material3.ShortNavigationBarItemDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuite
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteColors
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldLayout
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.rememberNavController
import com.taehagen.spotifygood.R
import com.taehagen.spotifygood.model.best
import com.taehagen.spotifygood.nativebridge.NativeErrorCode
import com.taehagen.spotifygood.ui.components.BackgroundMessages
import com.taehagen.spotifygood.ui.components.OfflineBanner
import com.taehagen.spotifygood.ui.components.friendlyErrorMessage
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import com.taehagen.spotifygood.ui.navigation.AppNavHost
import com.taehagen.spotifygood.ui.navigation.LocalAppNavigator
import com.taehagen.spotifygood.ui.navigation.LocalOptionalAppNavigator
import com.taehagen.spotifygood.ui.navigation.LocalPageCovered
import com.taehagen.spotifygood.ui.navigation.MainNavigator
import com.taehagen.spotifygood.ui.navigation.MainTab
import com.taehagen.spotifygood.ui.navigation.Route
import com.taehagen.spotifygood.ui.navigation.rememberMainNavigator
import com.taehagen.spotifygood.ui.components.AddToPlaylistSheet
import com.taehagen.spotifygood.ui.components.AlreadyAddedDialog
import com.taehagen.spotifygood.ui.components.MediaActionsSheet
import com.taehagen.spotifygood.ui.screens.menu.ChatJamConversationBar
import com.taehagen.spotifygood.ui.screens.menu.ChatJamStatusSheet
import com.taehagen.spotifygood.ui.screens.menu.JamGlobalState
import com.taehagen.spotifygood.ui.screens.menu.JamIncomingRequestsHost
import com.taehagen.spotifygood.ui.screens.menu.JamOutgoingRequestsHost
import com.taehagen.spotifygood.ui.screens.menu.JamOutgoingRequestState
import com.taehagen.spotifygood.ui.screens.menu.JamWaitingBanner
import com.taehagen.spotifygood.ui.screens.menu.JamLastLocalContext
import com.taehagen.spotifygood.ui.screens.menu.JamServiceStatus
import com.taehagen.spotifygood.ui.screens.menu.ChatUnreadStates
import com.taehagen.spotifygood.ui.screens.menu.UpdatesUnreadState
import com.taehagen.spotifygood.ui.screens.menu.MessageOverviewResult
import com.taehagen.spotifygood.ui.screens.menu.LocalProfileMenu
import com.taehagen.spotifygood.ui.screens.menu.ProfileMenu
import com.taehagen.spotifygood.ui.screens.player.DevicePicks
import com.taehagen.spotifygood.ui.screens.player.DevicesSheet
import com.taehagen.spotifygood.ui.screens.player.ExpandingPlayer
import com.taehagen.spotifygood.ui.screens.player.LyricsScreen
import com.taehagen.spotifygood.ui.screens.player.PendingDeviceBanner
import com.taehagen.spotifygood.ui.screens.player.PlayerBackHandler
import com.taehagen.spotifygood.ui.screens.player.PlayerDock
import com.taehagen.spotifygood.ui.screens.player.PlayerSheetState
import com.taehagen.spotifygood.ui.screens.player.PlayerViewModel
import com.taehagen.spotifygood.ui.appViewModel
import com.taehagen.spotifygood.ui.screens.player.pendingTargetNameFlow
import com.taehagen.spotifygood.ui.screens.player.QueueScreen
import com.taehagen.spotifygood.ui.screens.player.SleepTimerSheet
import com.taehagen.spotifygood.ui.screens.player.rememberPlayerHasContent
import com.taehagen.spotifygood.ui.screens.player.rememberPlayerSheetState
import com.taehagen.spotifygood.ui.screens.player.surfaceCoversStatusBar
import com.taehagen.spotifygood.ui.screens.status.PlaybackRefusedBanner
import com.taehagen.spotifygood.ui.screens.status.PlaybackRefusedScreen
import com.taehagen.spotifygood.ui.theme.LocalSystemBarsController
import kotlinx.serialization.json.buildJsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The signed-in app: adaptive navigation (bottom bar / rail), the navigation host, the expanding
 * player (docked mini player ↔ Now Playing), full-screen overlays (Queue, Lyrics), global sheets
 * and snackbars.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun MainScaffold(shell: ShellViewModel, modifier: Modifier = Modifier) {
    val graph = rememberAppGraph()
    val context = LocalContext.current
    val navController = rememberNavController()
    val navigator = rememberMainNavigator(navController)
    val snackbarHostState = remember { SnackbarHostState() }

    val backStack by navController.currentBackStack.collectAsStateWithLifecycle()
    val currentTab = remember(backStack) { MainNavigator.tabOf(backStack) }
    val scannerOpen = backStack.lastOrNull()?.destination?.hasRoute(Route.SpotifyCodeScanner::class) == true
    // A loaded item, or the last session (cold start) that the mini player offers to resume.
    val hasTrackState = rememberPlayerHasContent()
    val hasTrack by hasTrackState
    val networkAvailable by graph.engine.isNetworkAvailable.collectAsStateWithLifecycle()
    val offlineMode by remember(graph) {
        graph.settings.settings.map { it.offlineMode }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = graph.settings.settings.value.offlineMode)
    // Keep the unread badge current even when the Messages screen and profile menu are closed.
    // It uses the same authoritative unseen-contribution counter as the inbox and drawer.
    val signedInUser by graph.engine.user.collectAsStateWithLifecycle()
    val navButton by remember(graph) { graph.settings.settings.map { it.navButton }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = graph.settings.settings.value.navButton)
    var createOpen by rememberSaveable { mutableStateOf(false) }
    val messageAccount = signedInUser?.username
    // This phone's last playlist/album is stored independently of the shared Connect queue.
    // Recording the current LOCAL context is read-only and doesn't activate playback.
    val jamLocalPlayer = appViewModel { playerGraph -> PlayerViewModel(playerGraph) }
    val jamLocalPlayback by jamLocalPlayer.snapshot.collectAsStateWithLifecycle()
    LaunchedEffect(messageAccount, jamLocalPlayback.source,
        jamLocalPlayback.context?.uri, jamLocalPlayback.track?.uri) {
        JamLastLocalContext.capture(context, messageAccount, jamLocalPlayback)
    }
    val jamHostName = signedInUser?.displayName?.takeIf { it.isNotBlank() }
        ?: signedInUser?.username.orEmpty()
    val jamHostAvatar = signedInUser?.images?.best(96)
    val jamSession = JamGlobalState.session
    // Each app surface observes the same current Jam. Read-only verification never starts a Jam.
    // The playing song's music video / the episode's video, in Now Playing and the mini player.
    val videoLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(graph) { com.taehagen.spotifygood.ui.screens.video.NowPlayingVideo.run(context, graph, videoLifecycle) }
    LaunchedEffect(graph.rpc, messageAccount, networkAvailable, offlineMode) {
        JamGlobalState.session = null
        if (messageAccount.isNullOrBlank() || !networkAvailable || offlineMode) return@LaunchedEffect
        // Only while the app is on screen (nothing else shows it), and not while reconnecting.
        videoLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                graph.engine.isOnline.first { it }
                try {
                    val status = graph.rpc.call<JamServiceStatus>(
                        "catalog.jamServiceStatus", buildJsonObject {})
                    JamGlobalState.acceptServerRead(status.current)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // Keep the last verified state while connectivity is transiently unavailable.
                }
                delay(15_000L)
            }
        }
    }
    val unreadLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(messageAccount) {
        // Never show a previous account's unread counts after a user change or logout.
        ChatUnreadStates.counts.clear()
        UpdatesUnreadState.clear()
    }
    // Notifications must be polled while the signed-in app is visible, rather than
    // only when the profile drawer happens to be open. One poller serves all badges.
    LaunchedEffect(graph, messageAccount, networkAvailable, offlineMode, unreadLifecycle) {
        if (messageAccount.isNullOrBlank() || !networkAvailable || offlineMode) return@LaunchedEffect
        unreadLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                try {
                    UpdatesUnreadState.update(graph.catalog.notifications())
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // Keep the last successful count; never flash away a badge on failure.
                }
                delay(30_000L)
            }
        }
    }
    LaunchedEffect(graph.rpc, messageAccount, networkAvailable, offlineMode, unreadLifecycle) {
        if (messageAccount.isNullOrBlank() || !networkAvailable || offlineMode) return@LaunchedEffect
        unreadLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                try {
                    val overview = graph.rpc.call<MessageOverviewResult>("catalog.messagesOverview")
                    ChatUnreadStates.update(overview.conversations)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // Keep the last confirmed count on transient network errors.
                }
                delay(12_000L)
            }
        }
    }
    val refusal by shell.playbackRefusal.collectAsStateWithLifecycle()
    // A Connect device picked for the next play while nothing plays anywhere.
    val pendingDevice by remember(graph) { graph.devices.pendingTargetNameFlow() }
        .collectAsStateWithLifecycle(initialValue = null)
    val overlayOpen = navigator.isNowPlayingOpen || navigator.isQueueOpen || navigator.isLyricsOpen ||
        refusal == PlaybackRefusal.SCREEN
    // The expanding player: its progress follows the finger, its target the saved Now Playing flag.
    val sheet = rememberPlayerSheetState(initiallyExpanded = navigator.isNowPlayingOpen)
    SideEffect {
        sheet.onSettle = { expanded -> if (expanded) navigator.openNowPlaying() else navigator.closeNowPlaying() }
    }
    LaunchedEffect(sheet, navigator) {
        // Taps, back, the notification, links and navigation change the flag; a settled gesture
        // already set it together with the sheet's target.
        snapshotFlow { navigator.isNowPlayingOpen }.collectLatest { open ->
            if (open != sheet.isExpanded) sheet.animateTo(open)
        }
    }
    var profileMenuOpen by remember { mutableStateOf(false) }
    // The player covers the page: keep accessibility services off what is underneath.
    val playerCoversPage by remember(sheet) { derivedStateOf { sheet.progress >= 1f } }

    // Deep links received by the activity (also those that arrived before login).
    val unsupportedLink = stringResource(R.string.shell_msg_unsupported_link)
    LaunchedEffect(navigator) {
        // The NavHost sets its graph during (sub)composition; wait for it before navigating.
        navController.currentBackStack.first { it.isNotEmpty() }
        shell.pendingLinks.collect { uri ->
            if (!navigator.openUri(uri)) navigator.showMessage(unsupportedLink)
        }
    }

    // Media notification / lock-screen player taps (PlaybackService.EXTRA_OPEN_PLAYER).
    LaunchedEffect(navigator) {
        shell.pendingOpenPlayer.collect {
            // Right after a cold start the player may need a moment to have something to show; a
            // stale tap after playback ended opens nothing.
            val hasContent = withTimeoutOrNull(OPEN_PLAYER_WAIT_MS) {
                snapshotFlow { hasTrackState.value }.first { it }
            } ?: false
            if (hasContent) navigator.openNowPlaying()
        }
    }

    // Starting a radio opens its playlist page, like Spotify (from a sheet, an artist page or the
    // player, which closes so the page is in view).
    LaunchedEffect(navigator) {
        graph.player.radioOpened.collect { uri ->
            navigator.closeQueue()
            navigator.closeLyrics()
            navigator.closeNowPlaying()
            navigator.navigate(com.taehagen.spotifygood.ui.navigation.Route.Playlist(uri))
        }
    }

    // "More devices" in Android's output switcher (LinkActivity, ACTION_TRANSFER_MEDIA).
    LaunchedEffect(navigator) {
        shell.pendingOpenDevices.collect { navigator.openDevices() }
    }

    // All user-visible transient errors and confirmations → one snackbar (newest wins).
    LaunchedEffect(navigator, snackbarHostState) {
        var last: String? = null
        var lastAt = 0L
        merge(
            navigator.messages,
            shell.messages,
            // Results of writes that outlive their page (detail pages run them in the app scope).
            BackgroundMessages.messages,
            graph.player.errors,
            graph.events.errors
                .filter { it.code != NativeErrorCode.PLAYBACK_REFUSED && it.code != NativeErrorCode.CANCELLED }
                .map { friendlyErrorMessage(context, it) },
        ).filter { message ->
            val now = SystemClock.elapsedRealtime()
            val duplicate = message == last && now - lastAt < DUPLICATE_WINDOW_MS
            if (!duplicate) {
                last = message
                lastAt = now
            }
            !duplicate
        }.collectLatest { message ->
            // Canceling the previous showSnackbar (collectLatest) dismisses it: newest wins.
            snackbarHostState.showSnackbar(message)
        }
    }

    NotificationPermissionRequest()
    if (createOpen) {
        com.taehagen.spotifygood.ui.components.CreateSheet(
            onDismiss = { createOpen = false },
            onPlaylistCreated = { uri ->
                createOpen = false
                navigator.navigate(com.taehagen.spotifygood.ui.navigation.Route.Playlist(uri))
            },
        )
    }

    CompositionLocalProvider(
        LocalAppNavigator provides navigator,
        LocalOptionalAppNavigator provides navigator,
        LocalPageCovered provides overlayOpen,
        LocalProfileMenu provides { profileMenuOpen = true },
    ) {
        Box(modifier.fillMaxSize()) {
            val suiteType = NavigationSuiteScaffoldDefaults.navigationSuiteType(currentWindowAdaptiveInfoV2())
            val colors = MaterialTheme.colorScheme
            val itemColors = ShortNavigationBarItemDefaults.colors(
                selectedIconColor = colors.onSurface,
                selectedTextColor = colors.onSurface,
                selectedIndicatorColor = colors.surfaceContainerHigh,
                unselectedIconColor = colors.onSurfaceVariant,
                unselectedTextColor = colors.onSurfaceVariant,
            )
            NavigationScaffold(
                navigationSuiteType = if (scannerOpen) NavigationSuiteType.None else suiteType,
                navigationSuiteColors = NavigationSuiteDefaults.colors(
                    shortNavigationBarContainerColor = colors.surfaceContainerLowest,
                    shortNavigationBarContentColor = colors.onSurface,
                ),
                containerColor = colors.background,
                playerProgress = { sheet.progress },
                modifier = if (playerCoversPage) Modifier.clearAndSetSemantics {} else Modifier,
                navigationItems = {
                    MainTab.shown(navButton).forEach { tab ->
                        val selected = tab == currentTab
                        NavigationSuiteItem(
                            selected = selected,
                            onClick = { if (tab.action) createOpen = true else navigator.selectTab(tab) },
                            icon = { Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null) },
                            label = {
                                Text(
                                    text = stringResource(tab.labelRes),
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                )
                            },
                            navigationSuiteType = suiteType,
                            colors = itemColors,
                        )
                    }
                },
            ) {
                MainContent(
                    navigator = navigator,
                    sheet = sheet,
                    navController = navController,
                    snackbarHostState = snackbarHostState,
                    showSnackbars = !overlayOpen,
                    hasTrack = hasTrack,
                    jamSession = jamSession,
                    jamHostName = jamHostName,
                    jamHostAvatar = jamHostAvatar,
                    onOpenJam = JamGlobalState::open,
                    fullScreenScanner = scannerOpen,
                    showOffline = !networkAvailable || offlineMode,
                    refusal = refusal,
                    onRefusalDetails = shell::showRefusalDetails,
                    // Offline the next play stays on this phone (downloads).
                    pendingDevice = pendingDevice.takeIf { networkAvailable && !offlineMode },
                    onPendingDeviceClick = navigator::openDevices,
                    onPendingDeviceCancel = {
                        DevicePicks.mark()
                        graph.devices.clearPendingTarget()
                    },
                )
            }

            if (!scannerOpen) PlayerOverlay(
                navigator = navigator,
                sheet = sheet,
                hasTrack = hasTrack,
                // Back is Now Playing's while nothing is drawn over it (the overlays below are).
                onTop = navigator.isNowPlayingOpen && !navigator.isQueueOpen && !navigator.isLyricsOpen &&
                    refusal != PlaybackRefusal.SCREEN,
            )
            FullScreenOverlay(visible = navigator.isQueueOpen, onBack = navigator::closeQueue) {
                QueueScreen(onDismiss = navigator::closeQueue)
            }
            FullScreenOverlay(visible = navigator.isLyricsOpen, onBack = navigator::closeLyrics) {
                LyricsScreen(onDismiss = navigator::closeLyrics)
            }
            FullScreenOverlay(visible = refusal == PlaybackRefusal.SCREEN, onBack = shell::dismissRefusal) {
                PlaybackRefusedScreen(
                    onRetry = shell::retryPlayback,
                    onLogout = shell::logout,
                    onContinue = shell::dismissRefusal,
                )
            }
            if (profileMenuOpen) ProfileMenu(onClosed = { profileMenuOpen = false })
            // While a full-screen overlay covers the content, snackbars show above it instead.
            if (overlayOpen) {
                AppSnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars),
                )
            }
        }

        // Global sheets (each composable renders its own ModalBottomSheet).
        navigator.actionTarget?.let { target ->
            key(target) { MediaActionsSheet(target = target, onDismiss = navigator::dismissActions) }
        }
        navigator.addToPlaylistUris?.let { uris ->
            key(uris) {
                AddToPlaylistSheet(uris = uris, onDismiss = navigator::dismissAddToPlaylist, excludeUri = navigator.addToPlaylistExclude)
            }
        }
        navigator.playlistAddPrompt?.let { prompt ->
            key(prompt) { AlreadyAddedDialog(prompt, onDismiss = navigator::dismissPlaylistAddPrompt) }
        }
        if (navigator.isDevicesOpen) DevicesSheet(
            onDismiss = navigator::dismissDevices,
            onStartJam = { navigator.dismissDevices(); JamGlobalState.open() },
        )
        if (JamGlobalState.showSheet) {
            // The queue and Add Songs pages own their scrolling. Keep the
            // global sheet fully expanded and disable sheet drag gestures so
            // fast list flings cannot bounce the pinned footer up and down.
            val jamSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = JamGlobalState::close,
                sheetState = jamSheetState,
                sheetGesturesEnabled = false,
            ) {
                ChatJamStatusSheet(
                    onDismiss = JamGlobalState::close,
                    conversationTitle = "",
                    hostName = jamHostName,
                    hostAvatarUrl = jamHostAvatar,
                    conversationAvatarUrl = null,
                    onSessionChanged = { JamGlobalState.session = it },
                    onOpenQueue = { JamGlobalState.close(); navigator.openQueue() },
                    onFindSongs = { JamGlobalState.close(); navigator.navigate(Route.Search) },
                    onOpenLikedSongs = { JamGlobalState.close(); navigator.navigate(Route.LikedSongs) },
                    initialView = if (jamSession?.active == true) 0 else -1,
                )
            }
        }
        if (navigator.isSleepTimerOpen) SleepTimerSheet(onDismiss = navigator::dismissSleepTimer)
        // A host can receive Ask to Join while listening without an existing
        // Jam. Keep this above the page-level overlays, not inside Jam sheet.
        JamIncomingRequestsHost(
            account = messageAccount,
            online = networkAvailable && !offlineMode,
            onServerRead = JamGlobalState::acceptServerRead,
            onJamActivated = JamGlobalState::open,
            onNotice = navigator::showMessage,
        )
        JamOutgoingRequestsHost(
            account = messageAccount,
            online = networkAvailable && !offlineMode,
            onNotice = navigator::showMessage,
        )
    }
}

@Composable
private fun MainContent(
    navigator: MainNavigator,
    sheet: PlayerSheetState,
    navController: androidx.navigation.NavHostController,
    snackbarHostState: SnackbarHostState,
    showSnackbars: Boolean,
    hasTrack: Boolean,
    jamSession: com.taehagen.spotifygood.ui.screens.menu.JamSessionSummary?,
    jamHostName: String,
    jamHostAvatar: String?,
    onOpenJam: () -> Unit,
    fullScreenScanner: Boolean,
    showOffline: Boolean,
    refusal: PlaybackRefusal,
    onRefusalDetails: () -> Unit,
    pendingDevice: String?,
    onPendingDeviceClick: () -> Unit,
    onPendingDeviceCancel: () -> Unit,
) {
    // Screens only get bottom padding (contract); keep them clear of side system bars / cutouts
    // (landscape 3-button navigation). A navigation rail already consumed its side.
    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        var bottomHeightPx by remember { mutableIntStateOf(0) }
        val bottomPadding = with(LocalDensity.current) { bottomHeightPx.toDp() }
        val contentPadding = remember(bottomPadding) { PaddingValues(bottom = bottomPadding) }

        AppNavHost(navController = navController, contentPadding = contentPadding, modifier = Modifier.fillMaxSize())

        // Docked bottom stack. Navigation-bar insets are consumed by the bottom bar; with a rail they
        // remain and are applied here so the mini player clears the gesture area.
        if (!fullScreenScanner) Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { bottomHeightPx = it.height }
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
        ) {
            AnimatedVisibility(
                visible = refusal == PlaybackRefusal.BANNER,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                PlaybackRefusedBanner(onClick = onRefusalDetails)
            }
            AnimatedVisibility(
                visible = showOffline,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                OfflineBanner()
            }
            // Keeps the last name while animating out.
            var shownPendingDevice by remember { mutableStateOf(pendingDevice) }
            LaunchedEffect(pendingDevice) { if (pendingDevice != null) shownPendingDevice = pendingDevice }
            AnimatedVisibility(
                visible = pendingDevice != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                (pendingDevice ?: shownPendingDevice)?.let { name ->
                    PendingDeviceBanner(deviceName = name, onClick = onPendingDeviceClick, onCancel = onPendingDeviceCancel)
                }
            }
            val waitingRequest = JamOutgoingRequestState.pending
            AnimatedVisibility(
                visible = waitingRequest != null && !sheet.isExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                waitingRequest?.let { JamWaitingBanner(it) }
            }
            AnimatedVisibility(
                visible = hasTrack && !sheet.isExpanded && jamSession?.active == true,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                jamSession?.let { jam ->
                    ChatJamConversationBar(jam, jamHostName, jamHostAvatar, onOpenJam)
                }
            }
            // The mini player's card is drawn by the expanding player above everything; the dock
            // keeps its place (and the pages' bottom padding).
            AnimatedVisibility(
                visible = hasTrack,
                enter = expandVertically(tween(260)) + fadeIn(tween(260)),
                exit = shrinkVertically(tween(200)) + fadeOut(tween(200)),
            ) {
                PlayerDock(sheet = sheet, modifier = Modifier.fillMaxWidth())
            }
        }

        if (showSnackbars) {
            AppSnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottomPadding),
            )
        }
    }
}

@Composable
private fun AppSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(hostState = hostState, modifier = modifier.padding(horizontal = 8.dp, vertical = 8.dp)) { data ->
        Snackbar(
            snackbarData = data,
            containerColor = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            actionColor = MaterialTheme.colorScheme.inversePrimary,
            shape = RoundedCornerShape(8.dp),
        )
    }
}

/** Swallows touches so content below an overlay never receives them. */
private fun Modifier.blockTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent()
    }
}

/**
 * The expanding player above the shell, while something is loaded or Now Playing is open (it then
 * shows "nothing playing"). While Now Playing is [onTop] Back collapses it ([PlayerBackHandler],
 * with predictive back). The system-bar icons turn light once the (always dark) player reaches
 * under the status bar.
 */
@Composable
private fun PlayerOverlay(navigator: MainNavigator, sheet: PlayerSheetState, hasTrack: Boolean, onTop: Boolean) {
    val wanted = hasTrack || navigator.isNowPlayingOpen
    val shown = animateFloatAsState(if (wanted) 1f else 0f, tween(if (wanted) 260 else 200), label = "player")
    val composed by remember { derivedStateOf { shown.value > 0f } }
    if (!wanted && !composed) return

    PlayerBackHandler(sheet = sheet, enabled = onTop, onCollapse = navigator::closeNowPlaying)

    val barsController = LocalSystemBarsController.current
    val statusBarHeight = rememberUpdatedState(WindowInsets.statusBars.getTop(LocalDensity.current).toFloat())
    val darkBars by remember(sheet) {
        derivedStateOf { surfaceCoversStatusBar(sheet.progress, sheet.collapsedBounds.top, statusBarHeight.value) }
    }
    DisposableEffect(barsController, darkBars) {
        barsController.forceDarkBars = darkBars
        onDispose { barsController.forceDarkBars = false }
    }

    ExpandingPlayer(
        sheet = sheet,
        onExpand = navigator::openNowPlaying,
        onCollapse = navigator::closeNowPlaying,
        modifier = Modifier.graphicsLayer { alpha = shown.value },
    )
}

/**
 * NavigationSuiteScaffold's own layout, with the navigation bar sliding down (a rail: toward the
 * start edge) and out as the player expands. [playerProgress] is read in the layer only.
 */
@Composable
private fun NavigationScaffold(
    navigationSuiteType: NavigationSuiteType,
    navigationSuiteColors: NavigationSuiteColors,
    containerColor: Color,
    playerProgress: () -> Float,
    navigationItems: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val bar = navigationSuiteType == NavigationSuiteType.ShortNavigationBarCompact ||
        navigationSuiteType == NavigationSuiteType.ShortNavigationBarMedium ||
        navigationSuiteType == NavigationSuiteType.NavigationBar
    val towardStart = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    Surface(modifier = modifier, color = containerColor, contentColor = NavigationSuiteScaffoldDefaults.contentColor) {
        NavigationSuiteScaffoldLayout(
            navigationSuite = {
                NavigationSuite(
                    navigationSuiteType = navigationSuiteType,
                    colors = navigationSuiteColors,
                    modifier = Modifier.graphicsLayer {
                        val p = playerProgress()
                        if (bar) translationY = size.height * p else translationX = size.width * p * towardStart
                    },
                    content = navigationItems,
                )
            },
            navigationSuiteType = navigationSuiteType,
            content = {
                Box(Modifier.consumeWindowInsets(navigationSuiteInsets(navigationSuiteType))) { content() }
            },
        )
    }
}

/** The insets the navigation component takes from the content (as NavigationSuiteScaffold does). */
@Composable
private fun navigationSuiteInsets(type: NavigationSuiteType): WindowInsets = when (type) {
    NavigationSuiteType.ShortNavigationBarCompact, NavigationSuiteType.ShortNavigationBarMedium ->
        ShortNavigationBarDefaults.windowInsets.only(WindowInsetsSides.Bottom)
    NavigationSuiteType.WideNavigationRailCollapsed, NavigationSuiteType.WideNavigationRailExpanded ->
        WideNavigationRailDefaults.windowInsets.only(WindowInsetsSides.Start)
    NavigationSuiteType.NavigationBar -> NavigationBarDefaults.windowInsets.only(WindowInsetsSides.Bottom)
    NavigationSuiteType.NavigationRail -> NavigationRailDefaults.windowInsets.only(WindowInsetsSides.Start)
    else -> WindowInsets(0, 0, 0, 0)
}

/** Generic full-screen overlay with slide-up animation and back handling. */
@Composable
private fun FullScreenOverlay(visible: Boolean, onBack: () -> Unit, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(tween(280)) { it / 3 } + fadeIn(tween(280)),
        exit = slideOutVertically(tween(220)) { it / 3 } + fadeOut(tween(220)),
    ) {
        BackHandler(enabled = visible, onBack = onBack)
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .blockTouches(),
        ) {
            content()
        }
    }
}

/**
 * Asks for POST_NOTIFICATIONS (API 33+) once after login; if it was denied and Android allows a
 * rationale, explains why once more on a later launch. Media controls work without it.
 */
@Composable
private fun NotificationPermissionRequest() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val activity = LocalActivity.current ?: return
    var showRationale by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) return@LaunchedEffect
        val prefs = withContext(Dispatchers.IO) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { it.all }
        }
        val asked = prefs.getInt(KEY_NOTIFICATION_ASKS, 0)
        when {
            asked == 0 -> {
                prefs.edit().putInt(KEY_NOTIFICATION_ASKS, 1).apply()
                launcher.launch(permission)
            }
            asked == 1 && activity.shouldShowRequestPermissionRationale(permission) -> {
                prefs.edit().putInt(KEY_NOTIFICATION_ASKS, 2).apply()
                showRationale = true
            }
        }
    }
    if (showRationale) {
        AlertDialog(
            onDismissRequest = { showRationale = false },
            title = { Text(stringResource(R.string.shell_notifications_title)) },
            text = { Text(stringResource(R.string.shell_notifications_rationale)) },
            confirmButton = {
                TextButton(onClick = {
                    showRationale = false
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }) { Text(stringResource(R.string.shell_allow)) }
            },
            dismissButton = {
                TextButton(onClick = { showRationale = false }) { Text(stringResource(R.string.shell_not_now)) }
            },
        )
    }
}

private const val DUPLICATE_WINDOW_MS = 3_000L
private const val OPEN_PLAYER_WAIT_MS = 3_000L
private const val PREFS = "shell"
private const val KEY_NOTIFICATION_ASKS = "notification_permission_asks"
