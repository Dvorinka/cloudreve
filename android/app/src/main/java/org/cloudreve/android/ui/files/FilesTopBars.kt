package org.cloudreve.android.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FileCopy
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URLDecoder
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.SortBy
import org.cloudreve.android.data.SortOrder
import org.cloudreve.android.data.ViewMode
import org.cloudreve.android.network.RouteState
import org.cloudreve.android.ui.theme.CloudreveMark
import org.cloudreve.android.util.CrUri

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
    onSearch: () -> Unit,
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
                Modifier.heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = account != null, onClick = onOpenDrivePicker),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box {
                    CloudreveMark(Modifier.size(32.dp))
                    if (account != null && !showingAllDrives) {
                        Box(Modifier.align(Alignment.BottomEnd).size(11.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainer).padding(2.dp)
                            .clip(CircleShape).background(Color(account.accentColor)))
                    }
                }
                Text(
                    if (showingAllDrives) "All drives" else account?.displayLabel ?: "Cloudreve",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (account != null) {
                    Icon(Icons.Default.KeyboardArrowDown, "Switch drive", modifier = Modifier.size(20.dp))
                }
            }
        },
        actions = {
            IconButton(onClick = onSearch) {
                Icon(Icons.Default.Search, "Search files")
            }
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
internal fun FolderHeading(
    title: String,
    subtitle: String?,
    activeRoute: RouteState?,
    onNew: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                activeRoute?.let { RouteBadge(it) }
            }
        }
        if (onNew != null) {
            Button(
                onClick = onNew,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("New")
            }
        }
    }
}

@Composable
internal fun ListFilter(
    filter: String,
    onFilter: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = filter,
        onValueChange = onFilter,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = if (onSearch == null) ImeAction.Done else ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
        modifier = modifier.semantics { contentDescription = placeholder },
        decorationBox = { input ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (filter.isEmpty()) colors.surfaceContainerHigh else colors.primary.copy(alpha = 0.10f))
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.FilterList, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    if (filter.isEmpty()) {
                        Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1)
                    }
                    input()
                }
                if (filter.isNotEmpty()) {
                    IconButton(onClick = { onFilter("") }) { Icon(Icons.Default.Close, "Clear filter", Modifier.size(20.dp)) }
                }
            }
        },
    )
}

@Composable
internal fun FolderCommands(
    filter: String,
    onFilter: (String) -> Unit,
    onSearch: () -> Unit,
    viewMode: ViewMode,
    sort: SortOrder?,
    enabled: Boolean,
    synced: Boolean,
    onGallery: () -> Unit,
    onReset: () -> Unit,
    onToggleView: () -> Unit,
    onSort: (SortBy) -> Unit,
) {
    var sortOpen by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset folder view?") },
            text = { Text("Use the inherited layout, sorting and columns on all devices. Your files stay in place.") },
            confirmButton = {
                TextButton(enabled = enabled && synced, onClick = { confirmReset = false; onReset() }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ListFilter(filter, onFilter, "Filter list", Modifier.weight(1f).padding(end = 6.dp), onSearch)
        IconButton(enabled = enabled, onClick = onToggleView) {
            Icon(
                if (viewMode == ViewMode.LIST) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList,
                contentDescription = if (viewMode == ViewMode.LIST) "Grid view" else "List view",
                modifier = Modifier.size(20.dp),
            )
        }
        if (sort != null) {
            Box {
                TextButton(enabled = enabled, onClick = { sortOpen = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(
                        when (sort.by) {
                            SortBy.NAME -> "Name"
                            SortBy.SIZE -> "Size"
                            SortBy.UPDATED -> "Modified"
                            SortBy.CREATED -> "Created"
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        if (sort.ascending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                        contentDescription = if (sort.ascending) "Sort by, ascending" else "Sort by, descending",
                        modifier = Modifier.size(16.dp),
                    )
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
                            enabled = enabled,
                            onClick = { sortOpen = false; onSort(by) },
                        )
                    }
                    if (synced) {
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Gallery view") },
                            leadingIcon = { Icon(Icons.Default.Image, null) },
                            enabled = enabled && viewMode != ViewMode.GALLERY,
                            onClick = { sortOpen = false; onGallery() },
                        )
                        DropdownMenuItem(
                            text = { Text("Reset synced view") },
                            leadingIcon = { Icon(Icons.Default.History, null) },
                            enabled = enabled,
                            onClick = { sortOpen = false; confirmReset = true },
                        )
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
internal fun WorkspaceTabs(selectedIndex: Int, tabs: @Composable () -> Unit) {
    ScrollableTabRow(
        selectedTabIndex = selectedIndex,
        edgePadding = 0.dp,
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.primary,
        divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) },
        tabs = tabs,
    )
}

@Composable
internal fun WorkspaceTab(
    label: String,
    selected: Boolean,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Tab(
        selected = selected,
        onClick = onClick,
        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        selectedContentColor = MaterialTheme.colorScheme.primary,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(18.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
internal fun CategoryTabs(
    activeCategory: Category?,
    onMyFiles: () -> Unit,
    onCategory: (Category) -> Unit,
) {
    WorkspaceTabs(selectedIndex = activeCategory?.let { it.ordinal + 1 } ?: 0) {
        (listOf(null) + Category.entries).forEach { category ->
            val icon = when (category) {
                null -> Icons.Default.Folder
                Category.RECENT -> Icons.Default.History
                Category.IMAGES -> Icons.Default.Image
                Category.VIDEOS -> Icons.Default.Videocam
                Category.AUDIO -> Icons.Default.MusicNote
                Category.DOCUMENTS -> Icons.Default.Description
                Category.TRASH -> Icons.Default.Delete
            }
            WorkspaceTab(category?.label ?: "All", activeCategory == category, icon) {
                if (category == null) onMyFiles() else onCategory(category)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionTopBar(
    count: Int,
    total: Int,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
) {
    TopAppBar(
        title = { WorkspaceTitle("$count selected", "of $total items") },
        navigationIcon = {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Clear selection") }
        },
        actions = {
            TextButton(onClick = onSelectAll) {
                Icon(Icons.Default.SelectAll, null)
                Spacer(Modifier.width(6.dp))
                Text("Select all")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    )
}

@Composable
internal fun RowScope.FileShortcut(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, tint = tint)
        Text(label, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}

@Composable
internal fun SelectionActions(
    inTrash: Boolean,
    onMove: () -> Unit,
    onCopy: () -> Unit,
    onCompress: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(6.dp)) {
            if (inTrash) {
                FileShortcut(Icons.Default.RestoreFromTrash, "Restore", onRestore)
                FileShortcut(Icons.Default.DeleteForever, "Delete forever", onDelete, MaterialTheme.colorScheme.error)
            } else {
                FileShortcut(Icons.AutoMirrored.Filled.DriveFileMove, "Move to", onMove)
                FileShortcut(Icons.Default.FileCopy, "Copy to", onCopy)
                FileShortcut(Icons.Default.FolderZip, "Compress", onCompress)
                FileShortcut(Icons.Default.Delete, "Delete", onDelete, MaterialTheme.colorScheme.error)
            }
        }
    }
}
