package com.example.engine

import java.io.ByteArrayOutputStream

/**
 * In-memory binary verification checks for the UE1 v69 parser and VFS path normalizer.
 * Uses synthetic test byte buffers only — never presented as game assets.
 */
object EngineSelfTest {

    fun runAll(): List<SelfTestCheck> {
        val checks = mutableListOf<SelfTestCheck>()

        // 1. Path normalization
        val norm = Ue1Vfs.normalizePath("..\\SYSTEM\\..\\Maps\\ENTRY.UNR")
        checks += SelfTestCheck(
            name = "VFS Case-Insensitive Path Normalization",
            passed = norm == "maps/entry.unr",
            detail = "Normalized to \"$norm\""
        )

        // 2. Reject invalid magic
        val badMagic = buildBytes {
            writeU32(0xDEADBEEFu)
            writeU16(69)
            writeU16(0)
            repeat(7) { writeU32(0u) }
        }
        val badReport = Ue1PackageParser.parseWithBestBackend(badMagic, "synthetic_bad.u")
        checks += SelfTestCheck(
            name = "Reject Invalid UE1 Magic",
            passed = !badReport.valid && !badReport.magicMatches,
            detail = badReport.error.ifEmpty { "Unexpected pass" }
        )

        // 3. Valid UE1 v69 header + generation + 2 names + 1 import + 1 export
        val syntheticPkg = buildSyntheticV69Package()
        val okReport = Ue1PackageParser.parseWithBestBackend(syntheticPkg, "synthetic_v69.u")
        checks += SelfTestCheck(
            name = "UE1 Magic 0x9E2A83C1 & Version 69",
            passed = okReport.valid && okReport.magicMatches && okReport.isTargetEnforcerVersion,
            detail = "${okReport.tagHex} · v${okReport.packageVersion}/${okReport.licenseeVersion} · ${if (okReport.parsedByNdk) "NDK C++20" else "JVM"}"
        )

        checks += SelfTestCheck(
            name = "v68+ Generations & GUID Decoding",
            passed = okReport.generations.size == 1 &&
                okReport.generations[0].exportCount == 1 &&
                okReport.generations[0].nameCount == 2 &&
                okReport.guid.length == 36,
            detail = "GUID=${okReport.guid} · gens=${okReport.generations.size}"
        )

        checks += SelfTestCheck(
            name = "Name / Import / Export Table Parsing",
            passed = okReport.names.size == 2 &&
                okReport.names[0].name == "None" &&
                okReport.names[1].name == "Core" &&
                okReport.imports.size == 1 &&
                okReport.exports.size == 1,
            detail = "Names=${okReport.names.size}, Imports=${okReport.imports.size}, Exports=${okReport.exports.size}"
        )

        // 4. CompactIndex multi-byte positive & negative decoding
        val ciBytes = byteArrayOf(
            0x41.toByte(), 0x02.toByte(), // positive: (1) | (2 << 6) = 129
            0xC1.toByte(), 0x02.toByte()  // negative: -129
        )
        val r = Ue1PackageParser.LittleEndianReader(ciBytes)
        val posVal = r.readCompactIndex()
        val negVal = r.readCompactIndex()
        checks += SelfTestCheck(
            name = "FCompactIndex Multi-Byte Sign & Value",
            passed = posVal == 129 && negVal == -129,
            detail = "Decoded +$posVal and $negVal"
        )

        return checks
    }

    fun buildSyntheticV69Package(): ByteArray {
        val nameTableOffset = 64 // 36 base + 16 GUID + 4 genCount + 8 one generation
        val nameTable = buildBytes {
            // Name 0: "None" (len 5 including NUL)
            writeByte(5); writeAscii("None"); writeByte(0); writeU32(0x00070010u)
            // Name 1: "Core" (len 5 including NUL)
            writeByte(5); writeAscii("Core"); writeByte(0); writeU32(0x00070010u)
        }
        val importOffset = nameTableOffset + nameTable.size
        val importTable = buildBytes {
            writeByte(1) // classPackage idx = 1 ("Core")
            writeByte(0) // className idx = 0 ("None")
            writeU32(0u) // packageRef = 0
            writeByte(1) // objectName idx = 1 ("Core")
        }
        val exportOffset = importOffset + importTable.size
        val exportTable = buildBytes {
            writeByte(0) // classRef = 0 (Class)
            writeByte(0) // superRef = 0
            writeU32(0u) // packageRef = 0
            writeByte(1) // objectName idx = 1 ("Core")
            writeU32(0x00000001u) // objectFlags
            writeByte(0) // serialSize = 0
        }

        return buildBytes {
            writeU32(UE1_PACKAGE_MAGIC)
            writeU16(69) // packageVersion
            writeU16(0)  // licenseeVersion
            writeU32(0x00000001u) // PKG_AllowDownload
            writeU32(2u) // nameCount
            writeU32(nameTableOffset.toUInt())
            writeU32(1u) // exportCount
            writeU32(exportOffset.toUInt())
            writeU32(1u) // importCount
            writeU32(importOffset.toUInt())
            // 16-byte GUID
            for (i in 0 until 16) writeByte(0xA0 + i)
            // Generations (1 entry)
            writeU32(1u)
            writeU32(1u) // exportCount
            writeU32(2u) // nameCount
            write(nameTable)
            write(importTable)
            write(exportTable)
        }
    }

    private fun buildBytes(block: ByteArrayOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        out.block()
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeByte(v: Int) = write(v and 0xFF)
    private fun ByteArrayOutputStream.writeU16(v: Int) {
        write(v and 0xFF)
        write((v ushr 8) and 0xFF)
    }
    private fun ByteArrayOutputStream.writeU32(v: UInt) {
        val i = v.toInt()
        write(i and 0xFF)
        write((i ushr 8) and 0xFF)
        write((i ushr 16) and 0xFF)
        write((i ushr 24) and 0xFF)
    }
    private fun ByteArrayOutputStream.writeAscii(s: String) {
        for (c in s) write(c.code and 0xFF)
    }
}
