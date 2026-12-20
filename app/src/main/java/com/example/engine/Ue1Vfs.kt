package com.example.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.util.Locale

/**
 * Case-insensitive Virtual File System mapping UE1 Windows paths onto Android app-specific storage.
 * Uses Android's zero-permission DocumentsContract / Storage Access Framework for importing files.
 */
class Ue1Vfs {

    private var entriesByVirtualPath: Map<String, VfsEntry> = emptyMap()
    private var virtualPathByFileName: Map<String, String> = emptyMap()
    var mountedRoot: String = ""
        private set

    fun mount(rootDir: File): List<VfsEntry> {
        mountedRoot = rootDir.absolutePath
        if (!rootDir.exists() || !rootDir.isDirectory) {
            entriesByVirtualPath = emptyMap()
            virtualPathByFileName = emptyMap()
            if (NativeBridge.isLoaded) NativeBridge.nativeClearVfs()
            return emptyList()
        }

        val map = linkedMapOf<String, VfsEntry>()
        val byName = linkedMapOf<String, String>()
        rootDir.walkTopDown()
            .filter { it.isFile }
            .forEach { file ->
                val rel = file.relativeTo(rootDir).invariantSeparatorsPath
                val normalized = normalizePath(rel)
                val folder = normalized.substringBefore('/', missingDelimiterValue = "root")
                val ext = file.extension.lowercase(Locale.US).let { if (it.isEmpty()) "" else ".$it" }
                val entry = VfsEntry(
                    virtualPath = normalized,
                    realPath = file.absolutePath,
                    fileName = file.name,
                    extension = ext,
                    folder = folder,
                    sizeBytes = file.length()
                )
                map[normalized] = entry
                byName[file.name.lowercase(Locale.US)] = normalized
            }

        val sorted = map.values.sortedBy { it.virtualPath }
        entriesByVirtualPath = sorted.associateBy { it.virtualPath }
        virtualPathByFileName = byName

        if (NativeBridge.isLoaded) {
            NativeBridge.nativeMountVfs(rootDir.absolutePath)
        }
        return sorted
    }

    fun clear(rootDir: File) {
        if (rootDir.exists()) {
            rootDir.deleteRecursively()
        }
        entriesByVirtualPath = emptyMap()
        virtualPathByFileName = emptyMap()
        if (NativeBridge.isLoaded) {
            NativeBridge.nativeClearVfs()
        }
    }

    fun listEntries(folderFilter: String = ""): List<VfsEntry> {
        val filter = folderFilter.lowercase(Locale.US)
        return entriesByVirtualPath.values
            .filter { filter.isEmpty() || it.folder == filter }
            .sortedBy { it.virtualPath }
    }

    fun resolve(rawPath: String): VfsEntry? {
        if (rawPath.isBlank()) return null
        val normalized = normalizePath(rawPath)
        entriesByVirtualPath[normalized]?.let { return it }
        val base = normalized.substringAfterLast('/')
        val mapped = virtualPathByFileName[base] ?: return null
        return entriesByVirtualPath[mapped]
    }

    /**
     * Resolves a map reference (.xcm or .unr) case-insensitively across Maps/, root, and bare names.
     * Handles Windows paths like "MAPS\\LEVEL01.XCM" or bare stems like "Level01".
     */
    fun resolveMap(mapQuery: String): VfsEntry? {
        if (mapQuery.isBlank()) return null
        resolve(mapQuery)?.let { return it }
        val normalized = normalizePath(mapQuery)
        val stem = normalized.substringAfterLast('/').substringBeforeLast('.')
        if (stem.isEmpty()) return null
        val candidates = mutableListOf(
            "maps/$stem.xcm",
            "$stem.xcm",
            "maps/$stem.unr",
            "$stem.unr"
        )
        if (stem.all { it in '0'..'9' }) {
            val stems = if (stem.length == 1) listOf("0$stem", stem) else listOf(stem)
            for (s in stems) {
                candidates += "maps/map$s.xcm"
                candidates += "map$s.xcm"
                candidates += "maps/level$s.xcm"
                candidates += "level$s.xcm"
                candidates += "maps/map$s.unr"
                candidates += "map$s.unr"
                candidates += "maps/level$s.unr"
                candidates += "level$s.unr"
            }
        }
        for (candidate in candidates) {
            resolve(candidate)?.let { return it }
        }
        return null
    }

    fun listMaps(): List<VfsEntry> =
        entriesByVirtualPath.values
            .filter { it.isMapFile }
            .sortedWith(
                compareBy<VfsEntry> { if (it.extension == ".xcm") 0 else 1 }
                    .thenComparator { a, b -> naturalCompare(a.virtualPath, b.virtualPath) }
            )

