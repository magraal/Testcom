package com.example.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.engine.BspScene
import com.example.engine.ControlMode
import com.example.engine.EngineSelfTest
import com.example.engine.EngineTelemetry
import com.example.engine.NativeBridge
import com.example.engine.RenderMode
import com.example.engine.RepoFileItem
import com.example.engine.SelfTestCheck
import com.example.engine.SimHudSnapshot
import com.example.engine.Ue1ActorLoader
import com.example.engine.Ue1BootDiagnostics
import com.example.engine.Ue1BspParser
import com.example.engine.Ue1DecodedTexture
import com.example.engine.Ue1HeaderVerification
import com.example.engine.Ue1PackageParser
import com.example.engine.Ue1PackageReport
import com.example.engine.Ue1TextureDecoder
import com.example.engine.Ue1Vfs
import com.example.engine.Ue1WorldSnapshot
import com.example.engine.VfsEntry
import com.example.engine.XcmBspParser
import com.example.engine.XcmFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class AppTab { VIEWPORT, VFS, PACKAGE, BUILD }

data class MainUiState(
    val activeTab: AppTab = AppTab.VIEWPORT,
    val telemetry: EngineTelemetry = EngineTelemetry(usingNdk = NativeBridge.isLoaded),
    val showGrid: Boolean = true,
    val isPaused: Boolean = false,
    val safTreeUri: String? = null,
    val hasPersistedPermission: Boolean = false,
    val vfsRoot: String = "",
    val vfsEntries: List<VfsEntry> = emptyList(),
    val selectedFolder: String = "",
    val vfsLookupQuery: String = "",
    val vfsLookupResult: VfsEntry? = null,
    val vfsLookupPerformed: Boolean = false,
    val isImporting: Boolean = false,
    val importStatusText: String = "",
    val importError: String? = null,
    val packageReport: Ue1PackageReport? = null,
    val inspectedTextures: List<Ue1DecodedTexture> = emptyList(),
    val isParsingPackage: Boolean = false,
    val packageTableFilter: String = "",
    val activeBspScene: BspScene? = null,
    val activeBspTextures: List<Ue1DecodedTexture> = emptyList(),
    val activeWorld: Ue1WorldSnapshot? = null,
    val bootDiagnostics: Ue1BootDiagnostics = Ue1BootDiagnostics(),
    val controlMode: ControlMode = ControlMode.PLAY,
    val hudSnapshot: SimHudSnapshot = SimHudSnapshot(),
    val renderMode: RenderMode = RenderMode.TEXTURED,
    val isLoadingBsp: Boolean = false,
    val bspLoadStatus: String = "",
    val bspLoadError: String? = null,
    val isVerifyingFolder: Boolean = false,
    val headerVerifications: List<Ue1HeaderVerification> = emptyList(),
    val verificationSummary: String = "",
    val selfTestResults: List<SelfTestCheck> = emptyList(),
    val repoFiles: List<RepoFileItem> = DEFAULT_REPO_FILES
)

private const val SAF_PREFS_NAME = "enforcer_saf_prefs"
private const val KEY_TREE_URI = "saved_tree_uri"

