package com.example

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.VideogameAsset
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.VideogameAsset
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.AppTab
import com.example.ui.MainUiState
import com.example.ui.MainViewModel
import com.example.ui.screens.BuildCockpitScreen
import com.example.ui.screens.PackageInspectorScreen
import com.example.ui.screens.VfsScreen
import com.example.ui.screens.ViewportScreen
import com.example.ui.theme.EnforcerPortTheme
import com.example.ui.theme.ObsidianBg

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(ObsidianBg.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(ObsidianBg.toArgb())
        )
        setContent {
            EnforcerPortTheme {
                EnforcerAppShell(viewModel = viewModel)
            }
        }
    }
}

private data class NavDest(
    val tab: AppTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val NAV_DESTINATIONS = listOf(
    NavDest(AppTab.VIEWPORT, R.string.nav_viewport, Icons.Filled.VideogameAsset, Icons.Outlined.VideogameAsset, "nav_viewport"),
    NavDest(AppTab.VFS, R.string.nav_vfs, Icons.Filled.Folder, Icons.Outlined.Folder, "nav_vfs"),
    NavDest(AppTab.PACKAGE, R.string.nav_package, Icons.Filled.DataObject, Icons.Outlined.DataObject, "nav_package"),
    NavDest(AppTab.BUILD, R.string.nav_build, Icons.Filled.Build, Icons.Outlined.Build, "nav_build")
)

@Composable
private fun EnforcerAppShell(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Explicit ACTION_OPEN_DOCUMENT_TREE intent requesting persistable read grant
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val treeUri = data?.data
            if (treeUri != null) {
                viewModel.onSafFolderPicked(treeUri, data.flags)
            }
        }
    }

    val packagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.inspectPackageUri(uri)
        }
    }

    val launchFolderPicker = {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
        }
        folderPickerLauncher.launch(intent)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        if (useRail) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
            ) {
                NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                    NAV_DESTINATIONS.forEach { dest ->
                        val selected = state.activeTab == dest.tab
                        NavigationRailItem(
                            selected = selected,
                            onClick = { viewModel.selectTab(dest.tab) },
                            icon = {
                                Icon(
                                    imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                    contentDescription = stringResource(dest.labelRes)
                                )
                            },
                            label = { Text(stringResource(dest.labelRes)) },
                            modifier = Modifier.testTag(dest.testTag)
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f)) {
                    ActiveTabContent(
                        state = state,
                        viewModel = viewModel,
                        onSelectSafFolder = launchFolderPicker,
                        onPickPackage = { packagePickerLauncher.launch(arrayOf("*/*")) }
                    )
                }
            }
        } else {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                bottomBar = {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        NAV_DESTINATIONS.forEach { dest ->
                            val selected = state.activeTab == dest.tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(dest.tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    ActiveTabContent(
                        state = state,
                        viewModel = viewModel,
                        onSelectSafFolder = launchFolderPicker,
                        onPickPackage = { packagePickerLauncher.launch(arrayOf("*/*")) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveTabContent(
    state: MainUiState,
    viewModel: MainViewModel,
    onSelectSafFolder: () -> Unit,
    onPickPackage: () -> Unit
) {
    when (state.activeTab) {
        AppTab.VIEWPORT -> {
            val maps = state.vfsEntries
                .filter { it.isMapFile }
                .sortedWith(compareBy({ if (it.extension == ".xcm") 0 else 1 }, { it.virtualPath }))
            ViewportScreen(
                telemetry = state.telemetry,
                showGrid = state.showGrid,
                isPaused = state.isPaused,
                bspScene = state.activeBspScene,
                bspTextures = state.activeBspTextures,
                activeWorld = state.activeWorld,
                bootDiagnostics = state.bootDiagnostics,
                controlMode = state.controlMode,
                hudSnapshot = state.hudSnapshot,
                renderMode = state.renderMode,
                availableMaps = maps,
                onTelemetryUpdate = viewModel::updateTelemetry,
                onHudUpdate = viewModel::updateHudSnapshot,
                onToggleControlMode = viewModel::toggleControlMode,
                onToggleGrid = viewModel::toggleGrid,
                onTogglePaused = viewModel::togglePaused,
                onCycleRenderMode = viewModel::cycleRenderMode,
                onSelectMap = { entry -> viewModel.loadMapFromVfs(entry) },
                onBootEntry = { viewModel.bootEntryLevel(autoTriggered = false) },
                onClearBsp = viewModel::clearActiveBsp
            )
        }
        AppTab.VFS -> VfsScreen(
            state = state,
            onSelectFolderUri = onSelectSafFolder,
            onRescanFolder = viewModel::rescanActiveFolder,
            onForgetFolder = viewModel::forgetSavedFolder,
            onSelectFolder = viewModel::setFolderFilter,
            onLookupQueryChange = viewModel::updateVfsLookupQuery,
            onInspectEntry = viewModel::inspectVfsEntry,
            onLoadMap = viewModel::loadMapFromVfs
        )
        AppTab.PACKAGE -> PackageInspectorScreen(
            state = state,
            onPickPackageFile = onPickPackage,
            onVerifyFolder = viewModel::verifyFolderPackages,
            onInspectVfsEntry = viewModel::inspectVfsEntry,
            onLoadBsp = viewModel::loadCurrentPackageBspIntoViewport,
            onFilterChange = viewModel::updatePackageFilter
        )
        AppTab.BUILD -> BuildCockpitScreen(
            state = state,
            onRunSelfTest = viewModel::runSelfTest
        )
    }
}
