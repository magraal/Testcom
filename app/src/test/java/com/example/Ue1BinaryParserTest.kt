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

    @Test
    fun decodesUe1PaletteAndP8MaskedTexture() {
        val names = listOf("None", "Palette", "Format", "USize", "VSize", "PolyFlags", "bMasked")
        val out = ByteArrayBuilder()

        // Export 1: UPalette (2 colors: index 0 = magenta, index 1 = cyan)
        val palStart = out.size
        out.writeCompactIndex(0) // "None"
        out.writeCompactIndex(2) // 2 colors
        out.writeBytes(byteArrayOf(0xFF.toByte(), 0x00, 0xFF.toByte(), 0xFF.toByte())) // idx 0
        out.writeBytes(byteArrayOf(0x10, 0xE0.toByte(), 0xF0.toByte(), 0xFF.toByte())) // idx 1
        val palSize = out.size - palStart

        // Export 2: TEXF_P8 UTexture (2x2, Palette=export ref 1, bMasked=true)
        val texStart = out.size
        // Palette property (type 5 = Object, sizeType 0 = 1 byte)
        out.writeCompactIndex(1) // "Palette"
        out.writeU8(0x05)        // type=5, sizeType=0 (1 byte)
        out.writeCompactIndex(1) // 1-based export ref -> Palette
        // bMasked property (type 3 = Bool, arrayFlag=0x80 -> true)
        out.writeCompactIndex(6) // "bMasked"
        out.writeU8(0x83)        // type=3, bool=true
        // Format property (type 1 = Byte, value = 0 TEXF_P8)
        out.writeCompactIndex(2) // "Format"
        out.writeU8(0x01)        // type=1, sizeType=0 (1 byte)
        out.writeU8(0)           // TEXF_P8
        // Terminate tagged props
        out.writeCompactIndex(0) // "None"
        // Mip count = 1
        out.writeCompactIndex(1)
        // Lazy offset (required for packageVersion >= 63)
        out.writeU32(0u)
        // 2x2 palette indices: [0, 1, 1, 0]
        out.writeCompactIndex(4)
        out.writeBytes(byteArrayOf(0, 1, 1, 0))
        out.writeI32(2) // USize
        out.writeI32(2) // VSize
        out.writeU8(1)  // UBits
        out.writeU8(1)  // VBits
        val texSize = out.size - texStart

        val pkg = com.example.engine.Ue1PackageReport(
            valid = true,
            fileLabel = "TestTex.utx",
            packageVersion = 69,
            licenseeVersion = 0,
            names = names.mapIndexed { i, n -> com.example.engine.Ue1NameEntry(i, n, 0u) },
            exports = listOf(
                com.example.engine.Ue1ExportEntry(0, "Palette", 0, 0, "Pal0", 0u, palSize, palStart),
                com.example.engine.Ue1ExportEntry(1, "Texture", 0, 0, "Fence01", 0u, texSize, texStart)
            )
        )

        val decoded = com.example.engine.Ue1TextureDecoder.decodeAllP8Textures(out.toByteArray(), pkg, "urban")
        assertEquals(1, decoded.size)
        val tex = decoded[0]
        assertEquals("urban.fence01", tex.key)
        assertEquals(2, tex.width)
        assertEquals(2, tex.height)
        assertTrue(tex.masked)
        assertEquals("Pal0", tex.paletteName)
        // Pixel 0 (index 0) must be transparent because bMasked=true
        assertEquals(0, tex.rgbaPixels[3].toInt() and 0xFF)
        // Pixel 1 (index 1) must match cyan palette color with alpha 255
        assertEquals(0x10, tex.rgbaPixels[4].toInt() and 0xFF)
        assertEquals(0xE0, tex.rgbaPixels[5].toInt() and 0xFF)
        assertEquals(0xF0, tex.rgbaPixels[6].toInt() and 0xFF)
        assertEquals(0xFF, tex.rgbaPixels[7].toInt() and 0xFF)
    }

    @Test
    fun extractsUe1BspQuadWithCoordsUvsAndSkipsInvisible() {
        val names = listOf("None")
        val out = ByteArrayBuilder()

        // UModel export
        val modelStart = out.size
        out.writeCompactIndex(0) // "None" tagged properties
        // FBox (25 bytes) + FSphere (16 bytes)
        repeat(6) { out.writeF32(0f) }
        out.writeU8(1)
        repeat(4) { out.writeF32(0f) }

        // Vectors (3): normal=(0,0,1), texU=(1,0,0), texV=(0,1,0)
        out.writeCompactIndex(3)
        out.writeF32(0f); out.writeF32(0f); out.writeF32(1f)
        out.writeF32(1f); out.writeF32(0f); out.writeF32(0f)
        out.writeF32(0f); out.writeF32(1f); out.writeF32(0f)

        // Points (4): 128x128 UE1 floor quad at Z=64
        out.writeCompactIndex(4)
        out.writeF32(0f); out.writeF32(0f); out.writeF32(64f)
        out.writeF32(128f); out.writeF32(0f); out.writeF32(64f)
        out.writeF32(128f); out.writeF32(128f); out.writeF32(64f)
        out.writeF32(0f); out.writeF32(128f); out.writeF32(64f)

        // Nodes (2): node 0 visible quad (surf 0), node 1 invisible quad (surf 1)
        out.writeCompactIndex(2)
        // Node 0
        repeat(4) { out.writeF32(0f) } // Plane
        out.writeU32(0u); out.writeU32(0u) // ZoneMask
        out.writeU8(0) // NodeFlags
        out.writeCompactIndex(0) // iVertPool
        out.writeCompactIndex(0) // iSurf
        out.writeCompactIndex(0); out.writeCompactIndex(0); out.writeCompactIndex(0)
        out.writeCompactIndex(0); out.writeCompactIndex(0)
        out.writeU8(0); out.writeU8(0) // iZone[2]
        out.writeU8(4) // NumVertices
        out.writeI32(-1); out.writeI32(-1) // iLeaf[2]
        // Node 1 (invisible)
        repeat(4) { out.writeF32(0f) }
        out.writeU32(0u); out.writeU32(0u)
        out.writeU8(0)
        out.writeCompactIndex(0)
        out.writeCompactIndex(1) // iSurf = 1 (PF_Invisible)
        out.writeCompactIndex(0); out.writeCompactIndex(0); out.writeCompactIndex(0)
        out.writeCompactIndex(0); out.writeCompactIndex(0)
        out.writeU8(0); out.writeU8(0)
        out.writeU8(4)
        out.writeI32(-1); out.writeI32(-1)

        // Surfs (2)
        out.writeCompactIndex(2)
        // Surf 0: external texture import ref -2 (Urban.Brick01), visible
        out.writeCompactIndex(-2)
        out.writeU32(0u) // PolyFlags = 0
        out.writeCompactIndex(0) // pBase = point 0
        out.writeCompactIndex(0) // vNormal = vec 0 (0,0,1)
        out.writeCompactIndex(1) // vTexU = vec 1 (1,0,0)
        out.writeCompactIndex(2) // vTexV = vec 2 (0,1,0)
        out.writeCompactIndex(0); out.writeCompactIndex(0) // iLightMap, iBrushPoly
        out.writeI16(0); out.writeI16(0) // PanU, PanV
        out.writeCompactIndex(0) // Actor
        // Surf 1: PF_Invisible (0x01)
        out.writeCompactIndex(-2)
        out.writeU32(1u) // PF_Invisible
        out.writeCompactIndex(0); out.writeCompactIndex(0); out.writeCompactIndex(1); out.writeCompactIndex(2)
        out.writeCompactIndex(0); out.writeCompactIndex(0)
        out.writeI16(0); out.writeI16(0)
        out.writeCompactIndex(0)

        // Verts (4)
        out.writeCompactIndex(4)
        for (i in 0..3) {
            out.writeCompactIndex(i) // pVertex
            out.writeCompactIndex(0) // iSide
        }
        val modelSize = out.size - modelStart

        val pkg = com.example.engine.Ue1PackageReport(
            valid = true,
            fileLabel = "Maps/TestLevel.unr",
            packageVersion = 69,
            licenseeVersion = 0,
            names = names.mapIndexed { i, n -> com.example.engine.Ue1NameEntry(i, n, 0u) },
            imports = listOf(
                // Import ref -1 -> Package "Urban"
                com.example.engine.Ue1ImportEntry(0, "Core", "Package", 0, "Urban"),
                // Import ref -2 -> Texture "Brick01" inside Urban
                com.example.engine.Ue1ImportEntry(1, "Engine", "Texture", -1, "Brick01")
            ),
            exports = listOf(
                com.example.engine.Ue1ExportEntry(0, "Model", 0, 0, "MyLevel", 0u, modelSize, modelStart)
            )
        )

        val result = com.example.engine.Ue1BspParser.extractBspScene(out.toByteArray(), pkg)
        assertTrue("Expected BSP parse ok: ${result.error}", result.ok)
        val scene = result.scene!!
        assertEquals(2, scene.triangleCount) // 1 visible quad = 2 triangles
        assertEquals(1, scene.batches.size)
        assertEquals(listOf("urban"), scene.referencedPackages)
        val batch = scene.batches[0]
        assertEquals("urban.brick01", batch.textureKey)
        assertEquals(6, batch.vertexCount)
        // First vertex UE (0, 0, 64) * (1/64) -> GL (0, 1, 0)
        assertEquals(0f, batch.interleavedVertices[0], 1e-4f)
        assertEquals(1f, batch.interleavedVertices[1], 1e-4f)
        assertEquals(0f, batch.interleavedVertices[2], 1e-4f)
        // Vertex 2 (second tri vertex 2 is point 2 = UE (128,128,64)) -> UV = (0.5, 0.5)
        assertEquals(0.5f, batch.interleavedVertices[2 * 8 + 6], 1e-4f)
        assertEquals(0.5f, batch.interleavedVertices[2 * 8 + 7], 1e-4f)
        // Normal (0,0,1) -> GL Y-up (0,1,0)
        assertEquals(0f, batch.interleavedVertices[3], 1e-4f)
        assertEquals(1f, batch.interleavedVertices[4], 1e-4f)
        assertEquals(0f, batch.interleavedVertices[5], 1e-4f)
    }

    @Test
    fun resolvesXcmMapsCaseInsensitivelyInVfs() {
        val root = tempFolder.newFolder("xcm_vfs_data")
        val mapsDir = tempFolder.newFolder("xcm_vfs_data", "Maps")
        val systemDir = tempFolder.newFolder("xcm_vfs_data", "System")
        java.io.File(mapsDir, "Level01.xcm").writeBytes(ByteArray(8))
        java.io.File(mapsDir, "Fallback.unr").writeBytes(ByteArray(8))
        java.io.File(systemDir, "Core.u").writeBytes(ByteArray(4))

        val vfs = Ue1Vfs()
        val mounted = vfs.mount(root)
        assertEquals(3, mounted.size)

        val winHit = vfs.resolveMap("MAPS\\LEVEL01.XCM")
        assertNotNull(winHit)
        assertEquals("maps/level01.xcm", winHit?.virtualPath)
        assertTrue(winHit!!.isUe1Package)
        assertTrue(winHit.isMapFile)

        val stemXcm = vfs.resolveMap("level01")
        assertEquals("maps/level01.xcm", stemXcm?.virtualPath)

        val stemUnr = vfs.resolveMap("FALLBACK")
        assertEquals("maps/fallback.unr", stemUnr?.virtualPath)

        val maps = vfs.listMaps()
        assertEquals(listOf("maps/level01.xcm", "maps/fallback.unr"), maps.map { it.virtualPath })
    }

    @Test
    fun parsesStandaloneXcm1BspWithUvsAndNormals() {
        val out = ByteArrayBuilder()
        val matName = "Textures\\Urban.utx:Brick01".toByteArray(Charsets.UTF_8)

        // 48-byte XCM1 header
        out.writeU32(com.example.engine.XcmBspParser.XCM1_MAGIC)
        out.writeU32(1u) // version
        out.writeU32(com.example.engine.XcmBspParser.XCM_FLAG_UE_Z_UP)
        out.writeU32(1u) // materialCount
        out.writeU32(4u) // vertexCount
        out.writeU32(2u) // polygonCount
        repeat(6) { out.writeF32(0f) } // bounds min/max

        // Material 0
        out.writeI16(matName.size)
        out.writeBytes(matName)
        out.writeU32(0u) // polyFlags
        out.writeF32(1f); out.writeF32(1f); out.writeF32(1f)

        // 4 vertices (UE1 Z-up floor quad at Z=64, zero normals -> auto-computed face normal)
        val quadVerts = arrayOf(
            floatArrayOf(0f, 0f, 64f, 0f, 0f),
            floatArrayOf(128f, 0f, 64f, 1f, 0f),
            floatArrayOf(128f, 128f, 64f, 1f, 1f),
            floatArrayOf(0f, 128f, 64f, 0f, 1f)
        )
        for (v in quadVerts) {
            out.writeF32(v[0]); out.writeF32(v[1]); out.writeF32(v[2]) // pos
            out.writeF32(0f); out.writeF32(0f); out.writeF32(0f)       // zero normal
            out.writeF32(v[3]); out.writeF32(v[4])                     // uv
        }

        // Poly 0: visible quad
        out.writeU32(0u) // matIdx
        out.writeU32(0u) // polyFlags
        out.writeI16(4)  // polyVertCount
        out.writeI32(0); out.writeI32(1); out.writeI32(2); out.writeI32(3)

        // Poly 1: invisible quad (PF_Invisible = 0x01) -> must be skipped
        out.writeU32(0u)
        out.writeU32(1u)
        out.writeI16(4)
        out.writeI32(0); out.writeI32(1); out.writeI32(2); out.writeI32(3)

        val res = com.example.engine.XcmBspParser.parseBytes(out.toByteArray(), "Maps/Mission01.xcm")
        assertTrue("Expected XCM1 parse ok: ${res.error}", res.ok)
        assertEquals(com.example.engine.XcmFormat.XCM_STANDALONE_BSP, res.format)
        assertEquals(listOf("urban"), res.referencedPackages)

        val scene = res.scene!!
        assertEquals(1, scene.polygonCount)
        assertEquals(2, scene.triangleCount)
        assertEquals(6, scene.vertexCount)
        assertEquals(1, scene.batches.size)

        val batch = scene.batches[0]
        assertEquals("urban.brick01", batch.textureKey)
        // Vertex 0: UE (0,0,64) * 1/64 -> GL (0,1,0)
        assertEquals(0f, batch.interleavedVertices[0], 1e-4f)
        assertEquals(1f, batch.interleavedVertices[1], 1e-4f)
        assertEquals(0f, batch.interleavedVertices[2], 1e-4f)
        // Auto-computed face normal must be unit length
        val nx = batch.interleavedVertices[3]
        val ny = batch.interleavedVertices[4]
        val nz = batch.interleavedVertices[5]
        val nLen = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz)
        assertEquals(1f, nLen, 1e-3f)
        // Vertex 2 (index 2 of first triangle): UV (1, 1)
        assertEquals(1f, batch.interleavedVertices[2 * 8 + 6], 1e-4f)
        assertEquals(1f, batch.interleavedVertices[2 * 8 + 7], 1e-4f)
    }

    @Test
    fun fallsBackToUe1PolysExportForXcmMap() {
        val names = listOf("None", "Core", "Class", "Package", "Engine", "Texture", "Polys", "Urban", "Wall01", "MyPolys")
        val nameTable = ByteArrayBuilder().apply {
            for (n in names) {
                writeFStringV69(n)
                writeU32(0x00070010u)
            }
        }.toByteArray()

        val importTable = ByteArrayBuilder().apply {
            // Import 0 (ref -1): Package "Urban"
            writeCompactIndex(1) // Core
            writeCompactIndex(3) // Package
            writeI32(0)
            writeCompactIndex(7) // Urban
            // Import 1 (ref -2): Texture "Wall01" inside Urban
            writeCompactIndex(4) // Engine
            writeCompactIndex(5) // Texture
            writeI32(-1)
            writeCompactIndex(8) // Wall01
            // Import 2 (ref -3): Class "Polys"
            writeCompactIndex(1) // Core
            writeCompactIndex(2) // Class
            writeI32(0)
            writeCompactIndex(6) // Polys
        }.toByteArray()

        // UPolys serial payload: 1 visible quad + 1 invisible quad
        val polyPayload = ByteArrayBuilder().apply {
            writeCompactIndex(0) // "None" tagged properties terminator
            writeI32(2) // numPolys
            writeI32(2) // maxPolys

            // Poly 0: visible quad
            writeCompactIndex(4) // numVertices
            writeF32(0f); writeF32(0f); writeF32(64f) // Base
            writeF32(0f); writeF32(0f); writeF32(1f)  // Normal
            writeF32(1f); writeF32(0f); writeF32(0f)  // TextureU
            writeF32(0f); writeF32(1f); writeF32(0f)  // TextureV
            writeF32(0f); writeF32(0f); writeF32(64f)
            writeF32(128f); writeF32(0f); writeF32(64f)
            writeF32(128f); writeF32(128f); writeF32(64f)
            writeF32(0f); writeF32(128f); writeF32(64f)
            writeU32(0u) // PolyFlags = visible
            writeCompactIndex(0)  // Actor
            writeCompactIndex(-2) // Texture ref -> Urban.Wall01
            writeCompactIndex(0)  // ItemName
            writeCompactIndex(0)  // iLink
            writeCompactIndex(0)  // iBrushPoly
            writeI16(0); writeI16(0) // PanU, PanV

            // Poly 1: invisible quad (PF_Invisible = 1)
            writeCompactIndex(4)
            repeat(8) {
                writeF32(0f); writeF32(0f); writeF32(0f)
            }
            writeU32(1u) // PF_Invisible
            writeCompactIndex(0); writeCompactIndex(-2); writeCompactIndex(0)
            writeCompactIndex(0); writeCompactIndex(0)
            writeI16(0); writeI16(0)
        }.toByteArray()

        val nameOffset = 64
        val importOffset = nameOffset + nameTable.size
        val exportOffset = importOffset + importTable.size

        // Build export entry with placeholder size/offset first, wait: compute exact serialOffset using two-pass
        fun buildExport(serialOffset: Int): ByteArray = ByteArrayBuilder().apply {
            writeCompactIndex(-3) // classRef -> Import "Polys"
            writeCompactIndex(0)  // superRef
            writeI32(0)           // packageRef
            writeCompactIndex(9)  // objectName -> "MyPolys"
            writeU32(0u)          // objectFlags
            writeCompactIndex(polyPayload.size)
            writeCompactIndex(serialOffset)
        }.toByteArray()

        val exportSize = buildExport(exportOffset + 32).size
        val serialOffset = exportOffset + exportSize
        val exportTable = buildExport(serialOffset)
        assertEquals(exportSize, exportTable.size)

        val pkgBytes = ByteArrayBuilder().apply {
            writeU32(UE1_PACKAGE_MAGIC)
            writeI16(69) // packageVersion
            writeI16(0)  // licenseeVersion
            writeU32(0u) // packageFlags
            writeI32(names.size)
            writeI32(nameOffset)
            writeI32(1)  // exportCount
            writeI32(exportOffset)
            writeI32(3)  // importCount
            writeI32(importOffset)
            repeat(16) { writeU8(0x10 + it) } // GUID
            writeI32(1) // generationCount
            writeI32(1) // gen0 exportCount
            writeI32(names.size) // gen0 nameCount
            writeBytes(nameTable)
            writeBytes(importTable)
            writeBytes(exportTable)
            writeBytes(polyPayload)
        }.toByteArray()

        val res = com.example.engine.XcmBspParser.parseBytes(pkgBytes, "Maps/BrushRoom.xcm")
        assertTrue("Expected UPolys fallback ok: ${res.error}", res.ok)
        assertEquals(com.example.engine.XcmFormat.UE1_POLYS_BRUSH, res.format)
        assertEquals(listOf("urban"), res.referencedPackages)

        val scene = res.scene!!
        assertEquals(1, scene.polygonCount)
        assertEquals(2, scene.triangleCount)
        assertEquals(6, scene.vertexCount)
        assertEquals("urban.wall01", scene.batches[0].textureKey)
        // Vertex 2 (UE 128,128,64) -> UV (0.5, 0.5)
        assertEquals(0.5f, scene.batches[0].interleavedVertices[2 * 8 + 6], 1e-4f)
        assertEquals(0.5f, scene.batches[0].interleavedVertices[2 * 8 + 7], 1e-4f)
    }

    @Test
    fun reportsDiagnosticHeaderForUnknownXcmMagic() {
        val raw = "BAD!1234".toByteArray(Charsets.US_ASCII)
        val res = com.example.engine.XcmBspParser.parseBytes(raw, "Maps/Unknown.xcm")
        assertFalse(res.ok)
        assertEquals(com.example.engine.XcmFormat.UNKNOWN, res.format)
        assertTrue(res.diagnosticHex.startsWith("42 41 44 21"))
        assertTrue(res.error.contains("42 41 44 21"))
    }

    private fun buildSyntheticUModelXcm(
        transArrayOwner: Boolean = false,
        leafI16: Boolean = false,
        int32Indices: Boolean = false,
        corruptPayload: Boolean = false
    ): ByteArray {
        val names = listOf("None", "Core", "Class", "Package", "Engine", "Texture", "Model", "Urban", "Glass01", "MyLevel", "Floor01")
        val nameTable = ByteArrayBuilder().apply {
            for (n in names) {
                writeFStringV69(n)
                writeU32(0x00070010u)
            }
        }.toByteArray()

        val importTable = ByteArrayBuilder().apply {
            // Import 0 (ref -1): Package "Urban"
            writeCompactIndex(1); writeCompactIndex(3); writeI32(0); writeCompactIndex(7)
            // Import 1 (ref -2): Texture "Glass01" inside Urban
            writeCompactIndex(4); writeCompactIndex(5); writeI32(-1); writeCompactIndex(8)
            // Import 2 (ref -3): Texture "Floor01" inside Urban
            writeCompactIndex(4); writeCompactIndex(5); writeI32(-1); writeCompactIndex(10)
            // Import 3 (ref -4): Class "Model"
            writeCompactIndex(1); writeCompactIndex(2); writeI32(0); writeCompactIndex(6)
        }.toByteArray()

        fun ByteArrayBuilder.writeArrCount(count: Int) {
            if (transArrayOwner) writeCompactIndex(1) // Owner ref
            writeCompactIndex(count)
        }
        fun ByteArrayBuilder.writeIdx(v: Int) {
            if (int32Indices) writeI32(v) else writeCompactIndex(v)
        }

        val modelPayload = if (corruptPayload) {
            ByteArrayBuilder().apply {
                writeCompactIndex(0) // "None" tagged properties terminator
                repeat(40) { writeU8(0xA0 + (it and 0x0F)) }
            }.toByteArray()
        } else {
            ByteArrayBuilder().apply {
                writeCompactIndex(0) // "None" tagged properties terminator

                // UPrimitive BoundingBox (25 B) + BoundingSphere (16 B)
                writeF32(0f); writeF32(0f); writeF32(0f)
                writeF32(128f); writeF32(128f); writeF32(128f)
                writeU8(1)
                writeF32(64f); writeF32(64f); writeF32(64f); writeF32(128f)

                // Vectors: normal (0,0,1), texU (1,0,0), texV (0,1,0)
                writeArrCount(3)
                writeF32(0f); writeF32(0f); writeF32(1f)
                writeF32(1f); writeF32(0f); writeF32(0f)
                writeF32(0f); writeF32(1f); writeF32(0f)

                // Points: quad 0 (floor at Z=64), quad 1 (wall at Z=128)
                writeArrCount(4)
                writeF32(0f); writeF32(0f); writeF32(64f)
                writeF32(128f); writeF32(0f); writeF32(64f)
                writeF32(128f); writeF32(128f); writeF32(64f)
                writeF32(0f); writeF32(128f); writeF32(64f)

                // Nodes: 2 quads referencing Surf 0 (PF_Unlit) and Surf 1 (PF_Translucent)
                writeArrCount(2)
                for (n in 0 until 2) {
                    writeF32(0f); writeF32(0f); writeF32(1f); writeF32(64f) // Plane
                    writeU32(1u); writeU32(0u) // ZoneMask
                    writeU8(0) // NodeFlags
                    writeIdx(n * 4) // iVertPool
                    writeIdx(n)     // iSurf
                    writeIdx(-1); writeIdx(-1); writeIdx(-1) // iBack, iFront, iPlane
                    writeIdx(-1); writeIdx(-1) // iCollisionBound, iRenderBound
                    writeU8(0); writeU8(0) // iZone[0..1]
                    writeU8(4) // NumVertices
                    if (leafI16) {
                        writeI16(-1); writeI16(-1)
                    } else {
                        writeI32(-1); writeI32(-1)
                    }
                }

                // Surfs: Surf 0 = Urban.Floor01 (PF_Unlit), Surf 1 = Urban.Glass01 (PF_Translucent)
                writeArrCount(2)
                // Surf 0
                writeIdx(-3) // Urban.Floor01
                writeU32(com.example.engine.XcmBspParser.PF_UNLIT)
                writeIdx(0); writeIdx(0); writeIdx(1); writeIdx(2) // pBase, vNormal, vTexU, vTexV
                writeIdx(-1); writeIdx(-1) // iLightMap, iBrushPoly
                writeI16(0); writeI16(0)   // PanU, PanV
                writeIdx(0) // Actor
                // Surf 1
                writeIdx(-2) // Urban.Glass01
                writeU32(0x00000004u) // PF_Translucent
                writeIdx(0); writeIdx(0); writeIdx(1); writeIdx(2)
                writeIdx(-1); writeIdx(-1)
                writeI16(64); writeI16(0) // PanU = 64 -> +0.25 UV shift
                writeIdx(0) // Actor

                // Verts: 8 FVert entries (2 quads)
                writeArrCount(8)
                for (rep in 0 until 2) {
                    for (pIdx in 0 until 4) {
                        writeIdx(pIdx) // pVertex
                        writeIdx(-1)   // iSide
                    }
                }
            }.toByteArray()
        }

        val nameOffset = 64
        val importOffset = nameOffset + nameTable.size
        val exportOffset = importOffset + importTable.size

        fun buildExport(serialOffset: Int): ByteArray = ByteArrayBuilder().apply {
            writeCompactIndex(-4) // classRef -> Import "Model"
            writeCompactIndex(0)  // superRef
            writeI32(0)           // packageRef
            writeCompactIndex(9)  // objectName -> "MyLevel"
            writeU32(0u)          // objectFlags
            writeCompactIndex(modelPayload.size)
            writeCompactIndex(serialOffset)
        }.toByteArray()

        val exportSize = buildExport(exportOffset + 32).size
        val serialOffset = exportOffset + exportSize
        val exportTable = buildExport(serialOffset)
        assertEquals(exportSize, exportTable.size)

        return ByteArrayBuilder().apply {
            writeU32(UE1_PACKAGE_MAGIC)
            writeI16(69)
            writeI16(0)
            writeU32(0u)
            writeI32(names.size)
            writeI32(nameOffset)
            writeI32(1)
            writeI32(exportOffset)
            writeI32(4)
            writeI32(importOffset)
            repeat(16) { writeU8(0x20 + it) }
            writeI32(1)
            writeI32(1)
            writeI32(names.size)
            writeBytes(nameTable)
            writeBytes(importTable)
            writeBytes(exportTable)
            writeBytes(modelPayload)
        }.toByteArray()
    }

    @Test
    fun decodesCustomXcmTTransOwnerAndLeaf16UModel() {
        val pkgBytes = buildSyntheticUModelXcm(transArrayOwner = true, leafI16 = true)
        val res = com.example.engine.XcmBspParser.parseBytes(pkgBytes, "Maps/Enforcer01.xcm")
        assertTrue("Expected TTrans+Leaf16 decode ok: ${res.error}", res.ok)
        assertEquals(com.example.engine.XcmFormat.UE1_PACKAGE_BSP, res.format)
        assertEquals("UE1 v69 (TTrans + Leaf16)", res.profileName)
        assertEquals(listOf("urban"), res.referencedPackages)

        val scene = res.scene!!
        assertEquals("UE1 v69 (TTrans + Leaf16)", scene.formatLabel)
        assertEquals(2, scene.nodeCount)
        assertEquals(2, scene.polygonCount)
        assertEquals(4, scene.triangleCount)
        assertEquals(12, scene.vertexCount)
        assertEquals(2, scene.batches.size)

        val floorBatch = scene.batches.first { it.textureKey == "urban.floor01" }
        val glassBatch = scene.batches.first { it.textureKey == "urban.glass01" }
        assertTrue(floorBatch.unlit)
        assertFalse(floorBatch.translucent)
        assertTrue(glassBatch.translucent)
        assertFalse(glassBatch.unlit)

        // Vertex 0: UE (0,0,64) * 1/64 -> GL (0,1,0)
        assertEquals(0f, floorBatch.interleavedVertices[0], 1e-4f)
        assertEquals(1f, floorBatch.interleavedVertices[1], 1e-4f)
        assertEquals(0f, floorBatch.interleavedVertices[2], 1e-4f)
        // Vertex 2 (128,128,64) on floor -> UV (0.5, 0.5)
        assertEquals(0.5f, floorBatch.interleavedVertices[2 * 8 + 6], 1e-4f)
        assertEquals(0.5f, floorBatch.interleavedVertices[2 * 8 + 7], 1e-4f)
        // Vertex 2 on glass (PanU=64) -> UV (0.75, 0.5)
        assertEquals(0.75f, glassBatch.interleavedVertices[2 * 8 + 6], 1e-4f)
        assertEquals(0.5f, glassBatch.interleavedVertices[2 * 8 + 7], 1e-4f)
    }

    @Test
    fun decodesCustomXcmInt32IndexUModel() {
        val pkgBytes = buildSyntheticUModelXcm(int32Indices = true)
        val res = com.example.engine.XcmBspParser.parseBytes(pkgBytes, "Maps/EnforcerInt32.xcm")
        assertTrue("Expected Int32 Refs decode ok: ${res.error}", res.ok)
        assertEquals("UE1 v69 (Int32 Refs)", res.profileName)
        val scene = res.scene!!
        assertEquals(2, scene.nodeCount)
        assertEquals(4, scene.triangleCount)
        assertEquals(2, scene.batches.size)
        val floorBatch = scene.batches.first { it.textureKey == "urban.floor01" }
        assertEquals(0.5f, floorBatch.interleavedVertices[2 * 8 + 6], 1e-4f)
        assertEquals(0.5f, floorBatch.interleavedVertices[2 * 8 + 7], 1e-4f)
    }

    @Test
    fun reportsPostPropertyHexDiagnosticsForUnknownUModel() {
        val pkgBytes = buildSyntheticUModelXcm(corruptPayload = true)
        val res = com.example.engine.XcmBspParser.parseBytes(pkgBytes, "Maps/UnknownVariant.xcm")
        assertFalse(res.ok)
        assertTrue("Expected Export='MyLevel' in error: ${res.error}", res.error.contains("Export='MyLevel'"))
        assertTrue("Expected hex@ dump in error: ${res.error}", res.error.contains("hex@"))
    }

    @Test
    fun rejectsMalformedTextureAndPaletteExportsSafely() {
        val pkg = com.example.engine.Ue1PackageReport(
            valid = true,
            fileLabel = "CorruptTex.utx",
            packageVersion = 69,
            names = listOf(com.example.engine.Ue1NameEntry(0, "None", 0u))
        )
        // Integer-overflowing offset + size must return null cleanly without throwing
        val overflowExp = com.example.engine.Ue1ExportEntry(
            index = 0,
            classLabel = "Texture",
            superRef = 0,
            packageRef = 0,
            objectName = "OverflowTex",
            objectFlags = 0u,
            serialSize = Int.MAX_VALUE,
            serialOffset = 16
        )
        val tinyBytes = ByteArray(32)
        assertNull(com.example.engine.Ue1TextureDecoder.decodeP8Texture(tinyBytes, pkg, overflowExp, emptyMap()))
        assertNull(com.example.engine.Ue1TextureDecoder.decodePalette(tinyBytes, pkg, overflowExp))

        // Valid properties + mip0 with zero dimensions or truncated pixels must return null cleanly
        val badMip = ByteArrayBuilder().apply {
            writeCompactIndex(0) // "None"
            writeCompactIndex(1) // mipCount = 1
            writeU32(0u)         // lazyOffset (v69 >= 63)
            writeCompactIndex(4) // dataLen = 4 bytes
            writeBytes(byteArrayOf(1, 2, 3, 4))
            writeI32(4)          // width = 4
            writeI32(4)          // height = 4 -> requires 16 bytes, only 4 present!
            writeU8(2); writeU8(2)
        }.toByteArray()
        val truncMipExp = overflowExp.copy(objectName = "TruncMipTex", serialOffset = 0, serialSize = badMip.size)
        assertNull(com.example.engine.Ue1TextureDecoder.decodeP8Texture(badMip, pkg, truncMipExp, emptyMap()))

        val zeroDimMip = ByteArrayBuilder().apply {
            writeCompactIndex(0) // "None"
            writeCompactIndex(1) // mipCount = 1
            writeU32(0u)
            writeCompactIndex(0) // empty pixel buffer
            writeI32(0)          // width = 0
            writeI32(0)          // height = 0
            writeU8(0); writeU8(0)
        }.toByteArray()
        val zeroDimExp = overflowExp.copy(objectName = "ZeroDimTex", serialOffset = 0, serialSize = zeroDimMip.size)
        assertNull(com.example.engine.Ue1TextureDecoder.decodeP8Texture(zeroDimMip, pkg, zeroDimExp, emptyMap()))
    }

    private fun buildSyntheticUModelPayload(
        transOwnerMode: Int = 0, // 0 = none, 1 = prefix, 2 = suffix
        leafI16: Boolean = false,
        int32Indices: Boolean = false,
        hasSurfActor: Boolean = true,
        omitRenderBound: Boolean = false
    ): ByteArray = ByteArrayBuilder().apply {
        fun writeIdx(v: Int) {
            if (int32Indices) writeI32(v) else writeCompactIndex(v)
        }
        fun writeArr(count: Int, writeItems: () -> Unit) {
            if (transOwnerMode == 1) writeCompactIndex(1)
            writeCompactIndex(count)
            writeItems()
            if (transOwnerMode == 2) writeCompactIndex(1)
        }

        writeCompactIndex(0) // "None" tagged properties terminator
        // UPrimitive BoundingBox (25 B) + BoundingSphere (16 B)
        writeF32(0f); writeF32(0f); writeF32(0f)
        writeF32(128f); writeF32(128f); writeF32(128f)
        writeU8(1)
        writeF32(64f); writeF32(64f); writeF32(64f); writeF32(128f)

        writeArr(3) {
            writeF32(0f); writeF32(0f); writeF32(1f)
            writeF32(1f); writeF32(0f); writeF32(0f)
            writeF32(0f); writeF32(1f); writeF32(0f)
        }
        writeArr(4) {
            writeF32(0f); writeF32(0f); writeF32(64f)
            writeF32(128f); writeF32(0f); writeF32(64f)
            writeF32(128f); writeF32(128f); writeF32(64f)
            writeF32(0f); writeF32(128f); writeF32(64f)
        }
        writeArr(1) {
            writeF32(0f); writeF32(0f); writeF32(1f); writeF32(64f)
            writeU32(1u); writeU32(0u)
            writeU8(0)
            writeIdx(0) // iVertPool
            writeIdx(0) // iSurf
            writeIdx(-1); writeIdx(-1); writeIdx(-1)
            writeIdx(-1) // iCollisionBound
            if (!omitRenderBound) writeIdx(-1) // iRenderBound
            writeU8(0); writeU8(0)
            writeU8(4)
            if (leafI16) {
                writeI16(-1); writeI16(-1)
            } else {
                writeI32(-1); writeI32(-1)
            }
        }
        writeArr(1) {
            writeIdx(-2) // Urban.Floor01
            writeU32(0u)
            writeIdx(0); writeIdx(0); writeIdx(1); writeIdx(2)
            writeIdx(-1); writeIdx(-1)
            writeI16(0); writeI16(0)
            if (hasSurfActor) writeIdx(0)
        }
        writeArr(4) {
            for (pIdx in 0 until 4) {
                writeIdx(pIdx)
                writeIdx(-1)
            }
        }
    }.toByteArray()

    private fun buildSyntheticUModelPackageWithExports(
        totalExports: Int,
        modelExportIndex: Int,
        payload: ByteArray
    ): ByteArray {
        val names = ArrayList<String>(totalExports.coerceAtLeast(10))
        names += listOf("None", "Core", "Class", "Package", "Engine", "Texture", "Model", "Urban", "Floor01", "MyLevel")
        for (i in names.size until totalExports) {
            names += "Obj$i"
        }
        val nameTable = ByteArrayBuilder().apply {
            for (n in names) {
                writeFStringV69(n)
                writeU32(0x00070010u)
            }
        }.toByteArray()

        val importTable = ByteArrayBuilder().apply {
            writeCompactIndex(1); writeCompactIndex(3); writeI32(0); writeCompactIndex(7) // -1 Urban
            writeCompactIndex(4); writeCompactIndex(5); writeI32(-1); writeCompactIndex(8) // -2 Floor01
            writeCompactIndex(1); writeCompactIndex(2); writeI32(0); writeCompactIndex(6) // -3 Model
        }.toByteArray()

        val nameOffset = 64
        val importOffset = nameOffset + nameTable.size
        val exportOffset = importOffset + importTable.size

        fun buildExports(modelSerialOffset: Int): ByteArray = ByteArrayBuilder().apply {
            for (i in 0 until totalExports) {
                val isModel = i == modelExportIndex
                writeCompactIndex(if (isModel) -3 else -2) // classRef
                writeCompactIndex(0) // superRef
                writeI32(0)          // packageRef
                writeCompactIndex(if (isModel) 9 else i) // objectName
                writeU32(0u)
                writeCompactIndex(if (isModel) payload.size else 0)
                if (isModel) writeCompactIndex(modelSerialOffset)
            }
        }.toByteArray()

        val placeholderExports = buildExports(0)
        var serialOffset = exportOffset + placeholderExports.size
        var exportTable = buildExports(serialOffset)
        if (exportTable.size != placeholderExports.size) {
            // Re-run once compact index byte width stabilizes
            serialOffset = exportOffset + exportTable.size
            exportTable = buildExports(serialOffset)
        }
        serialOffset = exportOffset + exportTable.size
        exportTable = buildExports(serialOffset)

        return ByteArrayBuilder().apply {
            writeU32(UE1_PACKAGE_MAGIC)
            writeI16(69)
            writeI16(0)
            writeU32(0u)
            writeI32(names.size)
            writeI32(nameOffset)
            writeI32(totalExports)
            writeI32(exportOffset)
            writeI32(3)
            writeI32(importOffset)
            repeat(16) { writeU8(0x10 + (it and 0x0F)) }
            writeI32(1)
            writeI32(totalExports)
            writeI32(names.size)
            writeBytes(nameTable)
            writeBytes(importTable)
            writeBytes(exportTable)
            writeBytes(payload)
        }.toByteArray()
    }

    private fun buildSyntheticXcm1V2(mapIndex: Int): ByteArray = ByteArrayBuilder().apply {
        writeU32(com.example.engine.XcmBspParser.XCM1_MAGIC)
        writeU32(2u) // v2 header
        writeU32(com.example.engine.XcmBspParser.XCM_FLAG_UE_Z_UP)
        writeU32(1u) // materials
        writeU32(4u) // verts
        writeU32(1u) // polys
        // bounds min/max
        writeF32(0f); writeF32(0f); writeF32(0f)
        writeF32(128f); writeF32(128f); writeF32(64f)
        // v2 extension (8 bytes)
        writeU32(mapIndex.toUInt())
        writeU32(0u)
        // material 0
        val mat = "Urban.Wall01".toByteArray(Charsets.UTF_8)
        writeU8(mat.size); writeU8(0) // u16 length
        writeBytes(mat)
        writeU32(0u)
        writeF32(1f); writeF32(1f); writeF32(1f)
        // 4 vertices (32 bytes each)
        val pts = listOf(Triple(0f, 0f, 64f), Triple(128f, 0f, 64f), Triple(128f, 128f, 64f), Triple(0f, 128f, 64f))
        pts.forEachIndexed { idx, (x, y, z) ->
            writeF32(x); writeF32(y); writeF32(z)
            writeF32(0f); writeF32(0f); writeF32(1f)
            writeF32(if (idx == 1 || idx == 2) 1f else 0f)
            writeF32(if (idx == 2 || idx == 3) 1f else 0f)
        }
        // 1 quad polygon
        writeU32(0u) // material idx
        writeU32(0u) // poly flags
        writeU8(4); writeU8(0) // 4 indices
        writeU32(0u); writeU32(1u); writeU32(2u); writeU32(3u)
    }.toByteArray()

    @Test
    fun decodesSequentialXcmMaps00Through40AcrossProfilesAndVfs() {
        val tempDir = java.io.File.createTempFile("enforcer_maps_", "").apply {
            delete()
            mkdirs()
        }
        try {
            val mapsDir = java.io.File(tempDir, "Maps").apply { mkdirs() }
            // Write maps 40 down to 00 so directory traversal order is deliberately unsorted
            for (idx in 40 downTo 0) {
                val label = "Maps/map%02d.xcm".format(idx)
                val bytes = when (idx % 5) {
                    0 -> buildSyntheticUModelPackageWithExports(1, 0, buildSyntheticUModelPayload(transOwnerMode = 2))
                    1 -> buildSyntheticUModelPackageWithExports(1, 0, buildSyntheticUModelPayload(transOwnerMode = 2, leafI16 = true))
                    2 -> buildSyntheticUModelPackageWithExports(1, 0, buildSyntheticUModelPayload(hasSurfActor = false))
                    3 -> buildSyntheticUModelPackageWithExports(1, 0, buildSyntheticUModelPayload(transOwnerMode = 2, int32Indices = true))
                    else -> buildSyntheticXcm1V2(idx)
                }
                val res = com.example.engine.XcmBspParser.parseBytes(bytes, label)
                assertTrue("Map $label failed: ${res.error}", res.ok)
                val scene = checkNotNull(res.scene)
                assertEquals("Unexpected triangle count for $label", 2, scene.triangleCount)
                assertEquals("Unexpected vertex count for $label", 6, scene.vertexCount)
                java.io.File(mapsDir, "map%02d.xcm".format(idx)).writeBytes(bytes)
            }

            val vfs = com.example.engine.Ue1Vfs()
            vfs.mount(tempDir)
            val ordered = vfs.listMaps()
            assertEquals(41, ordered.size)
            for (idx in 0..40) {
                assertEquals("maps/map%02d.xcm".format(idx), ordered[idx].virtualPath)
            }
            assertEquals("maps/map07.xcm", vfs.resolveMap("07")?.virtualPath)
            assertEquals("maps/map07.xcm", vfs.resolveMap("7")?.virtualPath)
            assertEquals("maps/map40.xcm", vfs.resolveMap("40")?.virtualPath)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun parsesLargeUe1PackageBeyond2048Exports() {
        val totalExports = 2200
        val modelIndex = 2150
        val payload = buildSyntheticUModelPayload(transOwnerMode = 2)
        val pkgBytes = buildSyntheticUModelPackageWithExports(totalExports, modelIndex, payload)

        val pkg = com.example.engine.Ue1PackageParser.parseBytes(pkgBytes, "Maps/map40.xcm")
        assertTrue("Expected valid large UE1 package: ${pkg.error}", pkg.valid)
        assertEquals(totalExports, pkg.exports.size)
        assertEquals("MyLevel", pkg.exports[modelIndex].objectName)

        val res = com.example.engine.XcmBspParser.parseBytes(pkgBytes, "Maps/map40.xcm")
        assertTrue("Expected MyLevel past index 2048 to decode: ${res.error}", res.ok)
        assertEquals("UE1 v69 (TTrans Suffix)", res.profileName)
        assertEquals(2, res.scene!!.triangleCount)
    }

    @Test
    fun decodesMultiLevelUTextureMipmapsAndMaterialFlags() {
        val names = listOf("None", "bMasked", "bNoSmooth", "bTwoSided", "bModulated", "Palette")
        val pkg = com.example.engine.Ue1PackageReport(
            valid = true,
            fileLabel = "Urban.utx",
            packageVersion = 69,
            names = names.mapIndexed { i, n -> com.example.engine.Ue1NameEntry(i, n, 0u) }
        )
        val palette = com.example.engine.Ue1Palette(
            name = "WallPal",
            rgbaBytes = byteArrayOf(
                0, 0, 0, 0,             // index 0 (transparent when masked)
                200.toByte(), 80, 40, 255.toByte(), // index 1 (warm rust)
                40, 140.toByte(), 220.toByte(), 255.toByte() // index 2 (steel blue)
            )
        )
        val texPayload = ByteArrayBuilder().apply {
            // bMasked = true (type 3, bool true = arrayFlag 0x80)
            writeCompactIndex(1); writeU8(0x83)
            // bNoSmooth = true
            writeCompactIndex(2); writeU8(0x83)
            // bTwoSided = true
            writeCompactIndex(3); writeU8(0x83)
            // bModulated = true
            writeCompactIndex(4); writeU8(0x83)
            // Palette = export ref 1 (type 5 = ObjectProperty, sizeType 0 = 1 byte)
            writeCompactIndex(5); writeU8(0x05); writeCompactIndex(1)
            // Terminator "None"
            writeCompactIndex(0)

            // 3 mip levels: 4x4, 2x2, 1x1
            writeCompactIndex(3)
            // Mip 0: 4x4
            writeU32(0u)
            writeCompactIndex(16)
            for (i in 0 until 16) writeU8(if (i == 0) 0 else if (i % 2 == 0) 2 else 1)
            writeI32(4); writeI32(4); writeU8(2); writeU8(2)
            // Mip 1: 2x2
            writeU32(0u)
            writeCompactIndex(4)
            writeBytes(byteArrayOf(0, 1, 2, 1))
            writeI32(2); writeI32(2); writeU8(1); writeU8(1)
            // Mip 2: 1x1
            writeU32(0u)
            writeCompactIndex(1)
            writeBytes(byteArrayOf(2))
            writeI32(1); writeI32(1); writeU8(0); writeU8(0)
        }.toByteArray()

        val exp = com.example.engine.Ue1ExportEntry(
            index = 1,
            classLabel = "Texture",
            superRef = 0,
            packageRef = 0,
            objectName = "Grate01",
            objectFlags = 0u,
            serialSize = texPayload.size,
            serialOffset = 0
        )
        val decoded = com.example.engine.Ue1TextureDecoder.decodeP8Texture(
            texPayload, pkg, exp, mapOf(1 to palette), "urban"
        )
        assertNotNull(decoded)
        decoded!!
        assertEquals("urban.grate01", decoded.key)
        assertEquals(4, decoded.width)
        assertEquals(4, decoded.height)
        assertTrue(decoded.masked)
        assertTrue(decoded.noSmooth)
        assertTrue(decoded.twoSided)
        assertTrue(decoded.modulated)
        assertEquals(3, decoded.mipLevels.size)
        assertEquals(4, decoded.mipLevels[0].width)
        assertEquals(2, decoded.mipLevels[1].width)
        assertEquals(1, decoded.mipLevels[2].width)
        // Masked index 0 must have alpha == 0 on both mip 0 and mip 1
        assertEquals(0, decoded.mipLevels[0].rgbaPixels[3].toInt() and 0xFF)
        assertEquals(0, decoded.mipLevels[1].rgbaPixels[3].toInt() and 0xFF)
        // Mip 2 index 2 must decode to steel blue (40, 140, 220, 255)
        assertEquals(40, decoded.mipLevels[2].rgbaPixels[0].toInt() and 0xFF)
        assertEquals(140, decoded.mipLevels[2].rgbaPixels[1].toInt() and 0xFF)
        assertEquals(220, decoded.mipLevels[2].rgbaPixels[2].toInt() and 0xFF)
        assertEquals(255, decoded.mipLevels[2].rgbaPixels[3].toInt() and 0xFF)
    }

    @Test
    fun fallsBackToLowerMipWhenTopMipIsEmpty() {
        val pkg = com.example.engine.Ue1PackageReport(
            valid = true,
            fileLabel = "Stripped.utx",
            packageVersion = 69,
            names = listOf(com.example.engine.Ue1NameEntry(0, "None", 0u))
        )
        val palette = com.example.engine.Ue1Palette(
            name = "BasePal",
            rgbaBytes = byteArrayOf(10, 20, 30, 255.toByte(), 240.toByte(), 120, 60, 255.toByte())
        )
        val texPayload = ByteArrayBuilder().apply {
            writeCompactIndex(0) // "None"
            writeCompactIndex(3) // 3 mips declared, mip 0 stripped (dataLen = 0)
            // Mip 0: empty 4x4
            writeU32(0u); writeCompactIndex(0); writeI32(4); writeI32(4); writeU8(2); writeU8(2)
            // Mip 1: valid 2x2
            writeU32(0u); writeCompactIndex(4); writeBytes(byteArrayOf(1, 0, 1, 1))
            writeI32(2); writeI32(2); writeU8(1); writeU8(1)
            // Mip 2: valid 1x1
            writeU32(0u); writeCompactIndex(1); writeBytes(byteArrayOf(1))
            writeI32(1); writeI32(1); writeU8(0); writeU8(0)
        }.toByteArray()

        val exp = com.example.engine.Ue1ExportEntry(
            index = 0,
            classLabel = "Texture",
            superRef = 0,
            packageRef = 0,
            objectName = "FallbackTex",
            objectFlags = 0u,
            serialSize = texPayload.size,
            serialOffset = 0
        )
        val decoded = com.example.engine.Ue1TextureDecoder.decodeP8Texture(
            texPayload, pkg, exp, mapOf(1 to palette), "urban"
        )
        assertNotNull(decoded)
        decoded!!
        assertEquals(2, decoded.width)
        assertEquals(2, decoded.height)
        assertEquals(2, decoded.mipLevels.size)
        assertEquals(240, decoded.rgbaPixels[0].toInt() and 0xFF)
    }

    @Test
    fun marksStandaloneXcm1BatchesWithNormalizedUvs() {
        val xcmBytes = buildSyntheticXcm1V2(12)
        val res = com.example.engine.XcmBspParser.parseBytes(xcmBytes, "Maps/map12.xcm")
        assertTrue("Expected XCM1 v2 parse ok: ${res.error}", res.ok)
        assertTrue(res.scene!!.batches.all { it.uvsNormalized })
    }

    @Test
    fun stepsSpectatorCameraFreelyInAllAxes() {
        // Right stick UP (lookY = +1) pitches camera UP (positive pitchDeg)
        val lookUp = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 0f, posZ = 0f,
            yawDeg = 0f, pitchDeg = 0f,
            moveX = 0f, moveY = 0f, moveZ = 0f,
            lookX = 0f, lookY = 1f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 0.5f
        )
        assertTrue("Expected positive pitch when looking up, got ${lookUp.pitchDeg}", lookUp.pitchDeg > 0f)
        assertEquals(0f, lookUp.yawDeg, 1e-4f)

        // Pitch clamps cleanly at +89 and -89
        val clampHigh = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 0f, posZ = 0f,
            yawDeg = 0f, pitchDeg = 80f,
            moveX = 0f, moveY = 0f, moveZ = 0f,
            lookX = 0f, lookY = 1f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 1f
        )
        assertEquals(89f, clampHigh.pitchDeg, 1e-4f)

        val clampLow = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 0f, posZ = 0f,
            yawDeg = 0f, pitchDeg = -80f,
            moveX = 0f, moveY = 0f, moveZ = 0f,
            lookX = 0f, lookY = -1f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 1f
        )
        assertEquals(-89f, clampLow.pitchDeg, 1e-4f)

        // Yaw wraps cleanly into (-180, 180]
        val wrappedRight = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 0f, posZ = 0f,
            yawDeg = 170f, pitchDeg = 0f,
            moveX = 0f, moveY = 0f, moveZ = 0f,
            lookX = 1f, lookY = 0f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 0.5f
        )
        assertTrue("Expected yaw wrapped <= 180 and > -180, got ${wrappedRight.yawDeg}", wrappedRight.yawDeg > -180f && wrappedRight.yawDeg <= 180f)
        assertTrue("Expected yaw wrapped to negative side, got ${wrappedRight.yawDeg}", wrappedRight.yawDeg < 0f)

        val wrappedLeft = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 0f, posZ = 0f,
            yawDeg = -170f, pitchDeg = 0f,
            moveX = 0f, moveY = 0f, moveZ = 0f,
            lookX = -1f, lookY = 0f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 0.5f
        )
        assertTrue("Expected yaw wrapped <= 180 and > -180, got ${wrappedLeft.yawDeg}", wrappedLeft.yawDeg > -180f && wrappedLeft.yawDeg <= 180f)
        assertTrue("Expected yaw wrapped to positive side, got ${wrappedLeft.yawDeg}", wrappedLeft.yawDeg > 0f)

        // Left stick forward at yaw = 0, pitch = +30 flies forward (-Z) and upward (+Y)
        val flyForward = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 0f, posZ = 0f,
            yawDeg = 0f, pitchDeg = 30f,
            moveX = 0f, moveY = 1f, moveZ = 0f,
            lookX = 0f, lookY = 0f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 1f
        )
        assertEquals(0f, flyForward.posX, 1e-4f)
        assertEquals(5f, flyForward.posY, 1e-3f)
        assertEquals(-8.660254f, flyForward.posZ, 1e-3f)

        // Left stick strafe right at yaw = 0 moves purely +X regardless of pitch
        val strafe = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 1f, posY = 2f, posZ = 3f,
            yawDeg = 0f, pitchDeg = 45f,
            moveX = 1f, moveY = 0f, moveZ = 0f,
            lookX = 0f, lookY = 0f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 0.5f
        )
        assertEquals(6f, strafe.posX, 1e-4f)
        assertEquals(2f, strafe.posY, 1e-4f)
        assertEquals(3f, strafe.posZ, 1e-4f)

        // Vertical Z-axis input moves GL Y / UE Z independently of camera pitch
        val climb = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 4f, posZ = 0f,
            yawDeg = 35f, pitchDeg = -40f,
            moveX = 0f, moveY = 0f, moveZ = 1f,
            lookX = 0f, lookY = 0f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 0.5f
        )
        assertEquals(0f, climb.posX, 1e-4f)
        assertEquals(9f, climb.posY, 1e-4f)
        assertEquals(0f, climb.posZ, 1e-4f)

        val descend = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 4f, posZ = 0f,
            yawDeg = 35f, pitchDeg = 40f,
            moveX = 0f, moveY = 0f, moveZ = -1f,
            lookX = 0f, lookY = 0f,
            baseSpeed = 10f, speedMultiplier = 1f, dt = 0.5f
        )
        assertEquals(0f, descend.posX, 1e-4f)
        assertEquals(-1f, descend.posY, 1e-4f)
        assertEquals(0f, descend.posZ, 1e-4f)

        // Speed multiplier 2.5x scales displacement linearly, and out-of-range inputs are clamped to [-1, 1]
        val boosted = com.example.engine.Gles3ViewportRenderer.stepSpectatorCamera(
            posX = 0f, posY = 0f, posZ = 0f,
            yawDeg = 0f, pitchDeg = 0f,
            moveX = 5f, moveY = 0f, moveZ = -3f,
            lookX = 0f, lookY = 0f,
            baseSpeed = 10f, speedMultiplier = 2.5f, dt = 1f
        )
        assertEquals(25f, boosted.posX, 1e-4f)
        assertEquals(-25f, boosted.posY, 1e-4f)
        assertEquals(0f, boosted.posZ, 1e-4f)
    }

    private class ByteArrayBuilder {
        private val stream = java.io.ByteArrayOutputStream()
        val size: Int get() = stream.size()

        fun writeU8(v: Int) = stream.write(v and 0xFF)
        fun writeI16(v: Int) {
            writeU8(v)
            writeU8(v shr 8)
        }
        fun writeI32(v: Int) {
            writeU8(v)
            writeU8(v shr 8)
            writeU8(v shr 16)
            writeU8(v shr 24)
        }
        fun writeU32(v: UInt) = writeI32(v.toInt())
        fun writeF32(v: Float) = writeI32(java.lang.Float.floatToRawIntBits(v))
        fun writeBytes(b: ByteArray) = stream.write(b)
        fun writeFStringV69(s: String) {
            val ascii = s.toByteArray(Charsets.US_ASCII)
            writeU8(ascii.size + 1)
            writeBytes(ascii)
            writeU8(0)
        }
        fun writeCompactIndex(value: Int) {
            val neg = value < 0
            var abs = if (neg) -value else value
            var b0 = abs and 0x3F
            if (neg) b0 = b0 or 0x80
            abs = abs ushr 6
            if (abs > 0) b0 = b0 or 0x40
            writeU8(b0)
            while (abs > 0) {
                var b = abs and 0x7F
                abs = abs ushr 7
                if (abs > 0) b = b or 0x80
                writeU8(b)
            }
        }
        fun toByteArray(): ByteArray = stream.toByteArray()
    }
}
