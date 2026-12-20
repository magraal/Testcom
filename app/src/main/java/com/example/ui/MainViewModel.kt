package com.example.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.engine.EngineSelfTest
import com.example.engine.EngineTelemetry
import com.example.engine.NativeBridge
import com.example.engine.RepoFileItem
import com.example.engine.SelfTestCheck
import com.example.engine.Ue1HeaderVerification
import com.example.engine.Ue1PackageParser
import com.example.engine.Ue1PackageReport
import com.example.engine.Ue1Vfs
import com.example.engine.VfsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
    val isParsingPackage: Boolean = false,
    val packageTableFilter: String = "",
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
    RepoFileItem("app/src/main/cpp/engine/renderer/gles3_renderer.cpp", "GLSL #version 300 es 3D viewport & camera", "C++"),
    RepoFileItem("app/src/main/cpp/engine/jni_bridge.cpp", "JNI entry point binding Kotlin ↔ C++20", "JNI"),
    RepoFileItem("app/src/main/cpp/engine/native_activity_main.cpp", "Optional standalone NativeActivity + EGL loop", "EGL")
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val vfs = Ue1Vfs()
    private val dataRoot: File = Ue1Vfs.getDataRoot(application)
    private val prefs = application.getSharedPreferences(SAF_PREFS_NAME, Context.MODE_PRIVATE)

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
                    packageReport = null
                )
            }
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
                it.copy(activeTab = AppTab.PACKAGE, isParsingPackage = true, packageTableFilter = "")
            }
            val report = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = vfs.readEntryBytes(context, entry)
                    Ue1PackageParser.parseWithBestBackend(bytes, entry.virtualPath)
                }.getOrElse { err ->
                    Ue1PackageReport(
                        valid = false,
                        error = err.message ?: "Failed to read bytes from ${entry.fileName}.",
                        fileLabel = entry.virtualPath
                    )
                }
            }
            _uiState.update { it.copy(packageReport = report, isParsingPackage = false) }
        }
    }

    fun verifyFolderPackages() {
        val context = getApplication<Application>()
        val packages = _uiState.value.vfsEntries.filter { it.isUe1Package }
        if (packages.isEmpty()) {
            _uiState.update {
                it.copy(
                    headerVerifications = emptyList(),
                    verificationSummary = "No .u, .unr, .utx, .uax, or .umx files found in selected folder."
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
                it.copy(activeTab = AppTab.PACKAGE, isParsingPackage = true, packageTableFilter = "")
            }
            val report = withContext(Dispatchers.IO) {
                runCatching {
                    val displayName = resolveDisplayName(uri) ?: uri.lastPathSegment ?: "package.u"
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to open selected document.")
                    Ue1PackageParser.parseWithBestBackend(bytes, displayName)
                }.getOrElse { err ->
                    Ue1PackageReport(
                        valid = false,
                        error = err.message ?: "Failed to read selected file.",
                        fileLabel = uri.lastPathSegment ?: "unknown"
                    )
                }
            }
            _uiState.update { it.copy(packageReport = report, isParsingPackage = false) }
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
