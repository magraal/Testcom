package com.example.engine

import org.json.JSONObject
import java.util.Locale

/**
 * Bounds-checked little-endian UE1 FArchive binary reader and package parser.
 * Mirrors app/src/main/cpp/engine/ue1/ue1_package.cpp for JVM tests and preview fallback.
 */
object Ue1PackageParser {

    private const val MAX_GENERATIONS = 512
    private const val MAX_STRING_CHARS = 16384
    private const val HEADER_PREVIEW_BYTES = 128
    const val DEFAULT_MAX_TABLE_ENTRIES = 262_144

    fun verifyHeaderBytes(entry: VfsEntry, headerBytes: ByteArray): Ue1HeaderVerification {
        if (headerBytes.size < 8) {
            return Ue1HeaderVerification(
                entry = entry,
                validHeader = false,
                tagHex = "0x00000000",
                packageVersion = 0,
                licenseeVersion = 0,
                error = "File shorter than 8 bytes."
            )
        }
        val reader = LittleEndianReader(headerBytes)
        val tag = reader.readU32()
        val pkgVersion = reader.readU16()
        val licenseeVersion = reader.readU16()
        val tagHex = String.format(Locale.US, "0x%08X", tag.toInt())
        val matchesMagic = tag == UE1_PACKAGE_MAGIC
        return Ue1HeaderVerification(
            entry = entry,
            validHeader = matchesMagic,
            tagHex = tagHex,
            packageVersion = pkgVersion,
            licenseeVersion = licenseeVersion,
            error = if (matchesMagic) "" else "Expected 0x9E2A83C1, got $tagHex"
        )
    }

    fun parseWithBestBackend(
        bytes: ByteArray,
        fileLabel: String,
        maxTableEntries: Int = DEFAULT_MAX_TABLE_ENTRIES
    ): Ue1PackageReport {
        if (NativeBridge.isLoaded) {
            val json = runCatching {
                NativeBridge.nativeParsePackageBytes(bytes, fileLabel)
            }.getOrNull()
            if (!json.isNullOrBlank()) {
                return runCatching { fromNativeJson(json) }
                    .getOrElse { parseBytes(bytes, fileLabel, maxTableEntries) }
            }
        }
        return parseBytes(bytes, fileLabel, maxTableEntries)
    }

