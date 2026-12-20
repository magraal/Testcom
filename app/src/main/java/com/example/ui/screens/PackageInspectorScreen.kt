package com.example.ui.screens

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
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.example.engine.Ue1DecodedTexture
import com.example.engine.Ue1HeaderVerification
import com.example.engine.Ue1PackageReport
import com.example.engine.Ue1TextureDecoder
import com.example.engine.Ue1Vfs
import com.example.engine.VfsEntry
import com.example.ui.MainUiState
import com.example.ui.components.StatusBadge
import java.util.Locale

private enum class PackageSubTab { HEADER, TEXTURES, NAMES, EXPORTS, IMPORTS, HEX }

@Composable
fun PackageInspectorScreen(
    state: MainUiState,
    onPickPackageFile: () -> Unit,
    onVerifyFolder: () -> Unit,
    onInspectVfsEntry: (VfsEntry) -> Unit,
    onLoadBsp: () -> Unit,
    onFilterChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var subTab by remember { mutableStateOf(PackageSubTab.HEADER) }
    val report = state.packageReport
    val filter = state.packageTableFilter.trim().lowercase(Locale.US)
    val folderPackages = remember(state.vfsEntries) {
        state.vfsEntries.filter { it.isUe1Package }
    }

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
                        text = stringResource(R.string.pkg_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.pkg_subtitle),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = onVerifyFolder,
                        enabled = !state.isVerifyingFolder && folderPackages.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("verify_folder_packages_button")
                    ) {
                        Icon(Icons.Filled.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.pkg_verify_folder), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onPickPackageFile,
                        modifier = Modifier.testTag("pick_package_button")
                    ) {
                        Icon(Icons.Filled.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            }

            if (state.isVerifyingFolder || state.isParsingPackage) {
                item {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            // Batch header verification results directly from selected SAF folder
            if (state.verificationSummary.isNotEmpty() || state.headerVerifications.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.pkg_folder_packages_title),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (state.verificationSummary.isNotEmpty()) {
                                Text(
                                    text = state.verificationSummary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (state.headerVerifications.isNotEmpty()) {
                                Text(
                                    text = "Tap any row to read full bytes and decode Name / Import / Export tables.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                items(state.headerVerifications, key = { "hv_${it.entry.virtualPath}" }) { hv ->
                    HeaderVerificationRow(
                        result = hv,
                        onClick = { onInspectVfsEntry(hv.entry) }
                    )
                }
            }

            if (report == null && !state.isParsingPackage && state.headerVerifications.isEmpty()) {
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
                                imageVector = Icons.Filled.DataObject,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.pkg_empty_title),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.pkg_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (report != null) {
                item {
                    PackageStatusBanner(report)
                }

                val hasBspModel = report.fileLabel.endsWith(".xcm", ignoreCase = true) ||
                    report.fileLabel.endsWith(".unr", ignoreCase = true) ||
                    (report.valid && report.exports.any { it.classLabel == "Model" || it.classLabel == "Polys" })
                if (hasBspModel) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onLoadBsp,
                                    enabled = !state.isLoadingBsp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("load_bsp_viewport_button")
                                ) {
                                    Icon(Icons.Filled.ViewInAr, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (state.isLoadingBsp) stringResource(R.string.pkg_loading_bsp)
                                        else stringResource(R.string.pkg_load_bsp)
                                    )
                                }
                                if (state.isLoadingBsp) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                if (!state.bspLoadError.isNullOrBlank()) {
                                    Text(
                                        text = state.bspLoadError,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                } else if (state.bspLoadStatus.isNotBlank()) {
                                    Text(
                                        text = state.bspLoadStatus,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            }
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
                        FilterChip(
                            selected = subTab == PackageSubTab.HEADER,
                            onClick = { subTab = PackageSubTab.HEADER },
                            label = { Text(stringResource(R.string.pkg_tab_summary)) }
                        )
                        FilterChip(
                            selected = subTab == PackageSubTab.TEXTURES,
                            onClick = { subTab = PackageSubTab.TEXTURES },
                            label = { Text("${stringResource(R.string.pkg_tab_textures)} (${state.inspectedTextures.size})") }
                        )
                        FilterChip(
                            selected = subTab == PackageSubTab.NAMES,
                            onClick = { subTab = PackageSubTab.NAMES },
                            label = { Text("${stringResource(R.string.pkg_tab_names)} (${report.names.size})") }
                        )
                        FilterChip(
                            selected = subTab == PackageSubTab.EXPORTS,
                            onClick = { subTab = PackageSubTab.EXPORTS },
                            label = { Text("${stringResource(R.string.pkg_tab_exports)} (${report.exports.size})") }
                        )
                        FilterChip(
                            selected = subTab == PackageSubTab.IMPORTS,
                            onClick = { subTab = PackageSubTab.IMPORTS },
                            label = { Text("${stringResource(R.string.pkg_tab_imports)} (${report.imports.size})") }
                        )
                        FilterChip(
                            selected = subTab == PackageSubTab.HEX,
                            onClick = { subTab = PackageSubTab.HEX },
                            label = { Text(stringResource(R.string.pkg_tab_hex)) }
                        )
                    }
                }

                if (subTab in setOf(PackageSubTab.NAMES, PackageSubTab.EXPORTS, PackageSubTab.IMPORTS)) {
                    item {
                        OutlinedTextField(
                            value = state.packageTableFilter,
                            onValueChange = onFilterChange,
                            label = { Text(stringResource(R.string.pkg_filter_hint)) },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pkg_filter_input")
                        )
                    }
                }

                when (subTab) {
                    PackageSubTab.HEADER -> item { PackageHeaderCard(report) }
                    PackageSubTab.TEXTURES -> {
                        if (state.inspectedTextures.isEmpty()) {
                            item {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = stringResource(R.string.pkg_textures_empty),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                        } else {
                            val pairs = state.inspectedTextures.chunked(2)
                            items(pairs, key = { pair -> "tx_${pair.first().key}" }) { row ->
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    row.forEach { tex ->
                                        P8TexturePreviewCard(
                                            texture = tex,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (row.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                    PackageSubTab.HEX -> item { HexDumpCard(report.headerPreviewHex) }
                    PackageSubTab.NAMES -> {
                        val rows = report.names.filter { filter.isEmpty() || it.name.lowercase(Locale.US).contains(filter) }
                        items(rows, key = { "n_${it.index}" }) { entry ->
                            TableRowCard(
                                indexLabel = "#${entry.index}",
                                title = entry.name,
                                subtitle = String.format(Locale.US, "Flags: 0x%08X", entry.flags.toInt())
                            )
                        }
                    }
                    PackageSubTab.EXPORTS -> {
                        val rows = report.exports.filter {
                            filter.isEmpty() ||
                                it.objectName.lowercase(Locale.US).contains(filter) ||
                                it.classLabel.lowercase(Locale.US).contains(filter)
                        }
                        items(rows, key = { "e_${it.index}" }) { entry ->
                            TableRowCard(
                                indexLabel = "#${entry.index}",
                                title = "${entry.objectName} (${entry.classLabel})",
                                subtitle = String.format(
                                    Locale.US,
                                    "Size: %d B · Offset: 0x%X · Flags: 0x%08X",
                                    entry.serialSize,
                                    entry.serialOffset,
                                    entry.objectFlags.toInt()
                                )
                            )
                        }
                    }
                    PackageSubTab.IMPORTS -> {
                        val rows = report.imports.filter {
                            filter.isEmpty() ||
                                it.objectName.lowercase(Locale.US).contains(filter) ||
                                it.className.lowercase(Locale.US).contains(filter)
                        }
                        items(rows, key = { "i_${it.index}" }) { entry ->
                            TableRowCard(
                                indexLabel = "#${entry.index}",
                                title = "${entry.objectName} (${entry.classPackage}.${entry.className})",
                                subtitle = "Outer Package Ref: ${entry.packageRef}"
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderVerificationRow(
    result: Ue1HeaderVerification,
    onClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            when {
                result.version69Match -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)
                result.magicMatches -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                else -> MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.entry.virtualPath,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (result.error.isNotEmpty()) {
                        result.error
                    } else {
                        "${result.tagHex}  ·  v${result.packageVersion} / lic ${result.licenseeVersion}  ·  ${Ue1Vfs.formatBytes(result.entry.sizeBytes)}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (result.error.isNotEmpty()) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            StatusBadge(
                text = when {
                    result.version69Match -> "OK v69"
                    result.magicMatches -> "v${result.packageVersion}"
                    else -> "BAD"
                },
                accentColor = when {
                    result.version69Match -> MaterialTheme.colorScheme.tertiary
                    result.magicMatches -> MaterialTheme.colorScheme.secondary
                    else -> MaterialTheme.colorScheme.error
                },
                containerColor = when {
                    result.version69Match -> MaterialTheme.colorScheme.tertiaryContainer
                    result.magicMatches -> MaterialTheme.colorScheme.secondaryContainer
                    else -> MaterialTheme.colorScheme.errorContainer
                }
            )
        }
    }
}

@Composable
private fun PackageStatusBanner(report: Ue1PackageReport) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            if (report.valid) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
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
                    text = report.fileLabel.ifEmpty { "Unnamed package" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = Ue1Vfs.formatBytes(report.totalBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                StatusBadge(
                    text = if (report.magicMatches) stringResource(R.string.pkg_magic_valid)
                    else stringResource(R.string.pkg_magic_invalid),
                    accentColor = if (report.magicMatches) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.error,
                    containerColor = if (report.magicMatches) MaterialTheme.colorScheme.tertiaryContainer
                    else MaterialTheme.colorScheme.errorContainer
                )
                if (report.magicMatches) {
                    StatusBadge(
                        text = if (report.isTargetEnforcerVersion) stringResource(R.string.pkg_version_match)
                        else stringResource(R.string.pkg_version_diff),
                        accentColor = if (report.isTargetEnforcerVersion) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.secondary,
                        containerColor = if (report.isTargetEnforcerVersion) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.secondaryContainer
                    )
                }
                StatusBadge(
                    text = if (report.parsedByNdk) "NDK C++20" else "JVM PARSER",
                    accentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
            if (!report.valid && report.error.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = report.error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun PackageHeaderCard(report: Ue1PackageReport) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HeaderKvRow("Signature Tag", report.tagHex)
            HeaderKvRow("Package Version", "${report.packageVersion}  (target: 69 / build 420)")
            HeaderKvRow("Licensee Version", "${report.licenseeVersion}  (target: 0)")
            HeaderKvRow(
                "Package Flags",
                String.format(Locale.US, "0x%08X", report.packageFlags.toInt()) +
                    if (report.decodedFlags.isNotEmpty()) "  [${report.decodedFlags.joinToString(", ")}]" else ""
            )
            HeaderKvRow("GUID", report.guid.ifEmpty { "—" })
            HeaderKvRow("Name Table", String.format(Locale.US, "%d entries @ 0x%X", report.nameCount, report.nameOffset))
            HeaderKvRow("Export Table", String.format(Locale.US, "%d entries @ 0x%X", report.exportCount, report.exportOffset))
            HeaderKvRow("Import Table", String.format(Locale.US, "%d entries @ 0x%X", report.importCount, report.importOffset))

            if (report.generations.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "GENERATIONS (${report.generations.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                report.generations.forEachIndexed { idx, gen ->
                    HeaderKvRow("Gen $idx", "Exports=${gen.exportCount}  ·  Names=${gen.nameCount}")
                }
            }
        }
    }
}

@Composable
private fun HeaderKvRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.58f)
        )
    }
}

@Composable
private fun TableRowCard(indexLabel: String, title: String, subtitle: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = indexLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.width(48.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun P8TexturePreviewCard(
    texture: Ue1DecodedTexture,
    modifier: Modifier = Modifier
) {
    val imageBitmap = remember(texture) {
        Ue1TextureDecoder.toBitmap(texture).asImageBitmap()
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.background)
            ) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = texture.name,
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.None,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Text(
                text = texture.name,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "${texture.width}×${texture.height} P8",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (texture.masked) {
                    StatusBadge(
                        text = "MASK",
                        accentColor = MaterialTheme.colorScheme.secondary,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                }
            }
            if (texture.paletteName.isNotEmpty()) {
                Text(
                    text = "PAL: ${texture.paletteName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun HexDumpCard(hexString: String) {
    val formatted = remember(hexString) {
        if (hexString.isEmpty()) return@remember "No bytes available."
        val bytes = hexString.chunked(2).mapNotNull { it.toIntOrNull(16) }
        buildString {
            var offset = 0
            while (offset < bytes.size) {
                append(String.format(Locale.US, "%04X: ", offset))
                val line = bytes.subList(offset, minOf(offset + 8, bytes.size))
                append(line.joinToString(" ") { String.format(Locale.US, "%02X", it) }.padEnd(24))
                append(" ")
                append(line.joinToString("") { b -> if (b in 32..126) b.toChar().toString() else "." })
                if (offset + 8 < bytes.size) append('\n')
                offset += 8
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "HEADER HEX DUMP (FIRST ${hexString.length / 2} BYTES)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.background)
                    .padding(10.dp)
            ) {
                Text(
                    text = formatted,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