    fun indexDocumentTree(
        context: Context,
        treeUri: Uri,
        onProgress: (currentFile: String, foundCount: Int) -> Unit = { _, _ -> }
    ): List<VfsEntry> {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val map = linkedMapOf<String, VfsEntry>()
        val byName = linkedMapOf<String, String>()
        var foundCount = 0

        fun walkDocument(docId: String, relativePrefix: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                if (idIdx < 0 || nameIdx < 0 || mimeIdx < 0) return@use

                while (cursor.moveToNext()) {
                    val childId = cursor.getString(idIdx) ?: continue
                    val displayName = cursor.getString(nameIdx) ?: continue
                    val mime = cursor.getString(mimeIdx) ?: ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val childRel = if (relativePrefix.isEmpty()) displayName else "$relativePrefix/$displayName"

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walkDocument(childId, childRel)
                    } else {
                        val normalized = normalizePath(childRel)
                        val folder = normalized.substringBefore('/', missingDelimiterValue = "root")
                        val ext = displayName.substringAfterLast('.', missingDelimiterValue = "")
                            .lowercase(Locale.US)
                            .let { if (it.isEmpty()) "" else ".$it" }
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val entry = VfsEntry(
                            virtualPath = normalized,
                            realPath = docUri.toString(),
                            fileName = displayName,
                            extension = ext,
                            folder = folder,
                            sizeBytes = size.coerceAtLeast(0L),
                            documentUri = docUri.toString()
                        )
                        map[normalized] = entry
                        byName[displayName.lowercase(Locale.US)] = normalized
                        foundCount++
                        if (foundCount % 10 == 0 || foundCount <= 5) {
                            onProgress(displayName, foundCount)
                        }
                    }
                }
            }
        }

        walkDocument(rootDocId, "")
        val sorted = map.values.sortedBy { it.virtualPath }
        entriesByVirtualPath = sorted.associateBy { it.virtualPath }
        virtualPathByFileName = byName
        mountedRoot = treeUri.toString()
        return sorted
    }

    fun readEntryBytes(context: Context, entry: VfsEntry): ByteArray {
        val uriStr = entry.documentUri
        if (!uriStr.isNullOrBlank()) {
            return context.contentResolver.openInputStream(Uri.parse(uriStr))?.use { it.readBytes() }
                ?: throw IllegalStateException("Cannot open SAF document stream for ${entry.fileName}.")
        }
        return File(entry.realPath).readBytes()
    }

    fun readEntryHeaderBytes(context: Context, entry: VfsEntry, maxBytes: Int = 64): ByteArray {
        val uriStr = entry.documentUri
        val stream = if (!uriStr.isNullOrBlank()) {
            context.contentResolver.openInputStream(Uri.parse(uriStr))
                ?: throw IllegalStateException("Cannot open SAF stream for ${entry.fileName}.")
        } else {
            File(entry.realPath).inputStream()
        }
        return stream.use { input ->
            val buf = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val read = input.read(buf, total, maxBytes - total)
                if (read <= 0) break
                total += read
            }
            if (total == maxBytes) buf else buf.copyOf(total)
        }
    }

    fun clearMemoryIndex() {
        entriesByVirtualPath = emptyMap()
        virtualPathByFileName = emptyMap()
        mountedRoot = ""
        if (NativeBridge.isLoaded) {
            NativeBridge.nativeClearVfs()
        }
    }

    fun importFromDocumentTree(
        context: Context,
        treeUri: Uri,
        destRoot: File,
        onProgress: (currentFile: String, copiedCount: Int) -> Unit
    ): Int {
        if (!destRoot.exists()) destRoot.mkdirs()
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var copiedCount = 0

        fun walkDocument(docId: String, relativePrefix: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val childId = cursor.getString(idIdx)
                    val displayName = cursor.getString(nameIdx) ?: continue
                    val mime = cursor.getString(mimeIdx) ?: ""
                    val childRel = if (relativePrefix.isEmpty()) displayName else "$relativePrefix/$displayName"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walkDocument(childId, childRel)
                    } else {
                        val safeRel = sanitizeRelativePath(childRel) ?: continue
                        val targetFile = File(destRoot, safeRel)
                        targetFile.parentFile?.mkdirs()
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        resolver.openInputStream(fileUri)?.use { input ->
                            targetFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                        copiedCount++
                        onProgress(displayName, copiedCount)
                    }
                }
            }
        }

        walkDocument(rootDocId, "")
        mount(destRoot)
        return copiedCount
    }

    private fun sanitizeRelativePath(rel: String): String? {
        val parts = rel.replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    companion object {
        fun normalizePath(rawPath: String): String {
            val segments = mutableListOf<String>()
            for (part in rawPath.replace('\\', '/').split('/')) {
                val lower = part.lowercase(Locale.US)
                when {
                    lower.isEmpty() || lower == "." -> Unit
                    lower == ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                    else -> segments += lower
                }
            }
            return segments.joinToString("/")
        }

        fun getDataRoot(context: Context): File {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            return File(base, "enforcer_data")
        }

        fun formatBytes(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        }

        internal fun naturalCompare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                if (a[i] in '0'..'9' && b[j] in '0'..'9') {
                    val iStart = i
                    val jStart = j
                    while (i < a.length && a[i] in '0'..'9') i++
                    while (j < b.length && b[j] in '0'..'9') j++

                    var ai = iStart
                    var bj = jStart
                    while (ai < i && a[ai] == '0') ai++
                    while (bj < j && b[bj] == '0') bj++

                    val aLen = i - ai
                    val bLen = j - bj
                    if (aLen != bLen) return if (aLen < bLen) -1 else 1
                    for (k in 0 until aLen) {
                        if (a[ai + k] != b[bj + k]) return if (a[ai + k] < b[bj + k]) -1 else 1
                    }
                    val aRaw = i - iStart
                    val bRaw = j - jStart
                    if (aRaw != bRaw) return if (aRaw < bRaw) -1 else 1
                } else {
                    val ca = a[i].lowercaseChar()
                    val cb = b[j].lowercaseChar()
                    if (ca != cb) return ca.compareTo(cb)
                    i++
                    j++
                }
            }
            return when {
                i == a.length && j == b.length -> 0
                i < a.length -> 1
                else -> -1
            }
        }
    }
}
