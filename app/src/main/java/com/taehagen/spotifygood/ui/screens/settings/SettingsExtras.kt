@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.taehagen.spotifygood.ui.screens.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.taehagen.spotifygood.data.callOffMain
import com.taehagen.spotifygood.data.dataOrNull
import com.taehagen.spotifygood.model.PlaylistRef
import com.taehagen.spotifygood.model.RootlistEntry
import com.taehagen.spotifygood.ui.components.MediaThumbnail
import com.taehagen.spotifygood.ui.components.formatBytes
import com.taehagen.spotifygood.ui.components.rememberAppGraph
import com.taehagen.spotifygood.ui.navigation.LocalAppNavigator
import com.taehagen.spotifygood.ui.navigation.MediaActionTarget
import com.taehagen.spotifygood.ui.navigation.Route
import com.taehagen.spotifygood.ui.screens.library.toMediaRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager
import android.os.StatFs
import java.util.Locale

/** Main-page links and search destinations for Settings category pages and inline sections. */
internal val SETTINGS_SECTIONS = listOf(
    "h_account" to "Account",
    "h_account_details" to "Account",
    "h_content" to "Content and display",
    "h_privacy" to "Privacy and social",
    "h_playback" to "Playback",
    "h_quality" to "Media quality",
    "h_data" to "Data-saving and offline",
    "h_storage" to "Storage",
    "h_notifications" to "Notification preferences",
    "h_links" to "Links",
    "h_about" to "About and support",
)

/** A switch kept on the Spotify account itself (shared with Spotify's own apps). [on] explains turning it on, when that is confirmed. */
internal data class AccountSwitch(
    val key: String, val attribute: String, val title: String, val summary: String, val section: String,
    val icon: ImageVector, val words: String = "", val on: Triple<String, String, String>? = null,
)

internal val ACCOUNT_SWITCHES = listOf(
    AccountSwitch("kids_taste", "kids-family-exclude-enabled", "Include kids and family music in taste profile",
        "Turning this off keeps kids and family music out of your taste profile, which shapes your recommendations and insights like Wrapped",
        "h_content_preferences", Icons.Rounded.ChildCare, "recommendations child wrapped"),
    AccountSwitch("message_suggestions", "campfire-show-suggestions", "Message suggestions",
        "Suggests people to chat with that you've interacted with on Spotify before", "h_privacy_social", Icons.Rounded.Forum, "chat suggestions",
        Triple("Turn on message suggestions?", "You'll get recommendations for people to message, based on who you've interacted with on Spotify before.", "Turn on")),
    AccountSwitch("appear_message_suggestions", "campfire-include-in-suggestions", "Show up in message suggestions",
        "Suggests you to people you've interacted with on Spotify before", "h_privacy_social", Icons.Rounded.PersonAdd, "discoverable chat",
        Triple("Show up in others' message suggestions?", "People you've interacted with on Spotify before will be able to send you a message request. If you accept, they can message you more.", "Show up in suggestions")),
    AccountSwitch("played_receipts", "campfire-played-receipts", "Played receipts",
        "People can see when you've played a song or episode that was shared", "h_privacy_social", Icons.Rounded.DoneAll, "messages chat"),
    AccountSwitch("saved_receipts", "campfire-saved-receipts", "Saved receipts",
        "People can see when you've saved something that was shared", "h_privacy_social", Icons.Rounded.BookmarkAdded, "messages chat"),
)

internal val PLANNED_PARENT_SECTION: Map<String, String> = mapOf(
    "h_content_video" to "h_content",
    "h_content_preferences" to "h_content",
    "h_content_display" to "h_content",
    "h_privacy_playlist" to "h_privacy",
    "h_privacy_profile" to "h_privacy",
    "h_privacy_social" to "h_privacy",
    "h_playback_listening" to "h_playback",
    "h_playback_video" to "h_playback",
    "h_data_podcasts" to "h_data",
)

