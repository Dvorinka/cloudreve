package org.cloudreve.android.ui.files

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.FileCopy
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cloudreve.android.ui.theme.CloudreveMark
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.SortBy
import org.cloudreve.android.data.SortOrder
import org.cloudreve.android.data.ViewMode
import org.cloudreve.android.network.RouteState
import org.cloudreve.android.util.CrUri
import java.net.URLDecoder

// ---- top bars -------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceTopBar(
    title: @Composable () -> Unit,
    onOpenMenu: (() -> Unit)?,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            title = title,
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                } else if (onOpenMenu != null) {
                    IconButton(onClick = onOpenMenu) {
                        Icon(Icons.Default.Menu, contentDescription = "Open menu")
                    }
                }
            },
            actions = actions,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun WorkspaceTitle(title: String, subtitle: String?) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun FolderTopBar(
    account: DriveAccount?,
    showingAllDrives: Boolean,
    onOpenMenu: () -> Unit,
    onOpenDrivePicker: () -> Unit,
    onBack: (() -> Unit)?,
    onSelect: () -> Unit,
    canSelect: Boolean,
    onRefresh: () -> Unit,
    onEmptyTrash: (() -> Unit)?,
    onSettings: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    WorkspaceTopBar(
        onOpenMenu = onOpenMenu,
        onBack = onBack,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CloudreveMark(Modifier.size(30.dp))
                if (account == null) {
                    Text("Cloudreve", style = MaterialTheme.typography.titleLarge)
                } else {
                    Surface(
                        onClick = onOpenDrivePicker,
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            if (!showingAllDrives) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(Color(account.accentColor)))
                            }
                            Text(
                                if (showingAllDrives) "All drives" else account.displayLabel,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(Icons.Default.KeyboardArrowDown, "Switch drive", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        },
        actions = {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More options")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Select items") },
                        enabled = canSelect,
                        leadingIcon = { Icon(Icons.Default.Checklist, null) },
                        onClick = { menuOpen = false; onSelect() },
                    )
                    DropdownMenuItem(
                        text = { Text("Refresh") },
                        leadingIcon = { Icon(Icons.Default.Refresh, null) },
                        onClick = { menuOpen = false; onRefresh() },
                    )
                    if (onEmptyTrash != null) {
                        DropdownMenuItem(
                            text = { Text("Empty trash", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Default.DeleteForever, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { menuOpen = false; onEmptyTrash() },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Settings") },
                        leadingIcon = { Icon(Icons.Default.Settings, null) },
                        onClick = { menuOpen = false; onSettings() },
                    )
                }
            }
        },
    )
}

@Composable
internal fun FolderCommands(onSearch: () -> Unit, onNew: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onNew != null) {
            Button(
                onClick = onNew,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("New")
            }
        }
        Surface(
            onClick = onSearch,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Text(
                    "Search files",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun FolderHeading(
    title: String,
    subtitle: String?,
    activeRoute: RouteState?,
    viewMode: ViewMode,
    sort: SortOrder?,
    onToggleView: (() -> Unit)?,
    onSort: (SortBy) -> Unit,
) {
    var sortOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null || activeRoute != null) {
                Row(
                    Modifier.padding(top = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    activeRoute?.let { RouteBadge(it) }
                }
            }
        }
        if (onToggleView != null || sort != null) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onToggleView != null) {
                        IconButton(onClick = onToggleView) {
                            Icon(
                                if (viewMode == ViewMode.LIST) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList,
                                contentDescription = if (viewMode == ViewMode.LIST) "Grid view" else "List view",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (sort != null) {
                        Box {
                            IconButton(onClick = { sortOpen = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, "Sort by", modifier = Modifier.size(20.dp))
                            }
                            DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                                SortBy.entries.forEach { by ->
                                    val active = sort.by == by
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                when (by) {
                                                    SortBy.NAME -> "Name"
                                                    SortBy.SIZE -> "Size"
                                                    SortBy.UPDATED -> "Date modified"
                                                    SortBy.CREATED -> "Date created"
                                                },
                                            )
                                        },
                                        leadingIcon = {
                                            if (active) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                                            else Box(Modifier.size(24.dp))
                                        },
                                        trailingIcon = {
                                            if (active) Icon(
                                                if (sort.ascending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                                contentDescription = if (sort.ascending) "Ascending" else "Descending",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        onClick = { sortOpen = false; onSort(by) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BreadcrumbBar(
    currentUri: String,
    onNavigate: (String) -> Unit,
    onMyFiles: () -> Unit,
) {
    val ancestors = remember(currentUri) {
        val parts = currentUri.removePrefix(CrUri.MY_PREFIX).trim('/').split('/')
        var path = CrUri.MY_PREFIX
        parts.dropLast(1).map { part ->
            path = "$path/$part"
            URLDecoder.decode(part, "UTF-8") to path
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onMyFiles) { Text(CrUri.ROOT_LABEL, maxLines = 1) }
        ancestors.forEach { (label, uri) ->
            Icon(Icons.Default.ChevronRight, null, modifier = Modifier.size(16.dp))
            TextButton(onClick = { onNavigate(uri) }) { Text(label, maxLines = 1) }
        }
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            CrUri.displayName(currentUri),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp),
            maxLines = 1,
        )
    }
}

@Composable
internal fun CategoryChipsRow(
    activeCategory: Category?,
    onMyFiles: () -> Unit,
    onCategory: (Category) -> Unit,
) {
    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
        selectedLabelColor = MaterialTheme.colorScheme.primary,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val items = listOf(
        null to "All",
        Category.RECENT to "Recent",
        Category.IMAGES to "Images",
        Category.VIDEOS to "Videos",
        Category.AUDIO to "Audio",
        Category.DOCUMENTS to "Documents",
        Category.TRASH to "Trash",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { (cat, label) ->
            val selected = activeCategory == cat
            FilterChip(
                selected = selected,
                onClick = { if (cat == null) onMyFiles() else onCategory(cat) },
                label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                shape = RoundedCornerShape(10.dp),
                colors = chipColors,
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selected,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    selectedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                ),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionTopBar(
    count: Int,
    total: Int,
    inTrash: Boolean,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onMove: () -> Unit,
    onCopy: () -> Unit,
    onCompress: (() -> Unit)? = null,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
) {
    TopAppBar(
        title = { Text("$count of $total selected") },
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Clear selection")
            }
        },
        actions = {
            IconButton(onClick = onSelectAll) {
                Icon(Icons.Default.SelectAll, contentDescription = "Select all")
            }
            if (inTrash) {
                IconButton(onClick = onRestore) {
                    Icon(Icons.Default.RestoreFromTrash, contentDescription = "Restore")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.DeleteForever, contentDescription = "Delete forever")
                }
            } else {
                onCompress?.let {
                    IconButton(onClick = it) {
                        Icon(Icons.Default.FolderZip, contentDescription = "Compress to ZIP")
                    }
                }
                IconButton(onClick = onMove) {
                    Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = "Move to")
                }
                IconButton(onClick = onCopy) {
                    Icon(Icons.Default.FileCopy, contentDescription = "Copy to")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete")
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    )
}
