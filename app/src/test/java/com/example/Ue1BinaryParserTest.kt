package com.example

import com.example.engine.ENFORCER_TARGET_LICENSEE_VERSION
import com.example.engine.ENFORCER_TARGET_PACKAGE_VERSION
import com.example.engine.EngineSelfTest
import com.example.engine.UE1_PACKAGE_MAGIC
import com.example.engine.Ue1PackageParser
import com.example.engine.Ue1Vfs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Ue1BinaryParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesSyntheticV69HeaderAndTables() {
        val bytes = EngineSelfTest.buildSyntheticV69Package()
        val report = Ue1PackageParser.parseBytes(bytes, "EnforcerTest.u")

        assertTrue("Expected valid UE1 package: ${report.error}", report.valid)
        assertEquals(UE1_PACKAGE_MAGIC, report.tag)
        assertEquals("0x9E2A83C1", report.tagHex)
        assertEquals(ENFORCER_TARGET_PACKAGE_VERSION, report.packageVersion)
        assertEquals(ENFORCER_TARGET_LICENSEE_VERSION, report.licenseeVersion)
        assertTrue(report.isTargetEnforcerVersion)
        assertEquals(listOf("AllowDownload"), report.decodedFlags)
        assertEquals(1, report.generations.size)
        assertEquals(1, report.generations[0].exportCount)
        assertEquals(2, report.generations[0].nameCount)

        assertEquals(2, report.names.size)
        assertEquals("None", report.names[0].name)
        assertEquals("Core", report.names[1].name)

        assertEquals(1, report.imports.size)
        assertEquals("Core", report.imports[0].classPackage)
        assertEquals("Core", report.imports[0].objectName)

        assertEquals(1, report.exports.size)
        assertEquals("Class", report.exports[0].classLabel)
        assertEquals("Core", report.exports[0].objectName)
    }

    @Test
    fun rejectsInvalidMagicAndTruncatedHeader() {
        val shortReport = Ue1PackageParser.parseBytes(ByteArray(12), "tiny.u")
        assertFalse(shortReport.valid)

        val badMagic = ByteArray(40)
        val badReport = Ue1PackageParser.parseBytes(badMagic, "bad.u")
        assertFalse(badReport.valid)
        assertFalse(badReport.magicMatches)
    }

    @Test
    fun decodesCompactIndexMultiBytePositiveAndNegative() {
        // 0x41 0x02 -> +(1 | (2 << 6)) = +129
        // 0xC1 0x02 -> -(1 | (2 << 6)) = -129
        // 0x00      -> 0
        // 0xBF      -> -63 (bit 7 sign=1, bit 6 more=0, bits 0..5=63)
        val data = byteArrayOf(0x41.toByte(), 0x02, 0xC1.toByte(), 0x02, 0x00, 0xBF.toByte())
        val reader = Ue1PackageParser.LittleEndianReader(data)
        assertEquals(129, reader.readCompactIndex())
        assertEquals(-129, reader.readCompactIndex())
        assertEquals(0, reader.readCompactIndex())
        assertEquals(-63, reader.readCompactIndex())
    }

    @Test
    fun normalizesAndResolvesCaseInsensitiveUe1Paths() {
        assertEquals("system/core.u", Ue1Vfs.normalizePath("System\\Core.u"))
        assertEquals("maps/entry.unr", Ue1Vfs.normalizePath("..\\SYSTEM\\..\\Maps\\ENTRY.UNR"))

        val root = tempFolder.newFolder("enforcer_data")
        val systemDir = tempFolder.newFolder("enforcer_data", "System")
        val mapsDir = tempFolder.newFolder("enforcer_data", "Maps")
        java.io.File(systemDir, "Core.u").writeBytes(ByteArray(4))
        java.io.File(mapsDir, "Entry.unr").writeBytes(ByteArray(8))

        val vfs = Ue1Vfs()
        val entries = vfs.mount(root)
        assertEquals(2, entries.size)

        val hit1 = vfs.resolve("SYSTEM\\CORE.U")
        assertNotNull(hit1)
        assertEquals("system/core.u", hit1?.virtualPath)

        val hit2 = vfs.resolve("ENTRY.UNR")
        assertNotNull(hit2)
        assertEquals("maps/entry.unr", hit2?.virtualPath)

        assertNull(vfs.resolve("Textures/Missing.utx"))
    }

    @Test
    fun verifiesHeaderBytesForMagicAndVersion69() {
        val entry = com.example.engine.VfsEntry(
            virtualPath = "system/core.u",
            realPath = "content://com.android.externalstorage.documents/document/Core.u",
            fileName = "Core.u",
            extension = ".u",
            folder = "system",
            sizeBytes = 1024L,
            documentUri = "content://com.android.externalstorage.documents/document/Core.u"
        )

        val validV69 = EngineSelfTest.buildSyntheticV69Package().copyOf(16)
        val okResult = Ue1PackageParser.verifyHeaderBytes(entry, validV69)
        assertTrue(okResult.validHeader)
        assertTrue(okResult.magicMatches)
        assertTrue(okResult.version69Match)
        assertEquals("0x9E2A83C1", okResult.tagHex)
        assertEquals(69, okResult.packageVersion)
        assertEquals(0, okResult.licenseeVersion)

        // Same magic, wrong version (e.g., 68)
        val wrongVer = validV69.copyOf()
        wrongVer[4] = 68.toByte()
        val verResult = Ue1PackageParser.verifyHeaderBytes(entry, wrongVer)
        assertTrue(verResult.magicMatches)
        assertFalse(verResult.version69Match)
        assertEquals(68, verResult.packageVersion)

        // Invalid magic
        val badMagic = ByteArray(16)
        val badResult = Ue1PackageParser.verifyHeaderBytes(entry, badMagic)
        assertFalse(badResult.validHeader)
        assertFalse(badResult.magicMatches)
    }
}