/** The [ACCOUNT_SWITCHES] of one section, kept on the account. One that was never set there shows Spotify's default: on. */
internal fun LazyListScope.accountSwitches(section: String, values: Map<String, Boolean>, onSet: (String, Boolean) -> Unit) {
    ACCOUNT_SWITCHES.filter { it.section == section }.forEach { switch ->
        item(key = switch.key) {
            var asking by remember { mutableStateOf(false) }
            SwitchPref(title = switch.title, summary = switch.summary, icon = switch.icon,
                checked = values[switch.attribute] ?: true,
                onCheckedChange = { on -> if (on && switch.on != null) asking = true else onSet(switch.attribute, on) })
            if (asking && switch.on != null) AlertDialog(
                onDismissRequest = { asking = false },
                title = { Text(switch.on.first) },
                text = { Text(switch.on.second) },
                confirmButton = { TextButton(onClick = { asking = false; onSet(switch.attribute, true) }) { Text(switch.on.third) } },
                dismissButton = { TextButton(onClick = { asking = false }) { Text("Not now") } },
            )
        }
    }
}

/** The existing Spotify rootlist `public` flag controls profile visibility, NOT a separate ACL. */
@Composable
fun PlaylistPrivacySettingsScreen(contentPadding: PaddingValues) {
    val graph = rememberAppGraph()
    val navigator = LocalAppNavigator.current
    val user by graph.engine.user.collectAsStateWithLifecycle()
    var all by remember { mutableStateOf<List<RootlistEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(graph, user?.username) {
        graph.library.playlists().collectLatest { result ->
            val username = user?.username
            all = result.dataOrNull?.flatPlaylists().orEmpty().filter { entry ->
                entry.uri != null && entry.isPublic != null &&
                    username != null && entry.owner?.username?.equals(username, ignoreCase = true) == true
            }.distinctBy { it.uri }
            loading = result.dataOrNull == null
            selected = selected.intersect(all.mapNotNull { it.uri }.toSet())
        }
    }
    fun bulkChange(makePublic: Boolean) {
        if (saving || selected.isEmpty() || (makePublic && all.any { it.uri in selected && it.collaborative })) return
        saving = true
        error = null
        scope.launch {
            try {
                // Rootlist revisions make sequential mutations necessary; no optimistic UI state.
                selected.forEach { uri -> graph.playlists.setPublic(uri, makePublic) }
                selected = emptySet()
            } catch (e: Exception) {
                error = e.message ?: "Unable to update playlist visibility"
            } finally {
                // The server remains authoritative, including after partial bulk failures.
                try { graph.library.refresh() } catch (_: Exception) { }
                saving = false
            }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Playlist privacy") }, navigationIcon = {
                IconButton(onClick = navigator::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            })
        },
        bottomBar = {
            if (selected.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp,
                        bottom = contentPadding.calculateBottomPadding() + 12.dp, top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(onClick = { bulkChange(true) },
                        enabled = !saving && all.none { it.uri in selected && it.collaborative },
                        modifier = Modifier.weight(1f)) {
                        Text("Make public")
                    }
                    Button(onClick = { bulkChange(false) }, enabled = !saving, modifier = Modifier.weight(1f)) {
                        Text("Make private")
                    }
                }
            }
        },
    ) { inner ->
        LazyColumn(contentPadding = PaddingValues(top = inner.calculateTopPadding(),
            bottom = inner.calculateBottomPadding() + contentPadding.calculateBottomPadding() + 16.dp)) {
            item {
                Text("Controls whether playlists appear on your public profile. This uses the existing Spotify playlist visibility setting.",
                    Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (loading) CircularProgressIndicator(Modifier.padding(16.dp))
                if (saving) Text("Saving changes…", Modifier.padding(horizontal = 16.dp))
                error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
                if (!loading && all.isEmpty()) Text("No owned playlists available.", Modifier.padding(16.dp))
                TextButton(onClick = {
                    val ids = all.mapNotNull { it.uri }.toSet()
                    selected = if (selected.size == ids.size) emptySet() else ids
                }, enabled = !saving && all.isNotEmpty()) {
                    Text(if (selected.size == all.size && all.isNotEmpty()) "Deselect all" else "Select all")
                }
            }
            items(all, key = { requireNotNull(it.uri) }) { entry ->
                val uri = requireNotNull(entry.uri)
                val playlist = PlaylistRef(uri = uri, name = entry.name, images = entry.images, owner = entry.owner)
                Row(Modifier.fillMaxWidth().clickable(enabled = !saving) {
                    selected = if (uri in selected) selected - uri else selected + uri
                }.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = uri in selected, onCheckedChange = { on ->
                        selected = if (on) selected + uri else selected - uri
                    }, enabled = !saving)
                    MediaThumbnail(ref = playlist.toMediaRef(), modifier = Modifier.size(48.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.name, fontWeight = FontWeight.SemiBold)
                        Text(if (entry.collaborative) "Collaborative · private" else if (entry.isPublic == true) "Public" else "Private",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { navigator.showActions(MediaActionTarget.PlaylistTarget(playlist, true)) },
                        enabled = !saving) {
                        Icon(Icons.Rounded.MoreVert, "Playlist options")
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/** One of Spotify's notification preferences: a group of others, or a switch per channel (null: not offered there). */
private data class NotificationPref(
    val key: String, val name: String, val description: String, val push: Boolean?, val email: Boolean?, val items: List<NotificationPref>,
) {
    val leaves: List<NotificationPref> get() = if (items.isEmpty()) listOf(this) else items.flatMap { it.leaves }

    /** "Push, Email", "Push" or "Off": what's on anywhere below. */
    val state: String get() = listOfNotNull(
        "Push".takeIf { leaves.any { it.push == true } }, "Email".takeIf { leaves.any { it.email == true } },
    ).joinToString(", ").ifEmpty { "Off" }

    fun with(key: String, channel: String, on: Boolean): NotificationPref =
        if (this.key == key && items.isEmpty()) copy(push = if (channel == "push") on else push, email = if (channel == "email") on else email)
        else copy(items = items.map { it.with(key, channel, on) })
}

private fun JsonObject.toNotificationPref(): NotificationPref {
    fun text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val channels = this["channels"] as? JsonObject
    fun channel(name: String) = (channels?.get(name) as? JsonPrimitive)?.booleanOrNull
    return NotificationPref(text("key"), text("name"), text("description"), channel("push"), channel("email"),
        (this["items"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.toNotificationPref() })
}

/** The account's notification preferences, shared by the list and each category's page. */
private object NotificationPrefs {
    var all by mutableStateOf<List<NotificationPref>?>(null)
    var error by mutableStateOf<String?>(null)

    suspend fun load(graph: com.taehagen.spotifygood.AppGraph) {
        runCatching {
            graph.rpc.callOffMain<JsonElement>("catalog.notifications", buildJsonObject { put("locale", JsonPrimitive(Locale.getDefault().toLanguageTag())) })
        }.onSuccess { reply ->
            // One group holding the rest, or the groups themselves.
            val groups = (reply as? JsonArray)?.mapNotNull { (it as? JsonObject)?.toNotificationPref() } ?: (reply as? JsonObject)?.toNotificationPref()?.items.orEmpty()
            all = groups
            error = null
        }.onFailure { error = it.message?.take(160) ?: "Unable to load notification settings" }
    }

    suspend fun set(graph: com.taehagen.spotifygood.AppGraph, pref: NotificationPref, channel: String, on: Boolean): String? {
        all = all?.map { it.with(pref.key, channel, on) }
        return runCatching {
            graph.rpc.callOffMain<Boolean>("catalog.setNotification", buildJsonObject {
                put("key", JsonPrimitive(pref.key)); put("channel", JsonPrimitive(channel)); put("on", JsonPrimitive(on))
            })
        }.exceptionOrNull()?.let {
            all = all?.map { p -> p.with(pref.key, channel, !on) }
            "Couldn't save: ${it.message?.take(120) ?: "network unavailable"}"
        }
    }
}

@Composable
fun NotificationSettingsScreen(contentPadding: PaddingValues) {
    val graph = rememberAppGraph()
    val navigator = LocalAppNavigator.current
    LaunchedEffect(Unit) { NotificationPrefs.load(graph) }
    NotificationScaffold("Notifications", contentPadding) {
        val all = NotificationPrefs.all
        item {
            Text("Choose which notifications you get, and how. These are your Spotify account's settings, the same in every Spotify app.",
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            NotificationPrefs.error != null && all == null -> item { Text(NotificationPrefs.error.orEmpty(), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            all == null -> item { androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }
            else -> all.forEach { group ->
                if (group.items.any { it.items.isNotEmpty() }) {
                    item(key = "h_${group.key}") { SettingsSubsection(group.name) }
                    group.items.forEach { item(key = it.key) { NotificationCategoryRow(it) { navigator.navigate(Route.NotificationCategory(it.key)) } } }
                } else item(key = group.key) { NotificationCategoryRow(group) { navigator.navigate(Route.NotificationCategory(group.key)) } }
            }
        }
    }
}

@Composable
private fun NotificationCategoryRow(pref: NotificationPref, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(pref.name) },
        supportingContent = { Text(pref.state) },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun NotificationScaffold(title: String, contentPadding: PaddingValues, content: LazyListScope.() -> Unit) {
    val navigator = LocalAppNavigator.current
    Scaffold(topBar = { TopAppBar(title = { Text(title) }, navigationIcon = {
        IconButton(onClick = navigator::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
    }) }) { inner ->
        LazyColumn(contentPadding = PaddingValues(top = inner.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding() + inner.calculateBottomPadding()), content = content)
    }
}

/** One category ([type]: its key): Push and Email for each kind of notification in it. */
@Composable
fun NotificationCategorySettingsScreen(type: String, contentPadding: PaddingValues) {
    val graph = rememberAppGraph()
    val navigator = LocalAppNavigator.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { if (NotificationPrefs.all == null) NotificationPrefs.load(graph) }
    fun find(list: List<NotificationPref>): NotificationPref? = list.firstNotNullOfOrNull { if (it.key == type) it else find(it.items) }
    val group = NotificationPrefs.all?.let(::find)
    NotificationScaffold(group?.name ?: "Notifications", contentPadding) {
        if (group == null) {
            item { NotificationPrefs.error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
            return@NotificationScaffold
        }
        if (group.description.isNotBlank()) item { Text(group.description, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        group.leaves.forEach { pref ->
            item(key = pref.key) {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    if (pref.key != group.key) {
                        Text(pref.name, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (pref.description.isNotBlank()) Text(pref.description, Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    listOf(Triple("push", "Push", pref.push), Triple("email", "Email", pref.email)).forEach { (channel, label, on) ->
                        if (on != null) SwitchPref(title = label, icon = if (channel == "push") Icons.Rounded.Notifications else Icons.Rounded.Email, checked = on,
                            onCheckedChange = { v -> scope.launch { NotificationPrefs.set(graph, pref, channel, v)?.let(navigator::showMessage) } })
                    }
                }
            }
        }
    }
}

/** Standalone route retained for existing links, but Settings embeds the same measured chart. */
@Composable
fun StorageBreakdownSettingsScreen(contentPadding: PaddingValues) {
    val navigator = LocalAppNavigator.current
    Scaffold(topBar = { TopAppBar(title = { Text("Storage breakdown") }, navigationIcon = {
        IconButton(onClick = navigator::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
    }) }) { inner ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(
            top = inner.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding())) {
            StorageBreakdownContent()
        }
    }
}

/** One internal storage volume, not a sum of every SD card or cloud location. */
private data class DeviceStorageSnapshot(
    val totalBytes: Long,
    val availableBytes: Long,
    val appBytes: Long?,
    val appInstallBytes: Long,
    val appDataBytes: Long,
    val cacheBytes: Long,
)

/**
 * Android permits querying our own package without usage-access permission.
 * `dataBytes` already contains `cacheBytes`; never count them twice.
 */
private fun readDeviceStorage(context: Context): DeviceStorageSnapshot {
    val statFs = StatFs(context.filesDir.absolutePath)
    val manager = context.getSystemService(StorageStatsManager::class.java)
    val volume = StorageManager.UUID_DEFAULT
    val total = runCatching { manager.getTotalBytes(volume) }.getOrDefault(statFs.totalBytes)
    val available = runCatching { manager.getFreeBytes(volume) }.getOrDefault(statFs.availableBytes)
        .coerceIn(0L, total.coerceAtLeast(0L))
    val stats = runCatching {
        manager.queryStatsForPackage(volume, context.packageName, Process.myUserHandle())
    }.getOrNull()
    val install = stats?.appBytes?.coerceAtLeast(0L) ?: 0L
    val data = stats?.dataBytes?.coerceAtLeast(0L) ?: 0L
    return DeviceStorageSnapshot(
        totalBytes = total.coerceAtLeast(0L),
        availableBytes = available,
        appBytes = stats?.let { (install + data).coerceAtMost(total.coerceAtLeast(0L)) },
        appInstallBytes = install,
        appDataBytes = data,
        cacheBytes = stats?.cacheBytes?.coerceIn(0L, data) ?: 0L,
    )
}

/** Proportional device-storage comparison with an exact Android-reported app subtotal. */
@Composable
internal fun StorageBreakdownContent() {
    val graph = rememberAppGraph()
    val context = LocalContext.current
    val downloads by graph.downloads.usedBytes.collectAsStateWithLifecycle(initialValue = 0L)
    var refresh by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val measurement by produceState<Result<DeviceStorageSnapshot>?>(initialValue = null, context, refresh) {
        value = withContext(Dispatchers.IO) { runCatching { readDeviceStorage(context) } }
    }
    val appColor = MaterialTheme.colorScheme.primary
    val otherColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
    val freeColor = MaterialTheme.colorScheme.surfaceVariant
    // Distinct categories within Spotify Good. Labels accompany colors for accessibility.
    val installColor = Color(0xFF9B8AFB) // violet
    val dataColor = Color(0xFF55B8F9)    // blue
    val cacheColor = Color(0xFFFFBD59)   // amber
    val downloadsColor = Color(0xFF34D5B3) // teal; tracked separately, may overlap app data
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Device storage", style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { refresh++ }) { Text("Refresh") }
        }
        if (measurement == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Measuring storage…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (measurement?.isFailure == true) {
            Text("Storage usage is unavailable on this device.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val usage = requireNotNull(measurement?.getOrNull())
            val total = usage.totalBytes
            val app = usage.appBytes?.coerceIn(0L, (total - usage.availableBytes).coerceAtLeast(0L)) ?: 0L
            val other = (total - usage.availableBytes - app).coerceAtLeast(0L)
            val percent = if (total > 0L) app.toDouble() * 100.0 / total else 0.0
            val percentText = when {
                usage.appBytes == null -> "Unavailable"
                percent > 0.0 && percent < 0.01 -> "<0.01%"
                else -> String.format(Locale.getDefault(), "%.2f%%", percent)
            }
            Text("Internal storage: ${formatBytes(context, total)} total",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (usage.appBytes != null) "Spotify Good uses $percentText of device storage"
                 else "Spotify Good usage could not be measured",
                color = appColor, fontWeight = FontWeight.SemiBold)
            if (total > 0L) {
                Canvas(Modifier.fillMaxWidth().height(22.dp).clip(RoundedCornerShape(6.dp))) {
                    val appWidth = size.width * (app.toDouble() / total).toFloat()
                    val otherWidth = size.width * (other.toDouble() / total).toFloat()
                    drawRect(freeColor)
                    drawRect(otherColor, topLeft = Offset(appWidth, 0f),
                        size = Size(otherWidth, size.height))
                    if (appWidth > 0f) drawRect(appColor, size = Size(appWidth, size.height))
                }
            }
            if (usage.appBytes != null) StorageLegendRow("Spotify Good", app, appColor)
            StorageLegendRow("Other apps, files & system", other, otherColor)
            StorageLegendRow("Available / free", usage.availableBytes, freeColor)
            if (usage.appBytes != null) {
                HorizontalDivider()
                Text("Spotify Good details", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold)
                val install = usage.appInstallBytes
                val dataOnly = (usage.appDataBytes - usage.cacheBytes).coerceAtLeast(0L)
                val cache = usage.cacheBytes
                val detailTotal = install + dataOnly + cache
                // This bar is normalized to Spotify Good, not the whole phone, so even a
                // very small app footprint has a readable, color-coded breakdown.
                if (detailTotal > 0L) {
                    Canvas(Modifier.fillMaxWidth().height(14.dp)
                        .clip(RoundedCornerShape(5.dp))) {
                        var x = 0f
                        listOf(install to installColor, dataOnly to dataColor, cache to cacheColor)
                            .forEachIndexed { index, (bytes, color) ->
                                val segmentWidth = if (index == 2) (size.width - x).coerceAtLeast(0f)
                                    else size.width * (bytes.toDouble() / detailTotal).toFloat()
                                if (segmentWidth > 0f) {
                                    drawRect(color, topLeft = Offset(x, 0f),
                                        size = Size(segmentWidth, size.height))
                                }
                                x += segmentWidth
                            }
                    }
                }
                StorageLegendRow("App installation", install, installColor)
                StorageLegendRow("App data (excluding cache)", dataOnly, dataColor)
                StorageLegendRow("Cache", cache, cacheColor)
            }
            StorageLegendRow("Managed downloads (tracked)", downloads.coerceAtLeast(0L),
                downloadsColor)
            Text("Managed downloads are shown separately, not added to the storage total. " +
                "Internal downloads can already be part of app data, while downloads " +
                "on an SD card aren't included in the internal-storage bar.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
            Text("'Other' includes Android system files and other apps. " +
                "Available space is Android's estimate and can include reclaimable cache.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun StorageLegendRow(label: String, bytes: Long, color: Color) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Surface(modifier = Modifier.size(12.dp), color = color,
            shape = RoundedCornerShape(3.dp)) { }
        Spacer(Modifier.width(12.dp))
        Text(label, modifier = Modifier.weight(1f))
        Text(formatBytes(context, bytes), fontWeight = FontWeight.SemiBold)
    }
}

@kotlinx.serialization.Serializable
private data class BlockedUser(val username: String = "", val name: String? = null)

@kotlinx.serialization.Serializable
private data class BlockedUsers(val users: List<BlockedUser> = emptyList())

/** Settings › Blocked users: the people this account blocks (socialgraph), each with Unblock. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun BlockedUsersSheet(onDismiss: () -> Unit) {
    val graph = com.taehagen.spotifygood.ui.components.rememberAppGraph()
    val scope = rememberCoroutineScope()
    var users by remember { mutableStateOf<List<BlockedUser>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    suspend fun load() {
        runCatching { graph.rpc.callOffMain<BlockedUsers>("catalog.blockedUsers") }
            .onSuccess { users = it.users; error = null }
            .onFailure { error = it.message?.take(160) ?: "Unable to load blocked users" }
    }
    LaunchedEffect(Unit) { load() }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("Blocked users", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        val list = users
        when {
            error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(20.dp))
            list == null -> androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp))
            list.isEmpty() -> Text("You haven't blocked anyone.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
            else -> list.forEach { u ->
                ListItem(
                    headlineContent = { Text(u.name ?: u.username) },
                    supportingContent = u.name?.let { { Text(u.username) } },
                    trailingContent = {
                        TextButton(onClick = {
                            scope.launch {
                                runCatching {
                                    graph.rpc.callOffMain<Boolean>("catalog.setBlocked", kotlinx.serialization.json.buildJsonObject {
                                        put("username", kotlinx.serialization.json.JsonPrimitive(u.username)); put("blocked", kotlinx.serialization.json.JsonPrimitive(false))
                                    })
                                }.onFailure { error = it.message?.take(160) }
                                load()
                            }
                        }) { Text("Unblock") }
                    },
                )
            }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(24.dp))
    }
}
