package com.taehagen.spotifygood.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.taehagen.spotifygood.data.settings.LibraryView
import com.taehagen.spotifygood.data.settings.PinsLayout
import com.taehagen.spotifygood.data.settings.Settings

/** What a layout option's little phone shows. */
private enum class LayoutPicture { LIST, GRID, COMPACT }

/**
 * Spotify's "Library layout" sheet: List or Grid for the library, and the "Pins section" (pinned
 * items in a shelf of their own) with its List / Grid / Compact layout. Each choice applies at once.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryLayoutSheet(
    view: LibraryView,
    pinsShelf: Boolean,
    pinsLayout: PinsLayout,
    onDismiss: () -> Unit,
    onChange: ((Settings) -> Settings) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                "Library layout",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 12.dp),
            )
            HorizontalDivider()
            OptionsCard {
                LayoutOption("List", LayoutPicture.LIST, view == LibraryView.LIST) {
                    onChange { it.copy(libraryView = LibraryView.LIST) }
                }
                LayoutOption("Grid", LayoutPicture.GRID, view == LibraryView.GRID) {
                    onChange { it.copy(libraryView = LibraryView.GRID) }
                }
            }
            HorizontalDivider()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { onChange { it.copy(libraryPinsShelf = !pinsShelf) } }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Pins section", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Show your pinned items in a separate shelf",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = pinsShelf, onCheckedChange = { on -> onChange { it.copy(libraryPinsShelf = on) } })
            }
            if (pinsShelf) {
                OptionsCard {
                    LayoutOption("List", LayoutPicture.LIST, pinsLayout == PinsLayout.LIST) {
                        onChange { it.copy(libraryPinsLayout = PinsLayout.LIST) }
                    }
                    LayoutOption("Grid", LayoutPicture.GRID, pinsLayout == PinsLayout.GRID) {
                        onChange { it.copy(libraryPinsLayout = PinsLayout.GRID) }
                    }
                    LayoutOption("Compact", LayoutPicture.COMPACT, pinsLayout == PinsLayout.COMPACT) {
                        onChange { it.copy(libraryPinsLayout = PinsLayout.COMPACT) }
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionsCard(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
        ) { content() }
    }
}

@Composable
private fun LayoutOption(label: String, picture: LayoutPicture, selected: Boolean, onSelect: () -> Unit) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onSelect).padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Phone(picture, tint)
        Spacer(Modifier.height(10.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = tint)
        RadioButton(selected = selected, onClick = onSelect)
    }
}

/** A phone outline with what the layout looks like inside: lines, a 3×2 grid or a tighter 4×3 one. */
@Composable
private fun Phone(picture: LayoutPicture, tint: Color) {
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier.size(width = 32.dp, height = 58.dp).border(1.5.dp, tint, RoundedCornerShape(5.dp)).padding(top = 6.dp),
    ) {
        when (picture) {
            LayoutPicture.LIST -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(3) { Box(Modifier.size(width = 20.dp, height = 3.dp).background(tint, RoundedCornerShape(1.dp))) }
            }
            LayoutPicture.GRID -> Cells(rows = 2, columns = 3, cell = 6.dp, gap = 1.5.dp, tint = tint)
            LayoutPicture.COMPACT -> Cells(rows = 3, columns = 4, cell = 4.5.dp, gap = 1.dp, tint = tint)
        }
    }
}

@Composable
private fun Cells(rows: Int, columns: Int, cell: Dp, gap: Dp, tint: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                repeat(columns) { Box(Modifier.width(cell).height(cell).background(tint, RoundedCornerShape(1.dp))) }
            }
        }
    }
}
