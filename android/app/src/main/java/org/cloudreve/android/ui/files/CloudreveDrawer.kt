package org.cloudreve.android.ui.files

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cloudreve.android.R
import org.cloudreve.android.api.CapacityResponse
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.ui.theme.CloudreveCard
import org.cloudreve.android.util.CrUri

/**
 * Navigation drawer mirroring Cloudreve Web's AppDrawer: brand header, connected
 * drives with route pills, library categories, workspace destinations, and
 * pinned StorageSummary at the bottom.
 */
@Composable
fun CloudreveDrawer(
    state: FilesUiState,
    onSelectMyFiles: () -> Unit,
    onSelectCategory: (Category) -> Unit,
    onSelectTab: (AppTab) -> Unit,
    onSwitchDrive: (String) -> Unit,
    onShowAllDrives: () -> Unit,
    onAddDrive: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
        drawerContentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.width(304.dp),
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                .statusBarsPadding(),
        ) {
            // Brand header
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(R.drawable.ic_launcher_monochrome),
                            contentDescription = "Cloudreve",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        "Cloudreve",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val host = state.activeRoute?.let { hostLabel(it.activeUrl) } ?: state.serverHost
                    if (host.isNotBlank()) {
                        Text(
                            host,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                state.activeRoute?.let { RouteBadge(it) }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                // Connected drives
                DrawerSectionTitle("Drives")
                if (state.accounts.size > 1) {
                    DrawerItem(
                        label = "All drives overview",
                        icon = Icons.Rounded.Layers,
                        selected = state.showAllDrives,
                        onClick = onShowAllDrives,
                    )
                }
                state.accounts.forEach { acc ->
                    val accent = Color(acc.accentColor)
                    val selected = !state.showAllDrives && acc.id == state.activeAccountId
                    val route = state.routes[acc.id]
                    NavigationDrawerItem(
                        selected = selected,
                        onClick = { onSwitchDrive(acc.id) },
                        icon = {
                            Box(
                                Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(accent),
                            )
                        },
                        label = {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    acc.displayLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (route != null) RouteBadge(route)
                            }
                        },
                        badge = {
                            if (selected) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "Active",
                                    tint = accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = drawerItemColors(),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp),
                    )
                }
                DrawerItem(
                    label = "Add server",
                    icon = Icons.Rounded.Add,
                    selected = false,
                    iconTint = MaterialTheme.colorScheme.primary,
                    onClick = onAddDrive,
                )

                HorizontalDivider(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                // Library
                DrawerSectionTitle("Library")
                val inFiles = state.activeTab == AppTab.FILES && !state.showAllDrives
                DrawerItem(
                    label = CrUri.ROOT_LABEL,
                    icon = Icons.Rounded.Folder,
                    selected = inFiles && state.category == null,
                    onClick = onSelectMyFiles,
                )
                DrawerItem(
                    label = Category.RECENT.label,
                    icon = Icons.Rounded.History,
                    selected = inFiles && state.category == Category.RECENT,
                    onClick = { onSelectCategory(Category.RECENT) },
                )
                DrawerItem(
                    label = Category.IMAGES.label,
                    icon = Icons.Rounded.Image,
                    selected = inFiles && state.category == Category.IMAGES,
                    onClick = { onSelectCategory(Category.IMAGES) },
                )
                DrawerItem(
                    label = Category.VIDEOS.label,
                    icon = Icons.Rounded.Videocam,
                    selected = inFiles && state.category == Category.VIDEOS,
                    onClick = { onSelectCategory(Category.VIDEOS) },
                )
                DrawerItem(
                    label = Category.AUDIO.label,
                    icon = Icons.Rounded.AudioFile,
                    selected = inFiles && state.category == Category.AUDIO,
                    onClick = { onSelectCategory(Category.AUDIO) },
                )
                DrawerItem(
                    label = Category.DOCUMENTS.label,
                    icon = Icons.Rounded.Description,
                    selected = inFiles && state.category == Category.DOCUMENTS,
                    onClick = { onSelectCategory(Category.DOCUMENTS) },
                )
                DrawerItem(
                    label = Category.TRASH.label,
                    icon = Icons.Rounded.DeleteOutline,
                    selected = inFiles && state.category == Category.TRASH,
                    onClick = { onSelectCategory(Category.TRASH) },
                )

                HorizontalDivider(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                // Workspace
                DrawerSectionTitle("Workspace")
                DrawerItem(
                    label = "My Shares",
                    icon = Icons.Rounded.Link,
                    selected = state.activeTab == AppTab.SHARES,
                    onClick = { onSelectTab(AppTab.SHARES) },
                )
                DrawerItem(
                    label = "Downloads & Offline",
                    icon = Icons.Rounded.DownloadDone,
                    selected = state.activeTab == AppTab.OFFLINE,
                    badge = state.savedItemCount.takeIf { it > 0 }?.toString(),
                    onClick = { onSelectTab(AppTab.OFFLINE) },
                )
                DrawerItem(
                    label = "Tasks & Sync",
                    icon = Icons.Rounded.Sync,
                    selected = state.activeTab == AppTab.ACTIVITY,
                    badge = state.activeTransferCount.takeIf { it > 0 }?.toString(),
                    onClick = { onSelectTab(AppTab.ACTIVITY) },
                )
                DrawerItem(
                    label = "Settings",
                    icon = Icons.Rounded.Settings,
                    selected = false,
                    onClick = onOpenSettings,
                )
            }

            // Pinned StorageSummary matching Web StorageSummary.tsx
            state.capacity?.let { cap ->
                StorageSummaryCard(
                    capacity = cap,
                    label = state.activeAccount?.displayLabel ?: "Storage",
                    accent = state.activeAccount?.let { Color(it.accentColor) } ?: MaterialTheme.colorScheme.primary,
                    onClick = onSelectMyFiles,
                )
            }
        }
    }
}

@Composable
private fun DrawerSectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
    )
}

@Composable
private fun DrawerItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    badge: String? = null,
    iconTint: Color? = null,
    onClick: () -> Unit,
) {
    NavigationDrawerItem(
        selected = selected,
        onClick = onClick,
        icon = {
            Icon(
                icon,
                contentDescription = null,
                tint = iconTint ?: if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        },
        label = {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        badge = badge?.let {
            {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                ) {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        },
        shape = RoundedCornerShape(12.dp),
        colors = drawerItemColors(),
        modifier = Modifier.height(44.dp).padding(horizontal = 12.dp, vertical = 1.dp),
    )
}

@Composable
private fun drawerItemColors() = NavigationDrawerItemDefaults.colors(
    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
    unselectedContainerColor = Color.Transparent,
    selectedTextColor = MaterialTheme.colorScheme.primary,
    unselectedTextColor = MaterialTheme.colorScheme.onSurface,
    selectedIconColor = MaterialTheme.colorScheme.primary,
    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun StorageSummaryCard(
    capacity: CapacityResponse,
    label: String,
    accent: Color,
    onClick: () -> Unit,
) {
    val fraction = if (capacity.total > 0) (capacity.used.toFloat() / capacity.total.toFloat()).coerceIn(0f, 1f) else 0f
    Box(Modifier.padding(12.dp)) {
        CloudreveCard(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier
                    .clickable(onClick = onClick)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(fraction * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { fraction },
                    color = accent,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                )
                Text(
                    "${formatSize(capacity.used)} of ${formatSize(capacity.total)} used",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
