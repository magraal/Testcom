package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.Ue1Vfs
import com.example.engine.VfsEntry
import com.example.ui.MainUiState
import com.example.ui.components.StatusBadge
import java.util.Locale

private val UE1_FOLDER_CHIPS = listOf(
    "" to "All",
    "system" to "System",
    "maps" to "Maps",
    "textures" to "Textures",
    "sounds" to "Sounds",
    "music" to "Music"
)

@Composable
fun VfsScreen(
    state: MainUiState,
    onSelectFolderUri: () -> Unit,
    onRescanFolder: () -> Unit,
    onForgetFolder: () -> Unit,
    onSelectFolder: (String) -> Unit,
    onLookupQueryChange: (String) -> Unit,
    onInspectEntry: (VfsEntry) -> Unit,
    onLoadMap: (VfsEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    var showForgetDialog by remember { mutableStateOf(false) }

    val filteredEntries = remember(state.vfsEntries, state.selectedFolder) {
        if (state.selectedFolder.isEmpty()) state.vfsEntries
        else state.vfsEntries.filter { it.folder == state.selectedFolder }
    }

    val hasSafUri = !state.safTreeUri.isNullOrBlank()

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column {
                    Text(
                        text = stringResource(R.string.vfs_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.vfs_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        1.dp,
                        if (hasSafUri) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                        else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (hasSafUri) "SAVED SAF TREE URI" else "STORAGE ACCESS FRAMEWORK",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (hasSafUri) {
                                StatusBadge(
                                    text = if (state.hasPersistedPermission) {
                                        stringResource(R.string.vfs_persisted_badge)
                                    } else {
                                        stringResource(R.string.vfs_session_badge)
                                    },
                                    accentColor = if (state.hasPersistedPermission) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.secondary
                                    },
                                    containerColor = if (state.hasPersistedPermission) {
                                        MaterialTheme.colorScheme.tertiaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = state.safTreeUri ?: "No folder selected yet (ACTION_OPEN_DOCUMENT_TREE)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = onSelectFolderUri,
                            enabled = !state.isImporting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("vfs_select_folder_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                if (hasSafUri) stringResource(R.string.vfs_import_folder)
                                else stringResource(R.string.vfs_select_folder)
                            )
                        }

                        if (hasSafUri) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedButton(
                                    onClick = onRescanFolder,
                                    enabled = !state.isImporting,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("vfs_rescan_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.vfs_rescan_folder))
                                }
                                OutlinedButton(
                                    onClick = { showForgetDialog = true },
                                    enabled = !state.isImporting,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("vfs_forget_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.LinkOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.vfs_forget_folder))
                                }
                            }
                        }

                        AnimatedVisibility(visible = state.isImporting) {
                            Column(modifier = Modifier.padding(top = 12.dp)) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = state.importStatusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        if (!state.isImporting && state.importStatusText.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = state.importStatusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }

                        state.importError?.let { err ->
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = state.vfsLookupQuery,
                    onValueChange = onLookupQueryChange,
                    label = { Text(stringResource(R.string.vfs_search_hint)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vfs_lookup_input")
                )
            }

            if (state.vfsLookupPerformed) {
                item {
                    val match = state.vfsLookupResult
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (match != null) MaterialTheme.colorScheme.tertiaryContainer
                                else MaterialTheme.colorScheme.errorContainer
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = if (match != null) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = if (match != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (match != null) {
                                stringResource(R.string.vfs_lookup_found, match.virtualPath)
                            } else {
                                stringResource(R.string.vfs_lookup_missing, state.vfsLookupQuery)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (match != null) MaterialTheme.colorScheme.onTertiaryContainer
                            else MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    UE1_FOLDER_CHIPS.forEach { (key, label) ->
                        val count = if (key.isEmpty()) state.vfsEntries.size
                        else state.vfsEntries.count { it.folder == key }
                        FilterChip(
                            selected = state.selectedFolder == key,
                            onClick = { onSelectFolder(key) },
                            label = { Text("$label ($count)") },
                            modifier = Modifier.testTag("vfs_filter_${key.ifEmpty { "all" }}")
                        )
                    }
                }
            }

            if (filteredEntries.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Inventory2,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.vfs_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.vfs_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(filteredEntries, key = { it.virtualPath }) { entry ->
                    VfsEntryRow(
                        entry = entry,
                        onClick = {
                            if (entry.isUe1Package) onInspectEntry(entry)
                        },
                        onLoadMap = { onLoadMap(entry) }
                    )
                }
            }
        }
    }

    if (showForgetDialog) {
        AlertDialog(
            onDismissRequest = { showForgetDialog = false },
            title = { Text(stringResource(R.string.vfs_clear_confirm_title)) },
            text = { Text(stringResource(R.string.vfs_clear_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForgetDialog = false
                        onForgetFolder()
                    }
                ) {
                    Text(
                        stringResource(R.string.vfs_confirm_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showForgetDialog = false }) {
                    Text(stringResource(R.string.vfs_cancel))
                }
            }
        )
    }
}

@Composable
private fun VfsEntryRow(
    entry: VfsEntry,
    onClick: () -> Unit,
    onLoadMap: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            if (entry.isMapFile) MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = entry.isUe1Package, onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                contentDescription = null,
                tint = when {
                    entry.isMapFile -> MaterialTheme.colorScheme.secondary
                    entry.isUe1Package -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.virtualPath,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${entry.fileName}  ·  ${Ue1Vfs.formatBytes(entry.sizeBytes)}" +
                        if (entry.isFromSaf) "  ·  SAF" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (entry.isMapFile) {
                IconButton(
                    onClick = onLoadMap,
                    modifier = Modifier.testTag("vfs_load_map_${entry.fileName.lowercase(Locale.US)}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.ViewInAr,
                        contentDescription = stringResource(R.string.vfs_load_map_desc),
                        tint = MaterialTheme.colorScheme.secondary
                    )
                }
            }
            if (entry.extension.isNotEmpty()) {
                StatusBadge(
                    text = if (entry.isMapFile) "${entry.extension.uppercase(Locale.US)} MAP"
                    else entry.extension.uppercase(Locale.US),
                    accentColor = when {
                        entry.isMapFile -> MaterialTheme.colorScheme.secondary
                        entry.isUe1Package -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    containerColor = when {
                        entry.isMapFile -> MaterialTheme.colorScheme.secondaryContainer
                        entry.isUe1Package -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                )
            }
        }
    }
}