    fun parseBytes(
        bytes: ByteArray,
        fileLabel: String = "",
        maxTableEntries: Int = DEFAULT_MAX_TABLE_ENTRIES
    ): Ue1PackageReport {
        val previewHex = buildString {
            val count = minOf(bytes.size, HEADER_PREVIEW_BYTES)
            for (i in 0 until count) {
                append(String.format(Locale.US, "%02X", bytes[i].toInt() and 0xFF))
            }
        }

        if (bytes.size < 36) {
            return Ue1PackageReport(
                valid = false,
                error = "File too small to contain a UE1 package header (< 36 bytes).",
                fileLabel = fileLabel,
                totalBytes = bytes.size.toLong(),
                headerPreviewHex = previewHex
            )
        }

        val reader = LittleEndianReader(bytes)
        val tag = reader.readU32()
        val pkgVersion = reader.readU16()
        val licenseeVersion = reader.readU16()
        val pkgFlags = reader.readU32()
        val nameCount = reader.readI32()
        val nameOffset = reader.readI32()
        val exportCount = reader.readI32()
        val exportOffset = reader.readI32()
        val importCount = reader.readI32()
        val importOffset = reader.readI32()

        val tagHex = String.format(Locale.US, "0x%08X", tag.toInt())
        if (tag != UE1_PACKAGE_MAGIC) {
            return Ue1PackageReport(
                valid = false,
                error = "Invalid UE1 magic: $tagHex (expected 0x9E2A83C1).",
                fileLabel = fileLabel,
                totalBytes = bytes.size.toLong(),
                tag = tag,
                tagHex = tagHex,
                packageVersion = pkgVersion,
                licenseeVersion = licenseeVersion,
                packageFlags = pkgFlags,
                decodedFlags = decodePackageFlags(pkgFlags),
                headerPreviewHex = previewHex
            )
        }

        val guid: String
        val generations = mutableListOf<Ue1Generation>()
        if (pkgVersion >= 68) {
            if (reader.remaining < 20) {
                return Ue1PackageReport(
                    valid = false,
                    error = "Truncated GUID or generation count in UE1 v68+ header.",
                    fileLabel = fileLabel,
                    totalBytes = bytes.size.toLong(),
                    tag = tag,
                    tagHex = tagHex,
                    packageVersion = pkgVersion,
                    licenseeVersion = licenseeVersion,
                    headerPreviewHex = previewHex
                )
            }
            guid = formatGuid(reader.readBytes(16))
            val genCount = reader.readI32()
            if (genCount < 0 || genCount > MAX_GENERATIONS ||
                genCount.toLong() * 8L > reader.remaining.toLong()
            ) {
                return Ue1PackageReport(
                    valid = false,
                    error = "Invalid or truncated generation table (count=$genCount).",
                    fileLabel = fileLabel,
                    totalBytes = bytes.size.toLong(),
                    tag = tag,
                    tagHex = tagHex,
                    packageVersion = pkgVersion,
                    licenseeVersion = licenseeVersion,
                    guid = guid,
                    headerPreviewHex = previewHex
                )
            }
            repeat(genCount) {
                generations += Ue1Generation(
                    exportCount = reader.readI32(),
                    nameCount = reader.readI32()
                )
            }
        } else {
            if (reader.remaining < 8) {
                return failureReport(
                    "Truncated heritage fields in pre-v68 UE1 header.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, "Legacy (< v68)", previewHex
                )
            }
            reader.readI32() // heritageCount
            reader.readI32() // heritageOffset
            guid = "Legacy (< v68)"
        }

        if (nameCount < 0 || importCount < 0 || exportCount < 0) {
            return failureReport(
                "Negative table count in UE1 package header.",
                fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
            )
        }

        // Name Table
        val names = mutableListOf<Ue1NameEntry>()
        if (nameCount > 0) {
            if (nameOffset !in 0 until bytes.size) {
                return failureReport(
                    "Name table offset out of bounds ($nameOffset).",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
            }
            reader.seek(nameOffset)
            val count = minOf(nameCount, maxTableEntries)
            for (i in 0 until count) {
                val entryName = reader.readFString(pkgVersion) ?: return failureReport(
                    "Name table truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                if (reader.remaining < 4) return failureReport(
                    "Name flags truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                val entryFlags = reader.readU32()
                names += Ue1NameEntry(i, entryName, entryFlags)
            }
        }

        fun resolveName(idx: Int): String =
            if (idx in names.indices) names[idx].name else "Name#$idx"

        // Import Table
        val imports = mutableListOf<Ue1ImportEntry>()
        if (importCount > 0) {
            if (importOffset !in 0 until bytes.size) {
                return failureReport(
                    "Import table offset out of bounds ($importOffset).",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
            }
            reader.seek(importOffset)
            val count = minOf(importCount, maxTableEntries)
            for (i in 0 until count) {
                val classPkgIdx = reader.readCompactIndex() ?: return failureReport(
                    "Import classPackage truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                val classNameIdx = reader.readCompactIndex() ?: return failureReport(
                    "Import className truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                if (reader.remaining < 4) return failureReport(
                    "Import packageRef truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                val packageRef = reader.readI32()
                val objNameIdx = reader.readCompactIndex() ?: return failureReport(
                    "Import objectName truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                imports += Ue1ImportEntry(
                    index = i,
                    classPackage = resolveName(classPkgIdx),
                    className = resolveName(classNameIdx),
                    packageRef = packageRef,
                    objectName = resolveName(objNameIdx)
                )
            }
        }

        // Export Table
        val rawExports = mutableListOf<RawExport>()
        if (exportCount > 0) {
            if (exportOffset !in 0 until bytes.size) {
                return failureReport(
                    "Export table offset out of bounds ($exportOffset).",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
            }
            reader.seek(exportOffset)
            val count = minOf(exportCount, maxTableEntries)
            for (i in 0 until count) {
                val classRef = reader.readCompactIndex() ?: return failureReport(
                    "Export classRef truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                val superRef = reader.readCompactIndex() ?: return failureReport(
                    "Export superRef truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                if (reader.remaining < 4) return failureReport(
                    "Export packageRef truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                val packageRef = reader.readI32()
                val objNameIdx = reader.readCompactIndex() ?: return failureReport(
                    "Export objectName truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                if (reader.remaining < 4) return failureReport(
                    "Export flags truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                val objFlags = reader.readU32()
                val serialSize = reader.readCompactIndex() ?: return failureReport(
                    "Export serialSize truncated at index $i.",
                    fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                )
                val serialOffset = if (serialSize > 0) {
                    reader.readCompactIndex() ?: return failureReport(
                        "Export serialOffset truncated at index $i.",
                        fileLabel, bytes.size, tag, tagHex, pkgVersion, licenseeVersion, pkgFlags, guid, previewHex
                    )
                } else 0
                rawExports += RawExport(
                    index = i,
                    classRef = classRef,
                    superRef = superRef,
                    packageRef = packageRef,
                    objectName = resolveName(objNameIdx),
                    objectFlags = objFlags,
                    serialSize = serialSize,
                    serialOffset = serialOffset
                )
            }
        }

        val exports = rawExports.map { raw ->
            val classLabel = when {
                raw.classRef == 0 -> "Class"
                raw.classRef > 0 -> rawExports.getOrNull(raw.classRef - 1)?.objectName ?: "Export#${raw.classRef - 1}"
                else -> imports.getOrNull(-raw.classRef - 1)?.objectName ?: "Import#${-raw.classRef - 1}"
            }
            Ue1ExportEntry(
                index = raw.index,
                classLabel = classLabel,
                superRef = raw.superRef,
                packageRef = raw.packageRef,
                objectName = raw.objectName,
                objectFlags = raw.objectFlags,
                serialSize = raw.serialSize,
                serialOffset = raw.serialOffset
            )
        }

        return Ue1PackageReport(
            valid = true,
            fileLabel = fileLabel,
            totalBytes = bytes.size.toLong(),
            tag = tag,
            tagHex = tagHex,
            packageVersion = pkgVersion,
            licenseeVersion = licenseeVersion,
            packageFlags = pkgFlags,
            decodedFlags = decodePackageFlags(pkgFlags),
            guid = guid,
            nameCount = nameCount,
            nameOffset = nameOffset,
            exportCount = exportCount,
            exportOffset = exportOffset,
            importCount = importCount,
            importOffset = importOffset,
            generations = generations,
            names = names,
            imports = imports,
            exports = exports,
            headerPreviewHex = previewHex,
            parsedByNdk = false
        )
    }

    private data class RawExport(
        val index: Int,
        val classRef: Int,
        val superRef: Int,
        val packageRef: Int,
        val objectName: String,
        val objectFlags: UInt,
        val serialSize: Int,
        val serialOffset: Int
    )

    private fun failureReport(
        error: String,
        fileLabel: String,
        totalBytes: Int,
        tag: UInt,
        tagHex: String,
        pkgVersion: Int,
        licenseeVersion: Int,
        pkgFlags: UInt,
        guid: String,
        previewHex: String
    ) = Ue1PackageReport(
        valid = false,
        error = error,
        fileLabel = fileLabel,
        totalBytes = totalBytes.toLong(),
        tag = tag,
        tagHex = tagHex,
        packageVersion = pkgVersion,
        licenseeVersion = licenseeVersion,
        packageFlags = pkgFlags,
        decodedFlags = decodePackageFlags(pkgFlags),
        guid = guid,
        headerPreviewHex = previewHex
    )

    fun decodePackageFlags(flags: UInt): List<String> = buildList {
        if ((flags and 0x00000001u) != 0u) add("AllowDownload")
        if ((flags and 0x00000002u) != 0u) add("ClientOptional")
        if ((flags and 0x00000004u) != 0u) add("ServerSideOnly")
        if ((flags and 0x00000008u) != 0u) add("BrokenLinks")
        if ((flags and 0x00000010u) != 0u) add("Unsecure")
        if ((flags and 0x00008000u) != 0u) add("Need")
    }

    private fun formatGuid(b: ByteArray): String {
        val hex = b.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
    }

    private fun fromNativeJson(jsonStr: String): Ue1PackageReport {
        val obj = JSONObject(jsonStr)
        val pkgFlags = obj.optLong("packageFlags", 0L).toUInt()
        val tagHex = obj.optString("tagHex", "0x00000000")
        val tag = tagHex.removePrefix("0x").removePrefix("0X").toLongOrNull(16)?.toUInt() ?: 0u

        val gensArr = obj.optJSONArray("generations")
        val gens = buildList {
            if (gensArr != null) {
                for (i in 0 until gensArr.length()) {
                    val g = gensArr.getJSONObject(i)
                    add(Ue1Generation(g.optInt("exportCount"), g.optInt("nameCount")))
                }
            }
        }

        val namesArr = obj.optJSONArray("names")
        val names = buildList {
            if (namesArr != null) {
                for (i in 0 until namesArr.length()) {
                    val n = namesArr.getJSONObject(i)
                    add(Ue1NameEntry(n.optInt("index"), n.optString("name"), n.optLong("flags").toUInt()))
                }
            }
        }

        val impArr = obj.optJSONArray("imports")
        val imports = buildList {
            if (impArr != null) {
                for (i in 0 until impArr.length()) {
                    val im = impArr.getJSONObject(i)
                    add(
                        Ue1ImportEntry(
                            index = im.optInt("index"),
                            classPackage = im.optString("classPackage"),
                            className = im.optString("className"),
                            packageRef = im.optInt("packageRef"),
                            objectName = im.optString("objectName")
                        )
                    )
                }
            }
        }

        val expArr = obj.optJSONArray("exports")
        val exports = buildList {
            if (expArr != null) {
                for (i in 0 until expArr.length()) {
                    val ex = expArr.getJSONObject(i)
                    add(
                        Ue1ExportEntry(
                            index = ex.optInt("index"),
                            classLabel = ex.optString("classLabel"),
                            superRef = ex.optInt("superRef"),
                            packageRef = ex.optInt("packageRef"),
                            objectName = ex.optString("objectName"),
                            objectFlags = ex.optLong("objectFlags").toUInt(),
                            serialSize = ex.optInt("serialSize"),
                            serialOffset = ex.optInt("serialOffset")
                        )
                    )
                }
            }
        }

        return Ue1PackageReport(
            valid = obj.optBoolean("valid", false),
            error = obj.optString("error", ""),
            fileLabel = obj.optString("fileLabel", ""),
            totalBytes = obj.optLong("totalBytes", 0L),
            tag = tag,
            tagHex = tagHex,
            packageVersion = obj.optInt("packageVersion", 0),
            licenseeVersion = obj.optInt("licenseeVersion", 0),
            packageFlags = pkgFlags,
            decodedFlags = decodePackageFlags(pkgFlags),
            guid = obj.optString("guid", ""),
            nameCount = obj.optInt("nameCount", 0),
            nameOffset = obj.optInt("nameOffset", 0),
            exportCount = obj.optInt("exportCount", 0),
            exportOffset = obj.optInt("exportOffset", 0),
            importCount = obj.optInt("importCount", 0),
            importOffset = obj.optInt("importOffset", 0),
            generations = gens,
            names = names,
            imports = imports,
            exports = exports,
            headerPreviewHex = obj.optString("headerPreviewHex", ""),
            parsedByNdk = true
        )
    }

    /** Internal little-endian reader implementing UE1 FCompactIndex & FString. */
    internal class LittleEndianReader(private val data: ByteArray) {
        var pos: Int = 0
            private set
        val remaining: Int get() = data.size - pos

        fun seek(offset: Int) {
            pos = offset.coerceIn(0, data.size)
        }

        fun readU8(): Int = data[pos++].toInt() and 0xFF

        fun readU16(): Int {
            val b0 = readU8()
            val b1 = readU8()
            return b0 or (b1 shl 8)
        }

        fun readI16(): Short = readU16().toShort()

        fun readU32(): UInt {
            val b0 = readU8().toUInt()
            val b1 = readU8().toUInt()
            val b2 = readU8().toUInt()
            val b3 = readU8().toUInt()
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun readI32(): Int = readU32().toInt()

        fun readF32(): Float = java.lang.Float.intBitsToFloat(readI32())

        fun readBytes(count: Int): ByteArray {
            val slice = data.copyOfRange(pos, pos + count)
            pos += count
            return slice
        }

        fun readCompactIndex(): Int? {
            if (remaining < 1) return null
            val b0 = readU8()
            val negative = (b0 and 0x80) != 0
            var value = b0 and 0x3F
            if ((b0 and 0x40) != 0) {
                if (remaining < 1) return null
                val b1 = readU8()
                value = value or ((b1 and 0x7F) shl 6)
                if ((b1 and 0x80) != 0) {
                    if (remaining < 1) return null
                    val b2 = readU8()
                    value = value or ((b2 and 0x7F) shl 13)
                    if ((b2 and 0x80) != 0) {
                        if (remaining < 1) return null
                        val b3 = readU8()
                        value = value or ((b3 and 0x7F) shl 20)
                        if ((b3 and 0x80) != 0) {
                            if (remaining < 1) return null
                            val b4 = readU8()
                            value = value or ((b4 and 0x1F) shl 27)
                        }
                    }
                }
            }
            return if (negative) -value else value
        }

        fun readFString(packageVersion: Int): String? {
            if (packageVersion < 64) {
                val sb = StringBuilder()
                while (sb.length < 4096 && remaining > 0) {
                    val ch = readU8()
                    if (ch == 0) return sb.toString()
                    sb.append(ch.toChar())
                }
                return null
            }

            val len = readCompactIndex() ?: return null
            if (len == 0) return ""
            if (len > 0) {
                if (len > MAX_STRING_CHARS || len > remaining) return null
                val sb = StringBuilder(len)
                for (i in 0 until len) {
                    val ch = readU8()
                    if (i == len - 1 && ch == 0) break
                    sb.append(ch.toChar())
                }
                return sb.toString()
            } else {
                val chars = -len
                val byteCount = chars.toLong() * 2L
                if (chars > MAX_STRING_CHARS || byteCount > remaining) return null
                val sb = StringBuilder(chars)
                for (i in 0 until chars) {
                    val codeUnit = readU16()
                    if (i == chars - 1 && codeUnit == 0) break
                    sb.append(codeUnit.toChar())
                }
                return sb.toString()
            }
        }
    }
}