private val DEFAULT_REPO_FILES = listOf(
    RepoFileItem(".github/workflows/build-apk.yml", "Cloud NDK APK build (arm64-v8a & armeabi-v7a)", "CI"),
    RepoFileItem("app/src/main/cpp/CMakeLists.txt", "C++20 CMake build + GLESv3 + 16KB page align", "NDK"),
    RepoFileItem("app/src/main/cpp/engine/common/binary_reader.cpp", "Little-endian FArchive, CompactIndex, FString", "C++"),
    RepoFileItem("app/src/main/cpp/engine/vfs/ue1_vfs.cpp", "Thread-safe case-insensitive UE1 VFS", "C++"),
    RepoFileItem("app/src/main/cpp/engine/ue1/ue1_package.cpp", "UE1 header 0x9E2A83C1 v69 & tables parser", "C++"),
    RepoFileItem("app/src/main/cpp/engine/ue1/ue1_bsp.cpp", "UModel BSP extractor & UE1→GLES3 coords", "C++"),
    RepoFileItem("app/src/main/cpp/engine/ue1/ue1_actors.cpp", "UE1 actor/object loader & script stubs", "C++"),
    RepoFileItem("app/src/main/cpp/engine/ue1/xcm_bsp_parser.cpp", ".xcm BSP parser (UModel, Polys & XCM1)", "C++"),
    RepoFileItem("app/src/main/cpp/engine/ue1/ue1_texture.cpp", "UPalette & TEXF_P8 → RGBA8 decoder", "C++"),
    RepoFileItem("app/src/main/cpp/engine/sim/enforcer_sim.cpp", "60Hz BSP collision, pawn, weapon & AI sim", "C++"),
    RepoFileItem("app/src/main/cpp/engine/renderer/gles3_renderer.cpp", "Textured GLES3 BSP renderer & overlay", "C++"),
    RepoFileItem("app/src/main/cpp/engine/jni_bridge.cpp", "JNI entry point binding Kotlin ↔ C++20", "JNI"),
    RepoFileItem("app/src/main/cpp/engine/native_activity_main.cpp", "Optional standalone NativeActivity + EGL loop", "EGL")
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val vfs = Ue1Vfs()
    private val dataRoot: File = Ue1Vfs.getDataRoot(application)
    private val prefs = application.getSharedPreferences(SAF_PREFS_NAME, Context.MODE_PRIVATE)

    private var lastInspectedBytes: ByteArray? = null
    private val _uiState = MutableStateFlow(MainUiState(vfsRoot = dataRoot.absolutePath))
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        restoreSavedSafFolder()
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun updateTelemetry(telemetry: EngineTelemetry) {
        _uiState.update { it.copy(telemetry = telemetry) }
    }

    fun toggleGrid() {
        _uiState.update { it.copy(showGrid = !it.showGrid) }
    }

    fun togglePaused() {
        _uiState.update { it.copy(isPaused = !it.isPaused) }
    }

    fun updateHudSnapshot(hud: SimHudSnapshot) {
        _uiState.update { it.copy(hudSnapshot = hud) }
    }

    fun toggleControlMode() {
        _uiState.update { it.copy(controlMode = it.controlMode.toggle()) }
    }

    fun cycleRenderMode() {
        _uiState.update { it.copy(renderMode = it.renderMode.next()) }
    }

    fun clearActiveBsp() {
        if (NativeBridge.isLoaded) {
            runCatching { NativeBridge.nativeClearBsp() }
        }
        _uiState.update {
            it.copy(
                activeBspScene = null,
                activeBspTextures = emptyList(),
                activeWorld = null,
                bspLoadStatus = "",
                bspLoadError = null
            )
        }
    }

    private fun restoreSavedSafFolder() {
        val context = getApplication<Application>()
        val savedUriStr = prefs.getString(KEY_TREE_URI, null)
        if (!savedUriStr.isNullOrBlank()) {
            val savedUri = runCatching { Uri.parse(savedUriStr) }.getOrNull()
            val hasGrant = savedUri != null && context.contentResolver.persistedUriPermissions.any {
                it.uri == savedUri && it.isReadPermission
            }
            if (savedUri != null && hasGrant) {
                mountSafTree(savedUri, isPersisted = true)
                return
            }
            // Clear stale URI if system permission was revoked externally
            prefs.edit().remove(KEY_TREE_URI).apply()
        }
        refreshLocalVfs()
    }

    private fun refreshLocalVfs() {
        viewModelScope.launch {
            val entries = withContext(Dispatchers.IO) { vfs.mount(dataRoot) }
            _uiState.update {
                it.copy(
                    vfsEntries = entries,
                    vfsRoot = dataRoot.absolutePath,
                    safTreeUri = null,
                    hasPersistedPermission = false
                )
            }
            if (entries.isNotEmpty()) {
                bootEntryLevel(autoTriggered = true)
            } else {
                val diag = Ue1BootDiagnostics(
                    entryMapFound = false,
                    warningLines = listOf("No SAF game folder linked yet. Select X-COM: Enforcer folder in VFS tab.")
                )
                Log.w("EnforcerBoot", "Startup: VFS empty — entry.xcm not found until game folder is mounted.")
                _uiState.update { it.copy(bootDiagnostics = diag) }
            }
        }
    }

    fun onSafFolderPicked(treeUri: Uri, resultFlags: Int) {
        val context = getApplication<Application>()
        val takeFlags = resultFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        val persisted = runCatching {
            val effectiveFlags = if (takeFlags != 0) takeFlags else Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, effectiveFlags)
            true
        }.getOrElse {
            false
        }

        if (persisted) {
            prefs.edit().putString(KEY_TREE_URI, treeUri.toString()).apply()
        }

        mountSafTree(treeUri, isPersisted = persisted)
    }

    fun rescanActiveFolder() {
        val uriStr = _uiState.value.safTreeUri
        if (!uriStr.isNullOrBlank()) {
            mountSafTree(Uri.parse(uriStr), isPersisted = _uiState.value.hasPersistedPermission)
        } else {
            refreshLocalVfs()
        }
    }

    private fun mountSafTree(treeUri: Uri, isPersisted: Boolean) {
        val context = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    safTreeUri = treeUri.toString(),
                    hasPersistedPermission = isPersisted,
                    vfsRoot = treeUri.toString(),
                    isImporting = true,
                    importError = null,
                    importStatusText = "Indexing SAF folder…",
                    headerVerifications = emptyList(),
                    verificationSummary = ""
                )
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    vfs.indexDocumentTree(context, treeUri) { fileName, count ->
                        _uiState.update {
                            it.copy(importStatusText = "Indexing $fileName ($count files)")
                        }
                    }
                }
            }
            result.onSuccess { entries ->
                _uiState.update {
                    it.copy(
                        isImporting = false,
                        vfsEntries = entries,
                        importStatusText = "Indexed ${entries.size} files",
                        importError = null
                    )
                }
                // Boot entry.xcm (and System/Maps diagnostics) automatically after SAF mount
                bootEntryLevel(autoTriggered = true)
                // Auto-verify headers of the first batch of UE1 packages when present
                val pkgEntries = entries.filter { it.isUe1Package }
                if (pkgEntries.isNotEmpty()) {
                    verifyFolderPackages()
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isImporting = false,
                        importStatusText = "",
                        importError = err.message ?: "Failed to read selected SAF folder."
                    )
                }
            }
        }
    }

    fun forgetSavedFolder() {
        val context = getApplication<Application>()
        val uriStr = _uiState.value.safTreeUri ?: prefs.getString(KEY_TREE_URI, null)
        if (!uriStr.isNullOrBlank()) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(uriStr),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        prefs.edit().remove(KEY_TREE_URI).apply()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { vfs.clearMemoryIndex() }
            _uiState.update {
                it.copy(
                    safTreeUri = null,
                    hasPersistedPermission = false,
                    vfsRoot = dataRoot.absolutePath,
                    vfsEntries = emptyList(),
                    vfsLookupResult = null,
                    vfsLookupPerformed = false,
                    importStatusText = "",
                    importError = null,
                    headerVerifications = emptyList(),
                    verificationSummary = "",
                    packageReport = null,
                    inspectedTextures = emptyList(),
                    activeBspScene = null,
                    activeBspTextures = emptyList(),
                    activeWorld = null,
                    bootDiagnostics = Ue1BootDiagnostics(),
                    bspLoadStatus = "",
                    bspLoadError = null
                )
            }
            lastInspectedBytes = null
            refreshLocalVfs()
        }
    }

    fun setFolderFilter(folder: String) {
        _uiState.update { it.copy(selectedFolder = folder) }
    }

    fun updateVfsLookupQuery(query: String) {
        val trimmed = query.trim()
        val match = if (trimmed.isNotEmpty()) vfs.resolve(trimmed) else null
        _uiState.update {
            it.copy(
                vfsLookupQuery = query,
                vfsLookupResult = match,
                vfsLookupPerformed = trimmed.isNotEmpty()
            )
        }
    }

    fun inspectVfsEntry(entry: VfsEntry) {
        val context = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeTab = AppTab.PACKAGE,
                    isParsingPackage = true,
                    packageTableFilter = "",
                    bspLoadError = null,
                    bspLoadStatus = "",
                    inspectedTextures = emptyList()
                )
            }
            val (rawBytes, report, decodedTex) = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = vfs.readEntryBytes(context, entry)
                    val parsed = Ue1PackageParser.parseWithBestBackend(bytes, entry.virtualPath)
                    val prefix = entry.fileName.substringBeforeLast('.').lowercase(Locale.ROOT)
                    val texList = if (parsed.valid) {
                        Ue1TextureDecoder.decodeAllP8Textures(bytes, parsed, prefix)
                    } else {
                        emptyList()
                    }
                    Triple(bytes, parsed, texList)
                }.getOrElse { err ->
                    Triple(
                        null,
                        Ue1PackageReport(
                            valid = false,
                            error = err.message ?: "Failed to read bytes from ${entry.fileName}.",
                            fileLabel = entry.virtualPath
                        ),
                        emptyList()
                    )
                }
            }
            lastInspectedBytes = rawBytes
            _uiState.update {
                it.copy(
                    packageReport = report,
                    inspectedTextures = decodedTex,
                    isParsingPackage = false
                )
            }
        }
    }

    fun verifyFolderPackages() {
        val context = getApplication<Application>()
        val packages = _uiState.value.vfsEntries.filter { it.isUe1Package }
        if (packages.isEmpty()) {
            _uiState.update {
                it.copy(
                    headerVerifications = emptyList(),
                    verificationSummary = "No .u, .xcm, .unr, .utx, .uax, or .umx files found in selected folder."
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(isVerifyingFolder = true, verificationSummary = "Reading real headers (${packages.size} files)…")
            }
            val results = withContext(Dispatchers.IO) {
                packages.map { entry ->
                    runCatching {
                        val header = vfs.readEntryHeaderBytes(context, entry, maxBytes = 64)
                        Ue1PackageParser.verifyHeaderBytes(entry, header)
                    }.getOrElse { err ->
                        Ue1HeaderVerification(
                            entry = entry,
                            validHeader = false,
                            tagHex = "0x00000000",
                            packageVersion = 0,
                            licenseeVersion = 0,
                            error = err.message ?: "Stream read failed"
                        )
                    }
                }
            }
            val magicOk = results.count { it.magicMatches }
            val v69Ok = results.count { it.version69Match }
            _uiState.update {
                it.copy(
                    isVerifyingFolder = false,
                    headerVerifications = results,
                    verificationSummary = "Verified ${results.size} files · $magicOk magic 0x9E2A83C1 · $v69Ok v69/lic0 matches"
                )
            }
        }
    }

    fun inspectPackageUri(uri: Uri) {
        val context = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeTab = AppTab.PACKAGE,
                    isParsingPackage = true,
                    packageTableFilter = "",
                    bspLoadError = null,
                    bspLoadStatus = "",
                    inspectedTextures = emptyList()
                )
            }
            val (rawBytes, report, decodedTex) = withContext(Dispatchers.IO) {
                runCatching {
                    val displayName = resolveDisplayName(uri) ?: uri.lastPathSegment ?: "package.u"
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to open selected document.")
                    val parsed = Ue1PackageParser.parseWithBestBackend(bytes, displayName)
                    val prefix = displayName.substringBeforeLast('.').lowercase(Locale.ROOT)
                    val texList = if (parsed.valid) {
                        Ue1TextureDecoder.decodeAllP8Textures(bytes, parsed, prefix)
                    } else {
                        emptyList()
                    }
                    Triple(bytes, parsed, texList)
                }.getOrElse { err ->
                    Triple(
                        null,
                        Ue1PackageReport(
                            valid = false,
                            error = err.message ?: "Failed to read selected file.",
                            fileLabel = uri.lastPathSegment ?: "unknown"
                        ),
                        emptyList()
                    )
                }
            }
            lastInspectedBytes = rawBytes
            _uiState.update {
                it.copy(
                    packageReport = report,
                    inspectedTextures = decodedTex,
                    isParsingPackage = false
                )
            }
        }
    }

    /**
     * Resolves and boots entry.xcm (fallback entry.unr) from the mounted SAF/VFS tree,
     * initializes LevelInfo/GameInfo and actors, and logs any missing classes/assets to logcat.
     */
    fun bootEntryLevel(autoTriggered: Boolean = false) {
        val entry = vfs.resolveMap("entry.xcm") ?: vfs.resolveMap("entry.unr")
        if (entry == null) {
            val world = Ue1ActorLoader.defaultWorld(
                mapLabel = "entry.xcm",
                vfs = vfs,
                referencedPackages = listOf("Core", "Engine", "Enforcer"),
                entryMapFound = false
            )
            val missingMsg = "entry.xcm not found in mounted SAF/VFS tree"
            val updatedDiag = world.diagnostics.copy(
                warningLines = listOf(missingMsg) + world.diagnostics.warningLines
            )
            Log.w("EnforcerBoot", missingMsg)
            _uiState.update {
                it.copy(
                    bootDiagnostics = updatedDiag,
                    activeWorld = it.activeWorld ?: world.copy(diagnostics = updatedDiag),
                    bspLoadStatus = if (!autoTriggered) missingMsg else it.bspLoadStatus
                )
            }
            return
        }
        Log.i("EnforcerBoot", "Booting entry level: ${entry.virtualPath}")
        loadMapFromVfs(entry, switchToViewport = !autoTriggered, isEntryBoot = true)
    }

    fun loadMapFromVfs(
        entry: VfsEntry,
        switchToViewport: Boolean = true,
        isEntryBoot: Boolean = entry.fileName.startsWith("entry.", ignoreCase = true)
    ) {
        val context = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingBsp = true,
                    bspLoadError = null,
                    bspLoadStatus = "Loading ${entry.fileName} via VFS…"
                )
            }

            data class LoadedMapBundle(
                val bytes: ByteArray,
                val parsed: XcmBspParser.XcmParseResult,
                val textures: List<Ue1DecodedTexture>,
                val world: Ue1WorldSnapshot
            )

            val outcome = withContext(Dispatchers.IO) {
                val (parsed, mapBytes) = XcmBspParser.loadFromVfs(context, vfs, entry.virtualPath)
                if (!parsed.ok || parsed.scene == null || mapBytes == null) {
                    return@withContext Result.failure<LoadedMapBundle>(
                        IllegalStateException(parsed.error.ifEmpty { "Failed to parse ${entry.fileName}." })
                    )
                }
                val textures = XcmBspParser.collectTexturesFromVfs(context, vfs, mapBytes, parsed)
                val world = Ue1ActorLoader.loadWorld(
                    rawBytes = mapBytes,
                    pkg = parsed.packageReport,
                    mapLabel = entry.virtualPath,
                    vfs = vfs,
                    referencedPackages = parsed.referencedPackages,
                    boundsCenter = parsed.scene.boundsCenter,
                    entryMapFound = isEntryBoot
                )
                if (NativeBridge.isLoaded) {
                    runCatching {
                        NativeBridge.nativeLoadXcmFromBytes(mapBytes, entry.virtualPath)
                    }
                }
                Result.success(LoadedMapBundle(mapBytes, parsed, textures, world))
            }

            outcome.onSuccess { bundle ->
                val scene = bundle.parsed.scene!!
                lastInspectedBytes = bundle.bytes
                val texKeys = bundle.textures.map { it.key }.toSet()
                val matched = scene.batches.count { it.textureKey in texKeys }
                _uiState.update {
                    it.copy(
                        isLoadingBsp = false,
                        packageReport = bundle.parsed.packageReport ?: it.packageReport,
                        activeBspScene = scene,
                        activeBspTextures = bundle.textures,
                        activeWorld = bundle.world,
                        bootDiagnostics = bundle.world.diagnostics,
                        bspLoadStatus = "${scene.formatLabel} · ${scene.triangleCount} tris · $matched/${scene.batches.size} tex · ${bundle.world.diagnostics.actorCount} actors",
                        bspLoadError = null,
                        activeTab = if (switchToViewport) AppTab.VIEWPORT else it.activeTab
                    )
                }
            }.onFailure { err ->
                Log.w("EnforcerBoot", "Failed to load ${entry.virtualPath}: ${err.message}")
                _uiState.update {
                    it.copy(
                        isLoadingBsp = false,
                        bspLoadStatus = "",
                        bspLoadError = err.message ?: "Failed to load ${entry.fileName}."
                    )
                }
            }
        }
    }

    fun loadCurrentPackageBspIntoViewport() {
        val context = getApplication<Application>()
        val report = _uiState.value.packageReport ?: return
        val mapBytes = lastInspectedBytes ?: run {
            _uiState.update { it.copy(bspLoadError = "Package bytes not cached. Re-open the .xcm/.unr file.") }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingBsp = true,
                    bspLoadError = null,
                    bspLoadStatus = "Parsing ${report.fileLabel.ifBlank { "map" }} BSP geometry…"
                )
            }

            val outcome = withContext(Dispatchers.IO) {
                val parsed = XcmBspParser.parseBytes(mapBytes, report.fileLabel)
                if (!parsed.ok || parsed.scene == null) {
                    return@withContext Result.failure<Triple<BspScene, List<Ue1DecodedTexture>, Ue1WorldSnapshot>>(
                        IllegalStateException(parsed.error.ifEmpty { "Failed to extract BSP geometry." })
                    )
                }

                val allTextures = XcmBspParser.collectTexturesFromVfs(context, vfs, mapBytes, parsed)
                val world = Ue1ActorLoader.loadWorld(
                    rawBytes = mapBytes,
                    pkg = parsed.packageReport,
                    mapLabel = report.fileLabel,
                    vfs = vfs,
                    referencedPackages = parsed.referencedPackages,
                    boundsCenter = parsed.scene.boundsCenter,
                    entryMapFound = report.fileLabel.contains("entry", ignoreCase = true)
                )

                if (NativeBridge.isLoaded) {
                    runCatching {
                        NativeBridge.nativeLoadXcmFromBytes(mapBytes, report.fileLabel)
                    }
                }

                Result.success(Triple(parsed.scene, allTextures, world))
            }

            outcome.onSuccess { (scene, textures, world) ->
                val texKeys = textures.map { it.key }.toSet()
                val matched = scene.batches.count { it.textureKey in texKeys }
                _uiState.update {
                    it.copy(
                        isLoadingBsp = false,
                        activeBspScene = scene,
                        activeBspTextures = textures,
                        activeWorld = world,
                        bootDiagnostics = world.diagnostics,
                        bspLoadStatus = "${scene.formatLabel} · ${scene.triangleCount} tris · $matched/${scene.batches.size} tex · ${world.diagnostics.actorCount} actors",
                        bspLoadError = null,
                        activeTab = AppTab.VIEWPORT
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingBsp = false,
                        bspLoadStatus = "",
                        bspLoadError = err.message ?: "BSP extraction failed."
                    )
                }
            }
        }
    }

    fun updatePackageFilter(filter: String) {
        _uiState.update { it.copy(packageTableFilter = filter) }
    }

    fun runSelfTest() {
        viewModelScope.launch {
            val checks = withContext(Dispatchers.Default) { EngineSelfTest.runAll() }
            _uiState.update { it.copy(selfTestResults = checks) }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        val resolver = getApplication<Application>().contentResolver
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }
}
